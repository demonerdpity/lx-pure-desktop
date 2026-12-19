package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.LrcParser
import com.lxpure.music.core.musicsdk.MobilePlaylistDetail
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.QueueNavigationOutcome
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.core.userapi.DesktopAudioRanges
import com.lxpure.music.core.userapi.AudioRangeFailure
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.ScriptCandidate
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.util.Locale
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

internal data class DesktopMediaApproval(val id:String,val host:String,val sourceName:String)
private data class InflightMediaApproval(val prompt:DesktopMediaApproval,val answer:kotlinx.coroutines.CompletableDeferred<Boolean>)

internal class DesktopSession(
    silent: Boolean = false,
    private val scripts: () -> List<DesktopScript> = { emptyList() },
    private val stage: suspend (ScriptCandidate) -> Path? = { null },
    private val deleteStaged: (Path) -> Unit = { },
    private val range: suspend (ScriptCandidate)->DesktopAudioRanges? = { null },
    private val store: DesktopPlaybackStore? = null,
    private val offline: (Track)->Path? = { null },
    private val alternateLookup: (Track)->List<Track> = { emptyList() },
    private val lyricLookup:DesktopOnlineLyrics=DesktopOnlineLyrics(),
    private val networkRange:suspend (URI)->DesktopAudioRanges?={
        DesktopSourceHttp.rangeApprovedAudio(it,setOf(it.host.lowercase(Locale.ROOT)))
    },
    private val networkStage:suspend (URI)->Path?={null},
    private val networkLyrics:(URI)->String?=DesktopSourceHttp::readUserPlaylistLyrics,
    private val sourceCandidateTimeoutMs:Long=12_000L,
    private val nativeLyricLookup: suspend (Track,Track?)->ParsedLyrics = {_,_->ParsedLyrics()},
    private val queryLyricLookup: suspend (Track)->ParsedLyrics = { ParsedLyrics() },
    private val dynamicLookup: suspend (Track,Set<String>)->List<Track> = { _,_->emptyList() },
    private val meteredNetwork:()->Boolean=DesktopNetworkCost::currentIsMetered,
    private val connectivity:DesktopConnectivity=WindowsDesktopConnectivity,
    private val networkCheckMs:Long=2_000L,
    private val networkWindowMs:Long=120_000L,
    private val routeFixture:(()->Boolean)?=null,
    private val sleepMinuteMs:Long=60_000L,
    private val fallback: DesktopSourceFallback = DesktopSourceFallback(DesktopScriptRuntime(DesktopSourceHttp,reuseReady=true))
): AutoCloseable {
    private val silentEngine=silent
    private var engine=NativeSoundEngine(silentEngine)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val guard = Mutex()
    private val uiVisible=java.util.concurrent.atomic.AtomicBoolean(true)
    fun setUiVisible(visible:Boolean) { uiVisible.set(visible) }
    private val pendingMedia=AtomicReference<InflightMediaApproval?>()
    private val _mediaApproval=MutableStateFlow<DesktopMediaApproval?>(null)
    val mediaApproval=_mediaApproval.asStateFlow()
    fun answerMediaApproval(id:String,allow:Boolean) {
        pendingMedia.get()?.takeIf{it.prompt.id==id}?.answer?.complete(allow)
    }
    private suspend fun askForAudioOrigin(source:DesktopScript,uri:java.net.URI):Boolean {
        val ask=InflightMediaApproval(DesktopMediaApproval(java.util.UUID.randomUUID().toString(),
            uri.host.lowercase(java.util.Locale.ROOT),source.name.filterNot(Char::isISOControl).take(70)),
            kotlinx.coroutines.CompletableDeferred())
        check(pendingMedia.compareAndSet(null,ask))
        _mediaApproval.value=ask.prompt
        return try {kotlinx.coroutines.withTimeoutOrNull(45_000L){ask.answer.await()}==true}
        finally {
            pendingMedia.compareAndSet(ask,null)
            _mediaApproval.compareAndSet(ask.prompt,null)
        }
    }
    private val transition=AtomicReference<Job?>()
    private val manualTransition=AtomicReference<Job?>()
    private val waitingForInternet=AtomicReference<Job?>()
    private fun choose(block:suspend CoroutineScope.()->Unit):Job {
        val job=scope.launch(start=CoroutineStart.LAZY,block=block)
        waitingForInternet.getAndSet(null)?.cancel()
        manualTransition.getAndSet(null)?.cancel()
        transition.getAndSet(job)?.cancel()
        job.invokeOnCompletion { transition.compareAndSet(job,null) }
        job.start()
        return job
    }
    private fun advanceWithoutUserRequest() {
        val job=scope.launch(start=CoroutineStart.LAZY) { guard.withLock {
            if(_state.value.isPlaying && activeRanges?.failed==true) recoverRangeLocked()
            else if(_state.value.isPlaying && engine.ended()) {
                val current=_state.value
                val source=activeResolved
                if(source!=null && DesktopPlaybackRecoveryPolicy.isPrematureTruncatedEof(
                        source.durationMs,current.durationMs,engine.position(),false))recoverRangeLocked()
                else moveLocked(true,auto=true)
            }
        } }
        if(!transition.compareAndSet(null,job)) {
            job.cancel()
            return
        }
        job.invokeOnCompletion {transition.compareAndSet(job,null)}
        job.start()
    }
    private val navigator = QueueNavigator()
    private val readProfile=runCatching { store?.load() }
    // A profile that could not be decrypted must never be replaced by empty defaults.
    private val writableStore=store?.takeIf { readProfile.isSuccess }
    private val stored = MutableStateFlow(readProfile.getOrNull() ?: DesktopPlaybackProfile())
    val settings = stored.asStateFlow()
    private val initial = stored.value
    private val initialSong = initial.queue.getOrNull(initial.queueIndex)
    private val startupApplied=java.util.concurrent.atomic.AtomicBoolean()
    private val resumeStartMs=initialSong?.let {restoredAndroidResumePosition(initial.resumeMs,it.durationMs)}?:0L
    private var dormantLegacyCursorMs=initial.resumeMs.takeIf{initialSong==null}
    private var pendingResume = initialSong?.id?.let { it to resumeStartMs }
    private val _state = MutableStateFlow(PlayerState(queue=initial.queue,currentIndex=initial.queueIndex,
        durationMs=initialSong?.durationMs ?: 0,repeatMode=initial.repeatMode,queueSource=initial.queueSource))
    val state = _state.asStateFlow()
    private val _progress = MutableStateFlow(PlaybackProgress(
        positionMs=resumeStartMs,durationMs=initialSong?.durationMs ?: 0))
    val progress = _progress.asStateFlow()
    internal fun playingFromRanges():Boolean=activeRanges?.failed==false && _state.value.isPlaying
    private val _notice = MutableStateFlow<String?>(if(readProfile.isFailure)"未能安全读取本机音乐库，原有资料未改动。" else null)
    val notice = _notice.asStateFlow()
    private data class SleepDeadline(val durationMs:Long,val startedNanos:Long=System.nanoTime()) {
        fun remainingMs():Long=(durationMs-(System.nanoTime()-startedNanos)/1_000_000L).coerceAtLeast(0)
    }
    private val sleepDeadline=AtomicReference<SleepDeadline?>()
    private var sleepTimerJob:Job?=null
    private fun audioProgress(positionMs:Long=0,durationMs:Long=0)=PlaybackProgress(
        positionMs=positionMs,durationMs=durationMs,sleepTimerRemainingMs=sleepDeadline.get()?.remainingMs())
    private fun expireSleepTimerLocked():Boolean {
        val timer=sleepDeadline.get() ?: return false
        if(timer.remainingMs()>0 || !sleepDeadline.compareAndSet(timer,null))return false
        waitingForInternet.getAndSet(null)?.cancel()
        manualTransition.getAndSet(null)?.cancel()
        invalidateGaplessLocked()
        if(_state.value.isBuffering)releaseAudio() else engine.pause()
        _progress.update {it.copy(sleepTimerRemainingMs=null)}
        _state.update {it.copy(isPlaying=false,isBuffering=false,sleepTimerRemainingMs=null)}
        _notice.value="睡眠定时已到，已暂停播放"
        persistLocked()
        return true
    }
    private var stagedPath: Path? = null
    private val failedStreamIds=mutableSetOf<String>()
    private var transientStreamRetries=0
    @Volatile private var activeRanges:DesktopAudioRanges? = null
    private var playable = false
    private var activeResolved:Track?=null
    private var activeOutputFingerprint:String?=null
    private var lyricWorker:Job? = null
    private val _localSongs = MutableStateFlow(initial.local)
    val localSongs = _localSongs.asStateFlow()
    private val _quality = MutableStateFlow(initial.quality)
    val preferredQuality = _quality.asStateFlow()
    private data class SourceAuthorization(val id:String,val revision:String,val hosts:Set<String>)
    private fun List<DesktopScript>.authorizations()=map {SourceAuthorization(it.id,it.contentId,it.hosts)}
    private data class AuthorizedGapless(val candidate:ScriptCandidate,val audio:DesktopAudioRanges,
        val quality:DesktopQualityDecision,val sources:List<SourceAuthorization>)
    private data class GaplessReady(val plan:DesktopGaplessPlan,val native:NativeSoundEngine.QueuedLane,
        val local:Boolean,val extension:String,val lyrics:ParsedLyrics,val authorized:AuthorizedGapless?=null)
    private var gaplessAttempt:DesktopGaplessPlan?=null
    private var gaplessJob:Job?=null
    private var gaplessReady:GaplessReady?=null
    internal suspend fun queuedGaplessTrack():String?=guard.withLock{gaplessReady?.plan?.nextId}

    private fun localSidecarLyrics(path:Path):ParsedLyrics {
        val stem=path.nameWithoutExtension
        fun sidecar(name:String):String?=runCatching {
            com.lxpure.music.core.sync.readBoundedFile(path.resolveSibling(name),262_144)?.decodeToString()
        }.getOrNull()
        return LrcParser.parse(sidecar(stem+".lrc"),sidecar(stem+".tr.lrc"))
    }

    private fun gaplessStillEligible(plan:DesktopGaplessPlan):Boolean =
        plan.stillNext(_state.value,navigator) && gaplessAttempt==plan && !engine.ended() &&
            sleepDeadline.get()?.remainingMs()?.let {it<=_progress.value.durationMs-_progress.value.positionMs}!=true

    fun invalidatePreloadedSources() {
        fallback.invalidateReady()
        scope.launch { guard.withLock {invalidateGaplessLocked()} }
    }

    fun trimBackgroundMemory() {
        fallback.releaseIdle()
    }

    /** Stops the original player before a karaoke session takes over the output device. */
    fun pauseIfPlaying() {
        val current = _state.value
        if (current.isPlaying || current.isBuffering) changePlayback(false)
    }

    /** Resolves a readable local audio file for karaoke preprocessing without changing playback state. */
    suspend fun resolveAudioPathForKaraoke(track: Track): Path? = try {
        resolveKaraokeAudioPath(track)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

    /** Resolves lyrics for karaoke: current playback lyrics, local .lrc sidecar, native lookup, then title query. */
    suspend fun resolveLyricsForKaraoke(track: Track): ParsedLyrics {
        val current = _state.value
        if (current.currentTrack?.id == track.id && current.lyrics.lines.isNotEmpty()) return current.lyrics
        suspend fun publish(lyrics: ParsedLyrics): ParsedLyrics {
            if (lyrics.lines.isNotEmpty()) {
                guard.withLock {
                    if (_state.value.currentTrack?.id == track.id) {
                        _state.update { it.copy(lyrics = lyrics) }
                    }
                }
            }
            return lyrics
        }
        suspend fun tryLookup(block: suspend () -> ParsedLyrics): ParsedLyrics = try {
            block()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            ParsedLyrics()
        }
        try {
            track.localUri?.takeIf { it.isNotBlank() }?.let { uri ->
                val sidecar = tryLookup { localSidecarLyrics(Path.of(uri)) }
                if (sidecar.lines.isNotEmpty()) return publish(sidecar)
            }
            val resolved = guard.withLock { activeResolved }
            val native = tryLookup { nativeLyricLookup(track, resolved) }
            if (native.lines.isNotEmpty()) return publish(native)
            val queried = tryLookup { queryLyricLookup(track) }
            if (queried.lines.isNotEmpty()) return publish(queried)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
        }
        return ParsedLyrics()
    }

    private suspend fun resolveKaraokeAudioPath(track: Track): Path? = withContext(Dispatchers.IO) {
        fun usable(path: Path?): Path? = path?.takeIf {
            runCatching { Files.isRegularFile(it) && Files.size(it) > 0L }.getOrDefault(false)
        }
        track.localUri?.takeIf { it.isNotBlank() }?.let { uri ->
            val direct = runCatching { directLocalAudioPath(Path.of(uri)) }.getOrNull()
            if (direct != null && Files.isRegularFile(direct)) return@withContext direct
        }
        val downloaded = try { offline(track) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
        if (downloaded != null && Files.isRegularFile(downloaded)) return@withContext downloaded
        val staged = guard.withLock {
            if (_state.value.currentTrack?.id == track.id) usable(stagedPath) else null
        }
        if (staged != null) return@withContext staged
        if (track.source == MusicSource.HTTPS) {
            val (list, entry) = networkTrack(track.id) ?: return@withContext null
            val address = networkAddress(entry.address, URI(list.origin).host.lowercase(Locale.ROOT))
                ?: return@withContext null
            return@withContext usable(networkStage(address))
        }
        if (track.isLocal) return@withContext null
        val active = scripts()
        if (active.isEmpty()) return@withContext null
        val crossPlatform = stored.value.automaticCrossPlatform
        val linked = if (crossPlatform) (track.alternates + alternateLookup(track)).distinctBy(Track::id) else emptyList()
        val selection = qualityDecision()
        val attempted = HashSet<String>()
        val resolved = fallback.firstPlayable(
            track.copy(alternates = linked), selection.quality, active,
            allowAlternates = crossPlatform,
            discoverAlternates = { codes -> dynamicLookup(track, codes) },
            skipCandidate = { source, _ -> source.id in attempted },
        ) { candidate ->
            if (!attempted.add(candidate.source.id)) return@firstPlayable null
            val file = try { stage(candidate) } catch (cancel: CancellationException) { throw cancel } catch (_: Exception) { null }
                ?: return@firstPlayable null
            val ok = runCatching { Files.isRegularFile(file) && Files.size(file) > 0L }.getOrDefault(false)
            if (ok) file else { runCatching { deleteStaged(file) }; null }
        }
        usable(resolved)
    }

    private fun considerGaplessLocked() {
        val s=_state.value
        val progress=_progress.value
        if(engine.activeLane()<0 || stagedPath!=null || activeRanges?.failed==true || gaplessReady!=null ||
            gaplessJob?.isActive==true || (activeRanges==null && s.currentTrack?.isLocal!=true &&
            s.activeProviderName!="离线下载"))return
        if(sleepDeadline.get()?.remainingMs()?.let {it<=progress.durationMs-progress.positionMs}==true)return
        val plan=DesktopGaplessPlan.plan(s,progress,navigator)?:return
        if(plan==gaplessAttempt)return
        val target=s.queue[plan.nextIndex]
        gaplessAttempt=plan
        val sourceList=if(target.isLocal || target.source==MusicSource.HTTPS)emptyList() else scripts()
        val auth=sourceList.authorizations()
        val quality=if(sourceList.isNotEmpty())qualityDecision() else null
        val crossPlatform=stored.value.automaticCrossPlatform
        gaplessJob=scope.launch {
            val file=runCatching {
                if(target.isLocal)directLocalAudioPath(Path.of(target.localUri ?:return@launch))
                else if(target.source!=MusicSource.HTTPS)offline(target)
                else null
            }.getOrNull()
            if(file!=null) {
                val lyrics=if(target.isLocal)localSidecarLyrics(file) else ParsedLyrics()
                guard.withLock {
                    if(!isActive || !gaplessStillEligible(plan))return@withLock
                    val result=runCatching{engine.queueLocal(file)}.getOrNull()?:return@withLock
                    gaplessReady=GaplessReady(plan,result,target.isLocal,file.name.substringAfterLast(".").uppercase(),lyrics)
                }
            } else if(quality!=null && connectivity.hasInternet()!=false) {
                val candidates=if(crossPlatform)(target.alternates+alternateLookup(target)).distinctBy(Track::id) else emptyList()
                val attempted=HashSet<String>()
                // At most one approved range connection for each script per transition; no full-track
                // download, user credentials, or replay of access refusals during background preparation.
                withTimeoutOrNull(9_000L) {
                    fallback.firstPlayable(target.copy(alternates=candidates),quality.quality,sourceList,
                        allowAlternates=crossPlatform,discoverAlternates={codes->dynamicLookup(target,codes)},
                        skipCandidate={script,_->script.id in attempted}) {candidate->
                        if(!attempted.add(candidate.source.id))return@firstPlayable null
                        val audio=try {range(candidate)} catch(e:CancellationException){throw e}catch(_:Exception){null}
                            ?:return@firstPlayable null
                        var accepted=false
                        try {
                            withTimeoutOrNull(2500L) {
                                guard.withLock {
                                    if(!isActive || !gaplessStillEligible(plan) || scripts().authorizations()!=auth ||
                                        stored.value.automaticCrossPlatform!=crossPlatform || audio.failed)return@withLock
                                    val destination=engine
                                    val prepared=try {
                                        suspendCancellableCoroutine<NativeSoundEngine.QueuedLane?> { ready->
                                            val job=scope.launch {
                                                try {
                                                    ready.resume(destination.prepareRange(audio)) { _,abandoned,_->
                                                        if(abandoned!=null)destination.discardRangePreparation(abandoned,audio.callback)
                                                    }
                                                } catch (error:Exception) {ready.resumeWithException(error)}
                                            }
                                            ready.invokeOnCancellation {audio.close();job.cancel()}
                                        }
                                    } catch(e:CancellationException){throw e}catch(_:Exception){null} ?:return@withLock
                                    if(!gaplessStillEligible(plan) || scripts().authorizations()!=auth || audio.failed ||
                                        !completeDecodedSource(candidate,prepared.duration)) {
                                        if(!completeDecodedSource(candidate,prepared.duration))audio.discardCachedEntity()
                                        audio.close();engine.dropInactiveLane()
                                        return@withLock
                                    }
                                    if(!engine.commitRange(prepared)) {
                                        audio.close()
                                        engine.discardRangePreparation(prepared,audio.callback)
                                        return@withLock
                                    }
                                    gaplessReady=GaplessReady(plan,prepared,false,"",ParsedLyrics(),
                                        AuthorizedGapless(candidate,audio,quality,auth))
                                    accepted=true
                                }
                            }
                            if(accepted) Unit else null
                        } finally {if(!accepted)audio.close()}
                    }
                }
            }
        }
    }

    private fun adoptGaplessLocked():Boolean {
        val ready=gaplessReady?:return false
        if(engine.activeLane()!=ready.native.lane)return false
        gaplessReady=null
        gaplessAttempt=null
        val old=_state.value
        val plan=ready.plan
        val authorized=ready.authorized
        val sourceChanged=authorized!=null && scripts().authorizations()!=authorized.sources
        fun stopUnexpected() {
            engine.pause()
            authorized?.audio?.close()
            playable=false
            _state.update{it.copy(isPlaying=false)}
        }
        if(!plan.stillNext(old,navigator) || sourceChanged) {
            // The OS decoder already crossed the boundary just as the queue changed.
            // Stop the stale lane; do not keep playing without a matching queue item.
            stopUnexpected()
            return false
        }
        val actual=navigator.navigateNext(old.queue.size,old.currentIndex,old.repeatMode,true)
        if(actual !is QueueNavigationOutcome.SwitchTo || actual.targetIndex!=plan.nextIndex) {
            stopUnexpected()
            return false
        }
        activeRanges?.close()
        engine.dropInactiveLane()
        activeRanges=authorized?.audio
        activeResolved=authorized?.candidate?.track
        activeOutputFingerprint=if(authorized!=null)connectivity.outputFingerprint() else null
        failedStreamIds.clear()
        transientStreamRetries=0
        val rows=old.queue.toMutableList()
        rows[plan.nextIndex]=rows[plan.nextIndex].copy(durationMs=ready.native.duration)
        val badge=if(ready.local) {
            // The shared graph may resample; do not mislabel the source's original rate.
            ready.extension
        } else authorized?.candidate?.quality?.badge?.plus(if(authorized.quality.downgradedForMetered)" · 省流" else "")
        val provider=authorized?.candidate?.source?.name ?: if(ready.local)"本地音乐" else "离线下载"
        _progress.update {it.copy(positionMs=engine.position(),durationMs=ready.native.duration)}
        _state.value=old.copy(queue=rows,currentIndex=plan.nextIndex,durationMs=ready.native.duration,
            activeProviderName=provider,activeQualityBadge=badge,
            activeStreamSourceId=authorized?.candidate?.source?.id,lyrics=ready.lyrics,
            canSkipNext=navigator.canSkipNext(rows.size,plan.nextIndex,old.repeatMode),
            canSkipPrevious=navigator.canSkipPrevious(rows.size,plan.nextIndex,old.repeatMode))
        rememberCurrent()
        if(authorized!=null)requestLyrics(rows[plan.nextIndex],authorized.candidate.track)
        persistLocked()
        return true
    }

    private fun invalidateGaplessLocked() {
        gaplessJob?.cancel()
        gaplessJob=null
        gaplessAttempt=null
        val ready=gaplessReady
        if(ready!=null) {
            if(engine.cancelQueue()) {
                ready.authorized?.audio?.close()
                engine.dropInactiveLane()
            } else adoptGaplessLocked()
        }
        gaplessReady=null
    }

    private fun releaseAudio() {
        gaplessJob?.cancel();gaplessJob=null
        gaplessReady?.authorized?.audio?.close();gaplessReady=null
        gaplessAttempt=null
        lyricWorker?.cancel();lyricWorker=null;activeLyricTrack=null
        activeRanges?.close()
        engine.unload()
        activeRanges=null
        stagedPath?.let { runCatching { deleteStaged(it) } }
        stagedPath=null
        playable=false
        activeResolved=null
        activeOutputFingerprint=null
    }

    internal data class TemporaryAudioSummary(val bytes:Long=0,val freed:Long=0,val removed:Int=0,val failed:Int=0)
    /** Only our own staging directory/files; the current decoder and offline files are never touched. */
    suspend fun inspectTemporaryAudio(directory:Path,clear:Boolean=false):TemporaryAudioSummary=withContext(Dispatchers.IO) {
        guard.withLock {
            if(!Files.isDirectory(directory,NOFOLLOW_LINKS)) return@withLock TemporaryAudioSummary()
            val calledFrom=directory.toAbsolutePath().normalize()
            if(directory.toRealPath()!=calledFrom) return@withLock TemporaryAudioSummary()
            val active=stagedPath?.toAbsolutePath()?.normalize()
            var bytes=0L
            var freed=0L
            var removed=0
            var failed=0
            Files.newDirectoryStream(calledFrom,"playing-*.audio").use { nodes ->
                nodes.asSequence().take(256).forEach { file ->
                    if(Files.isRegularFile(file,NOFOLLOW_LINKS)) {
                        val length=runCatching {Files.size(file)}.getOrDefault(0)
                        if(length in 0L..180_000_000L) {
                            if(clear && file!=active) {
                                if(runCatching {Files.deleteIfExists(file)}.getOrDefault(false)) {
                                    removed++;freed+=length
                                } else { failed++;bytes+=length }
                            } else bytes+=length
                        }
                    }
                }
            }
            TemporaryAudioSummary(bytes,freed,removed,failed)
        }
    }
    private fun snapshot():DesktopPlaybackProfile = stored.value.copy(local=_localSongs.value,
        queue=_state.value.queue,queueIndex=_state.value.currentIndex,
        resumeMs=dormantLegacyCursorMs.takeIf{_state.value.currentTrack==null}?:_progress.value.positionMs,
        quality=_quality.value,repeatMode=_state.value.repeatMode,queueSource=_state.value.queueSource)
    private fun rememberCurrent() {
        _state.value.currentTrack?.let { song -> stored.update { it.copy(recent=(listOf(song)+it.recent)
            .distinctBy(Track::id).take(DESKTOP_RECENT_PLAYBACK_SIZE)) } }
    }
    private fun persistLocked() {
        try { writableStore?.save(snapshot()) }
        catch (_:Exception) { _notice.value="本机播放记录没有保存。" }
    }
    fun toggleLocalFavorite(id:String) = scope.launch { guard.withLock {
        stored.update { it.copy(localLoved=if(id in it.localLoved) it.localLoved-id else it.localLoved+id) }
        persistLocked()
    } }
    fun rememberSearch(raw:String) = scope.launch {
        val text=safeSearchTerm(raw) ?: return@launch
        guard.withLock {
            stored.update { it.copy(searchHistory=(listOf(text)+it.searchHistory).distinct().take(DESKTOP_SEARCH_HISTORY_SIZE)) }
            persistLocked()
        }
    }
    fun clearSearchHistory() = scope.launch { guard.withLock {
        stored.update { it.copy(searchHistory=emptyList()) };persistLocked()
    } }
    fun clearRecentPlayback() = scope.launch { guard.withLock {
        stored.update { it.copy(recent=emptyList()) };persistLocked()
    } }
    fun setTheme(mode:ThemeMode) = scope.launch { guard.withLock {
        stored.update { it.copy(theme=mode) };persistLocked()
    } }
    fun setAmbientPalette(palette: AmbientPalette) {
        _state.value = _state.value.copy(ambientPalette = palette)
    }
    fun setAutomaticCrossPlatform(enabled:Boolean)=scope.launch {guard.withLock {
        invalidateGaplessLocked()
        stored.update {it.copy(automaticCrossPlatform=enabled)};persistLocked()
    }}
    fun setMeteredDataSaver(enabled:Boolean)=scope.launch {guard.withLock {
        invalidateGaplessLocked()
        stored.update { it.copy(meteredDataSaver=enabled) };persistLocked()
    }}
    fun setPreferredQuality(value:AudioQuality)=scope.launch {guard.withLock {
        invalidateGaplessLocked()
        _quality.value=value;persistLocked()
    }}
    private fun qualityDecision(override:AudioQuality?=null):DesktopQualityDecision =
        if(override!=null)DesktopQualityDecision(override,false)
        else decideDesktopQuality(_quality.value,stored.value.meteredDataSaver,
            stored.value.meteredDataSaver && meteredNetwork())
    fun setNoAutoStart(stayPaused:Boolean)=scope.launch {guard.withLock {
        stored.update {it.copy(noAutoStart=stayPaused)};persistLocked()
    }}
    /** Called only by the user's normal application launcher. Resumes once, never silently by default. */
    fun applyStartupPlayback():Job? {
        if(!startupApplied.compareAndSet(false,true) || initial.noAutoStart || initialSong==null)return null
        return choose {guard.withLock {
            val now=_state.value
            if(now.currentTrack?.id==initialSong.id && !now.isPlaying && !playable)
                openIndexLocked(now.currentIndex,true)
        }}
    }
    fun setAnimation(enabled:Boolean) = scope.launch { guard.withLock {
        stored.update { it.copy(animatedCover=enabled) };persistLocked()
    } }
    fun setTranslation(enabled:Boolean) = scope.launch { guard.withLock {
        stored.update { it.copy(showLyricTranslation=enabled) };persistLocked()
    } }
    fun setOnlineLyrics(enabled:Boolean) = scope.launch { guard.withLock {
        stored.update { it.copy(onlineLyrics=enabled) }
        val current=_state.value
        if(current.currentTrack?.source==MusicSource.HTTPS) { persistLocked();return@withLock }
        if(current.isPlaying && current.activeProviderName!="离线下载") {
            if(!enabled && current.currentTrack?.isLocal==false)
                _state.update { it.copy(lyrics=ParsedLyrics()) }
            current.currentTrack?.takeUnless(Track::isLocal)?.let { requestLyrics(it,activeLyricTrack) }
        }
        persistLocked()
    } }
    private var activeLyricTrack:Track?=null
    private fun requestLyrics(track:Track,resolvedTrack:Track?=null) {
        if(track.isLocal || track.source==MusicSource.HTTPS)return
        activeLyricTrack=resolvedTrack
        lyricWorker?.cancel()
        lyricWorker=scope.launch {
            val native=nativeLyricLookup(track,resolvedTrack).takeUnless(ParsedLyrics::isEmpty)
            val ready=native?:if(stored.value.onlineLyrics)lyricLookup.lookup(track) else null
            if(ready==null)return@launch
            guard.withLock {
                if(_state.value.currentTrack?.id==track.id && (native!=null || stored.value.onlineLyrics))
                    _state.update { it.copy(lyrics=ready) }
            }
        }
    }
    private fun PlayerState.withNavCapabilities()=copy(
        canSkipPrevious=navigator.canSkipPrevious(queue.size,currentIndex,repeatMode),
        canSkipNext=navigator.canSkipNext(queue.size,currentIndex,repeatMode))
    fun enqueue(song:Track,next:Boolean) = scope.launch { guard.withLock {
        val old=_state.value
        val order=old.queue.toMutableList()
        if(order.isEmpty()) {
            navigator.onQueueReplaced(1,0,old.repeatMode)
            _state.update {it.copy(queue=listOf(song),currentIndex=0,queueSource=null).withNavCapabilities()}
            openIndexLocked(0,true)
            persistLocked()
            return@withLock
        }
        var current=old.currentIndex
        val existing=order.indexOfFirst {it.id==song.id}
        if(existing>=0 && (!next || existing==current)) {
            _notice.value=if(next)"《${song.title}》正在播放" else "《${song.title}》已在播放队列中"
            return@withLock
        }
        if(next) {
            invalidateGaplessLocked()
            if(existing>=0) {
                order.removeAt(existing)
                if(existing<current)current--
            }
            val inserted=(current+1).coerceIn(0,order.size)
            order.add(inserted,song)
            navigator.onTrackInsertedAsPlayNext(existing.takeIf{it>=0},inserted,current,order.size,old.repeatMode)
        } else {
            val wasAtTail=current==order.lastIndex
            order.add(song)
            navigator.onTrackAppendedToQueue(order.lastIndex,current,order.size,old.repeatMode)
            if(wasAtTail || old.repeatMode==RepeatMode.SHUFFLE)invalidateGaplessLocked()
        }
        _state.update {it.copy(queue=order,currentIndex=current).withNavCapabilities()}
        persistLocked()
        _notice.value=if(next)"已加入下一首播放：《${song.title}》" else "已加入播放队列：《${song.title}》"
    } }

    init {
        navigator.onQueueReplaced(initial.queue.size,initial.queueIndex,_state.value.repeatMode)
        _state.update {it.withNavCapabilities()}
        scope.launch {
            while (isActive) {
                // No polling while paused or before the user starts audio.
                _state.first { it.isPlaying }
                delay(if (uiVisible.get()) 250L else 1000L)
                val advance=guard.withLock {
                    if(expireSleepTimerLocked())return@withLock false
                    if(_state.value.isPlaying && (routeFixture?.invoke()==true || engine.needsOutputPause())) {
                        invalidateGaplessLocked()
                        engine.pause()
                        pendingResume=null
                        waitingForInternet.getAndSet(null)?.cancel()
                        _progress.update {it.copy(positionMs=engine.position())}
                        _state.update {it.copy(isPlaying=false)}
                        _notice.value="检测到播放设备变化，已暂停。按播放继续。"
                        persistLocked()
                        return@withLock false
                    }
                    adoptGaplessLocked()
                    val queued=gaplessReady
                    if(queued?.authorized?.audio?.failed==true) {
                        invalidateGaplessLocked()
                        gaplessAttempt=queued.plan
                    }
                    val old = _state.value
                    if (!old.isPlaying) return@withLock false
                    _progress.update {it.copy(positionMs=engine.position())}
                    val end=activeRanges?.failed==true || engine.ended()
                    if(!end)considerGaplessLocked()
                    end
                }
                if(advance)advanceWithoutUserRequest()
            }
        }
    }

    suspend fun scanLocalFolder(folder:Path):Int=withContext(Dispatchers.IO) {
        val scanned=LocalMusicReader.collect(folder).mapNotNull(LocalMusicReader::track)
        guard.withLock {
            val original=_localSongs.value
            val seen=original.mapTo(hashSetOf(),Track::id)
            val updated=scanned.associateBy(Track::id)
            val keep=(original.map { updated[it.id]?:it }+scanned.filter {it.id !in seen}).take(2500)
            _localSongs.value=keep
            persistLocked()
            keep.count { it.id !in seen }
        }
    }

    /** A local import has no dependency on (and no path into) the sync ledger. */
    private fun currentPrivatePlaylist(view:DesktopPlaylistView):DesktopPlaylistView =
        view.copy(privateRows=stored.value.privatePlaylistRows.firstOrNull{it.id==view.id})
    private fun writePrivatePlaylistLocked(id:String,rows:DesktopPrivatePlaylist?) {
        val current=stored.value
        val next=current.privatePlaylistRows.toMutableList()
        val existing=next.indexOfFirst{it.id==id}
        if(existing>=0)next.removeAt(existing)
        if(rows!=null)next.add(if(existing>=0)existing else next.size,rows)
        check(next.size<=com.lxpure.music.domain.model.LibraryLimits.MAX_TOTAL_PLAYLISTS) {"本机歌单数量已达上限。"}
        check(next.sumOf {it.rows.size}<=5_000) {"仅本机的歌单条目已达本机容量上限。"}
        // Persist first. A decryption or write failure cannot leave the UI believing an edit was saved.
        val updated=current.copy(privatePlaylistRows=next)
        val safe=writableStore ?: error("本机加密资料不可写，未修改歌单。")
        safe.save(updated)
        stored.value=updated
    }
    suspend fun addPrivatePlaylistTrack(view:DesktopPlaylistView,track:Track):PrivatePlaylistChange=guard.withLock {
        val list=currentPrivatePlaylist(view)
        val updated=planPrivatePlaylistAdd(list,track) ?: return@withLock PrivatePlaylistChange.DUPLICATE
        writePrivatePlaylistLocked(list.id,updated)
        PrivatePlaylistChange.ADDED
    }
    suspend fun removePrivatePlaylistTrack(view:DesktopPlaylistView,trackId:String):PrivatePlaylistChange=guard.withLock {
        val list=currentPrivatePlaylist(view)
        if(!list.isPrivate(trackId))return@withLock PrivatePlaylistChange.BOUNDARY
        val ids=list.privateRows?.rows.orEmpty().mapTo(hashSetOf()){it.track.id}-trackId
        writePrivatePlaylistLocked(list.id,privateListFromOrder(list,list.tracks.filterNot{it.id==trackId},ids))
        PrivatePlaylistChange.REMOVED
    }
    suspend fun movePrivatePlaylistTrack(view:DesktopPlaylistView,trackId:String,direction:Int):PrivatePlaylistChange=guard.withLock {
        require(direction==1 || direction==-1)
        val list=currentPrivatePlaylist(view)
        val order=list.tracks.toMutableList()
        val from=order.indexOfFirst{it.id==trackId}
        val to=from+direction
        if(from<0 || to !in order.indices)return@withLock PrivatePlaylistChange.BOUNDARY
        val privateIds=list.privateRows?.rows.orEmpty().mapTo(hashSetOf()){it.track.id}
        // Swapping adjacent local and shared rows changes no server order. Never touch the LX ledger.
        require(order[from].id in privateIds || order[to].id in privateIds)
        val moved=order.removeAt(from);order.add(to,moved)
        writePrivatePlaylistLocked(list.id,privateListFromOrder(list,order,privateIds))
        PrivatePlaylistChange.MOVED
    }
    suspend fun updatePrivatePlaylistTitle(view:DesktopPlaylistView,title:String)=guard.withLock {
        val list=currentPrivatePlaylist(view)
        list.privateRows?.let { rows ->
            val renamed=rows.copy(title=title).valid()?:error("无效的歌单名称。")
            writePrivatePlaylistLocked(list.id,renamed)
        }
    }
    suspend fun deletePrivatePlaylist(id:String)=guard.withLock {
        if(stored.value.privatePlaylistRows.any{it.id==id})writePrivatePlaylistLocked(id,null)
    }

    suspend fun saveLocalPlaylist(proposal:LocalPlaylistProposal):Boolean=withContext(Dispatchers.IO) {
        guard.withLock {
            val target=writableStore ?: error("本机音乐库无法安全保存。")
            val playlist=proposal.playlist.valid() ?: error("本地歌单无效。")
            val local=snapshot()
            if(local.localPlaylists.any { it.id==playlist.id }) return@withLock false
            require(local.localPlaylists.size<MAX_LOCAL_PLAYLISTS) {"最多保留 $MAX_LOCAL_PLAYLISTS 个本地歌单。"}
            require(proposal.songs.map(Track::id)==playlist.trackIds &&
                proposal.songs.all {it.isLocal && it.source==MusicSource.LOCAL && !it.localUri.isNullOrBlank()})
            val songs=(local.local+proposal.songs).distinctBy(Track::id)
            require(songs.size<=2500) {"本机音乐库已满，未导入任何曲目。"}
            val updated=local.copy(local=songs,localPlaylists=local.localPlaylists+playlist)
            target.save(updated)
            _localSongs.value=songs
            stored.value=updated
            true
        }
    }
    /** Qishui is not representable in the official LX sync protocol; store only private metadata. */
    suspend fun savePrivateCataloguePlaylist(detail:MobilePlaylistDetail,chart:Boolean):String?=withContext(Dispatchers.IO) {
        guard.withLock {
            val target=writableStore?:error("本机音乐库无法安全保存。")
            require(detail.playlist.source==MusicSource.SODA && !detail.hasMore)
            val id=(if(chart)"soda_chart_" else "soda_")+detail.playlist.id
            val local=snapshot()
            if(local.localPlaylists.any{it.id==id})return@withLock null
            require(local.localPlaylists.size<MAX_LOCAL_PLAYLISTS) {"本机歌单已经达到上限。"}
            val rows=detail.tracks
            val title=detail.playlist.name.filterNot(Char::isISOControl).trim().take(100)
            val playlist=DesktopLocalPlaylist(id,title,rows.map(Track::id),rows,detail.playlist.coverUrl)
                .valid()?:error("汽水音乐没有返回可完整保存的曲目。")
            val updated=local.copy(localPlaylists=local.localPlaylists+playlist)
            target.save(updated)
            stored.value=updated
            id
        }
    }
    suspend fun removeLocalPlaylist(id:String):Boolean=withContext(Dispatchers.IO) {
        guard.withLock {
            val target=writableStore ?: error("本机音乐库无法安全保存。")
            val local=snapshot()
            val lists=local.localPlaylists.filterNot {it.id==id}
            if(lists.size==local.localPlaylists.size)return@withLock false
            val updated=local.copy(localPlaylists=lists)
            target.save(updated)
            stored.value=updated
            true
        }
    }

    suspend fun saveNetworkPlaylist(proposal:DesktopNetworkPlaylistProposal,lyrics:Boolean):Boolean=withContext(Dispatchers.IO) {
        guard.withLock {
            val target=writableStore?:error("本机音乐库无法安全保存。")
            val playlist=proposal.playlist.copy(loadLyrics=lyrics).valid()?:error("网络歌单无效。")
            val current=snapshot()
            if(current.networkPlaylists.any{it.id==playlist.id})return@withLock false
            require(current.networkPlaylists.size<MAX_NETWORK_PLAYLISTS){"最多保存 $MAX_NETWORK_PLAYLISTS 个网络歌单。"}
            val next=current.copy(networkPlaylists=current.networkPlaylists+playlist)
            target.save(next)
            stored.value=next
            true
        }
    }
    suspend fun removeNetworkPlaylist(id:String):Boolean=withContext(Dispatchers.IO) {
        guard.withLock {
            val target=writableStore?:error("本机音乐库无法安全保存。")
            val current=snapshot()
            val remaining=current.networkPlaylists.filterNot{it.id==id}
            if(remaining.size==current.networkPlaylists.size)return@withLock false
            val kept=remaining.flatMap{it.rows}.mapTo(hashSetOf(),DesktopNetworkTrack::id)
            val next=current.copy(networkPlaylists=remaining,
                recent=current.recent.filter{it.source!=MusicSource.HTTPS || it.id in kept},
                localLoved=current.localLoved.filterTo(hashSetOf()){!it.startsWith("https_") || it in kept})
            target.save(next)
            stored.value=next
            true
        }
    }
    private fun networkTrack(id:String):Pair<DesktopNetworkPlaylist,DesktopNetworkTrack>? =
        stored.value.networkPlaylists.firstNotNullOfOrNull{list->list.rows.firstOrNull{it.id==id}?.let{list to it}}

    private fun requestNetworkLyrics(song:Track,address:URI) {
        lyricWorker?.cancel()
        lyricWorker=scope.launch {
            val lyric=lyricSidecarFor(address)?.let(networkLyrics) ?:return@launch
            val translation=lyricSidecarFor(address,true)?.let(networkLyrics)
            val parsed=LrcParser.parse(lyric,translation)
            if(parsed.lines.isEmpty())return@launch
            guard.withLock {
                if(_state.value.currentTrack?.id==song.id && networkTrack(song.id)?.first?.loadLyrics==true)
                    _state.update{it.copy(lyrics=parsed)}
            }
        }
    }

    private suspend fun openNetworkTrack(song:Track,index:Int,play:Boolean,resume:Long,recovering:Boolean) {
        try {
            val (list,track)=networkTrack(song.id) ?:error("该网络歌单已从本机移除。")
            val address=networkAddress(track.address,URI(list.origin).host.lowercase(Locale.ROOT))
                ?:error("此音频不符合网络歌单的 HTTPS 地址规则。")
            var duration=0L
            if(!recovering) {
                val reader=try {networkRange(address)}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
                if(reader!=null) {
                    activeRanges=reader
                    try {
                        duration=openRange(reader)
                        check(duration>0L && !reader.failed)
                    } catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){reader.close();engine.unload();activeRanges=null;duration=0}
                }
            }
            if(duration==0L) {
                val file=networkStage(address)?:error("这个 HTTPS 音频目前不可用，未更改歌单。")
                stagedPath=file
                duration=engine.open(file)
                check(duration>0L){"网络地址没有返回可播放的音频。"}
            }
            val start=resume.coerceIn(0L,duration-1)
            if(start>0)engine.seek(start)
            engine.volume(stored.value.gain)
            if(play)engine.play()
            playable=true
            _progress.value=audioProgress(positionMs=start,durationMs=duration)
            _state.update { now ->
                val rows=now.queue.toMutableList()
                rows[index]=song.copy(durationMs=duration)
                now.copy(queue=rows,currentIndex=index,isPlaying=play,isBuffering=false,durationMs=duration,
                    activeProviderName="网络歌单",activeStreamSourceId=song.id,activeQualityBadge="HTTPS",
                    canSkipPrevious=navigator.canSkipPrevious(rows.size,index,now.repeatMode),
                    canSkipNext=navigator.canSkipNext(rows.size,index,now.repeatMode))
            }
            if(play) {
                rememberCurrent()
                if(list.loadLyrics)requestNetworkLyrics(song,address)
            }
            persistLocked()
        } catch(cancel:CancellationException) {
            releaseAudio()
            _state.update {it.copy(isBuffering=false,isPlaying=false)}
            throw cancel
        } catch(error:Exception) {
            releaseAudio()
            _state.update {it.copy(isBuffering=false,isPlaying=false)}
            _notice.value=error.message?:"网络音频没有成功播放。"
        }
    }

    suspend fun open(files: List<Path>, play: Boolean = true) = choose {
        val songs=files.distinct().take(250).mapNotNull(LocalMusicReader::track)
        guard.withLock {
            if (songs.isEmpty()) {
                _notice.value="未选中可播放的 ${LocalMusicReader.supportedDescription}。"
                return@withLock
            }
            _localSongs.update { (songs+it).distinctBy(Track::id).take(2500) }
            _state.update { it.copy(queue=songs,currentIndex=0,queueSource=PlaybackQueueSource(QueueSourceType.LOCAL,"本地音乐")) }
            navigator.onQueueReplaced(songs.size,0,_state.value.repeatMode)
            openIndexLocked(0,play)
        }
    }.join()

    fun playRows(rows: List<Track>, index: Int, source:PlaybackQueueSource?=null) = choose {
        guard.withLock {
            if (index !in rows.indices) return@withLock
            _state.update { it.copy(queue=rows,currentIndex=index,queueSource=source?.normalizedDesktopOrigin()) }
            navigator.onQueueReplaced(rows.size,index,_state.value.repeatMode)
            openIndexLocked(index,true,askMedia=true)
        }
    }
    fun selectQuality(value:AudioQuality) = choose { guard.withLock {
        invalidateGaplessLocked()
        _quality.value=value
        val current=_state.value
        if (current.currentTrack?.let{!it.isLocal && it.source!=MusicSource.HTTPS}==true) {
            pendingResume=current.currentTrack?.id?.let { it to _progress.value.positionMs }
            openIndexLocked(current.currentIndex,current.isPlaying,qualityOverride=value)
        }
        persistLocked()
    } }
    private data class ManualSnapshot(val index:Int,val track:Track,val currentSource:String?,val currentPlatform:String,
        val crossPlatform:Boolean,val quality:DesktopQualityDecision)
    private inner class PreparedManualAudio(val candidate:ScriptCandidate):AutoCloseable {
        val destination=NativeSoundEngine(silentEngine)
        var range:DesktopAudioRanges?=null
        var file:Path?=null
        var duration=0L
        var transferred=false
        override fun close() {
            if(transferred)return
            range?.close()
            destination.close()
            file?.let {runCatching{deleteStaged(it)}}
        }
    }

    private fun completeDecodedSource(candidate:ScriptCandidate,duration:Long):Boolean =
        duration>0L && !DesktopPlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
            candidate.track.durationMs,duration,isLocalOrOfflineTrack=false)

    private suspend fun prepareManualAudio(candidate:ScriptCandidate,timeoutMs:Long):PreparedManualAudio? {
        val prepared=PreparedManualAudio(candidate)
        var keep=false
        try {
            val ok=withTimeoutOrNull(timeoutMs) {
                prepared.range=try {range(candidate)} catch(c:CancellationException){throw c}catch(_:Exception){null}
                prepared.range?.let { reader ->
                    try {
                        prepared.duration=openRange(reader,prepared.destination)
                        if(!completeDecodedSource(candidate,prepared.duration) || reader.failed)reader.discardCachedEntity()
                        check(completeDecodedSource(candidate,prepared.duration) && !reader.failed)
                        return@withTimeoutOrNull true
                    } catch(c:CancellationException){throw c}
                    catch(_:Exception){
                        reader.close();prepared.destination.unload();prepared.range=null
                    }
                }
                prepared.file=try {stage(candidate)} catch(c:CancellationException){throw c}catch(_:Exception){null}
                val file=prepared.file?:return@withTimeoutOrNull false
                prepared.duration=runCatching{prepared.destination.open(file)}.getOrDefault(0L)
                completeDecodedSource(candidate,prepared.duration)
            }==true
            if(!ok)return null
            keep=true
            return prepared
        } finally {if(!keep)prepared.close()}
    }

    /**
     * Android switchSource: choosing a named source locks the lookup to that source; the old
     * decoder keeps playing until a verified replacement can resume at the live position.
     * Automatic swap excludes the current source/platform pair, not the whole source.
     */
    fun trySource(id:String?):Job {
        val job=scope.launch(start=CoroutineStart.LAZY) {
            val owner=coroutineContext[Job]
            val request=guard.withLock {
                val current=_state.value
                val song=current.currentTrack?:return@withLock null
                if(song.isLocal || song.source==MusicSource.HTTPS)return@withLock null
                ManualSnapshot(current.currentIndex,song,current.activeStreamSourceId,activeResolved?.source?.code?:song.source.code,
                    stored.value.automaticCrossPlatform,qualityDecision())
            }?:return@launch
            val eligible=runCatching(scripts).getOrDefault(emptyList()).filter{ id==null || it.id==id }
            var prepared:PreparedManualAudio?=null
            try {
                val linked=if(request.crossPlatform)(request.track.alternates+alternateLookup(request.track))
                    .distinctBy(Track::id) else emptyList()
                prepared=fallback.firstPlayable(request.track.copy(alternates=linked),request.quality.quality,eligible,
                    allowAlternates=request.crossPlatform,
                    discoverAlternates={codes->dynamicLookup(request.track,codes)},
                    skipCandidate={source,track->
                        id==null && source.id==request.currentSource && track.source.code==request.currentPlatform
                    }) { candidate ->
                    prepareManualAudio(candidate,if(eligible.size>1)sourceCandidateTimeoutMs else 18_000L)
                }
                guard.withLock {
                    val latest=_state.value
                    if(manualTransition.get()!=owner || latest.currentTrack?.id!=request.track.id ||
                        latest.currentIndex!=request.index)return@withLock
                    val verified=prepared
                    if(verified==null) {
                        _notice.value=if(id==null)"没有其他能播放这首歌曲的已授权音源。原播放未中断。"
                            else "指定的音源无法播放这首歌曲。原播放未中断。"
                        return@withLock
                    }
                    val old=engine
                    val oldPath=stagedPath
                    val oldRanges=activeRanges
                    val wasPlaying=latest.isPlaying
                    val livePos=engine.position().coerceIn(0L,verified.duration-1)
                    try {
                        if(livePos>0)verified.destination.seek(livePos)
                        verified.destination.volume(stored.value.gain)
                        if(wasPlaying) {
                            old.pause()
                            try {verified.destination.play()} catch(e:Exception) {old.play();throw e}
                        }
                    } catch(_:Exception) {
                        _notice.value="新音源无法接续；保留原音源。"
                        return@withLock
                    }
                    engine=verified.destination
                    activeRanges=verified.range
                    stagedPath=verified.file
                    activeResolved=verified.candidate.track
                    activeOutputFingerprint=connectivity.outputFingerprint()
                    verified.transferred=true
                    failedStreamIds.clear()
                    transientStreamRetries=0
                    oldRanges?.close();old.close()
                    oldPath?.takeIf {it!=stagedPath}?.let{runCatching{deleteStaged(it)}}
                    val rows=latest.queue.toMutableList()
                    val updated=request.track.copy(durationMs=verified.duration)
                    rows[request.index]=updated
                    _progress.update {it.copy(positionMs=livePos,durationMs=verified.duration)}
                    _state.value=latest.copy(queue=rows,isPlaying=wasPlaying,isBuffering=false,durationMs=verified.duration,
                        activeProviderName=verified.candidate.source.name,activeQualityBadge=verified.candidate.quality.badge+
                            (if(request.quality.downgradedForMetered)" · 省流" else ""),
                        activeStreamSourceId=verified.candidate.source.id)
                    playable=true
                    _notice.value=null
                    if(wasPlaying)requestLyrics(updated,verified.candidate.track)
                    persistLocked()
                }
            } catch(c:CancellationException){throw c}
            catch(_:Exception){
                if(manualTransition.get()==owner)_notice.value="未能切换音源，原播放未改变。"
            } finally {prepared?.close()}
        }
        waitingForInternet.getAndSet(null)?.cancel()
        manualTransition.getAndSet(job)?.cancel()
        job.invokeOnCompletion{manualTransition.compareAndSet(job,null)}
        job.start()
        return job
    }
    /** Android's two-minute recovery window; only armed after a proven transient stream break
     * and an OS-reported outage. No regular polling while audio is healthy or paused.
     */
    private fun armNetworkResumeLocked(song:Track,index:Int,position:Long,preferred:String):Boolean {
        if(song.source==MusicSource.HTTPS || song.isLocal || scripts().none{it.id==preferred})return false
        val originalOutput=activeOutputFingerprint?:return false
        if(connectivity.hasInternet()!=false)return false
        if(connectivity.outputFingerprint()!=originalOutput)return false
        releaseAudio()
        pendingResume=song.id to position
        _progress.update {it.copy(positionMs=position)}
        _state.update {it.copy(isPlaying=false,isBuffering=false)}
        _notice.value="网络连接已中断，2 分钟内恢复后会在原输出设备续播。"
        val started=System.nanoTime()
        val wait=scope.launch(start=CoroutineStart.LAZY) {
            val owner=coroutineContext[Job]
            while(isActive && (System.nanoTime()-started)/1_000_000L<networkWindowMs) {
                delay(networkCheckMs.coerceAtLeast(50))
                val expired=(System.nanoTime()-started)/1_000_000L>=networkWindowMs
                val sameOutput=connectivity.outputFingerprint()==originalOutput
                val connection=if(sameOutput && !expired)connectivity.hasInternet() else null
                if(sameOutput && !expired && connection==false)continue
                guard.withLock {
                    if(waitingForInternet.get()!=owner)return@withLock
                    val current=_state.value
                    if(expireSleepTimerLocked())return@withLock
                    if(!sameOutput || expired || connection==null ||
                        current.currentTrack?.id!=song.id || current.currentIndex!=index ||
                        current.isPlaying || current.isBuffering || scripts().none{it.id==preferred}) {
                        _notice.value=if(!sameOutput)"声音输出设备已改变，已取消自动续播。" else "请点击播放重新连接。"
                        return@withLock
                    }
                    // Preserve the exact stream/provider and original playback cursor. A change in
                    // route, user intent or connection never triggers a new automatic retry.
                    transientStreamRetries=0
                    pendingResume=song.id to _progress.value.positionMs.coerceAtLeast(0)
                    openIndexLocked(index,true,prefer=preferred,forceSource=true,recovering=true)
                }
                break
            }
        }
        waitingForInternet.getAndSet(wait)?.cancel()
        wait.invokeOnCompletion{waitingForInternet.compareAndSet(wait,null)}
        wait.start()
        return true
    }
    private suspend fun recoverRangeLocked() {
        val now=_state.value
        val song=now.currentTrack ?: return
        val failed=now.activeStreamSourceId ?: return
        val previous=activeRanges?.failure
        if(previous!=AudioRangeFailure.TRANSIENT)activeRanges?.discardCachedEntity()
        val retryDelay=if(song.source!=MusicSource.HTTPS && previous==AudioRangeFailure.TRANSIENT)
            DesktopPlaybackRecoveryPolicy.knownTransientRetryDelay(transientStreamRetries) else null
        val position=maxOf(_progress.value.positionMs,engine.position())
        if(previous==AudioRangeFailure.TRANSIENT && armNetworkResumeLocked(song,now.currentIndex,position,failed))return
        pendingResume=song.id to position
        if(retryDelay!=null) {
            transientStreamRetries++
            engine.pause()
            _state.update{ it.copy(isPlaying=false,isBuffering=true) }
            delay(retryDelay)
            openIndexLocked(now.currentIndex,true,prefer=failed,forceSource=true,recovering=true)
        } else {
            // Explicit access refusal, invalid response or exhausted network retry. Never ask
            // the same refused source again as part of this recovery.
            failedStreamIds.add(failed)
            if(song.source==MusicSource.HTTPS && previous==AudioRangeFailure.REFUSED) {
                releaseAudio()
                _state.update{it.copy(isPlaying=false,isBuffering=false)}
                _notice.value="网络歌单服务拒绝继续读取；没有自动重试。"
                return
            }
            openIndexLocked(now.currentIndex,true,forceSource=true,recovering=true)
        }
    }
    private suspend fun openIndexLocked(index: Int, play: Boolean, prefer:String?=null, exclude:String?=null,
        forceSource:Boolean=false,recovering:Boolean=false,qualityOverride:AudioQuality?=null,askMedia:Boolean=false) {
        val s = _state.value
        val song = s.queue.getOrNull(index) ?: return
        dormantLegacyCursorMs=null
        if(!recovering) {failedStreamIds.clear();transientStreamRetries=0}
        val resume=pendingResume?.takeIf { it.first==song.id }?.second ?: 0L
        pendingResume=null
        releaseAudio()
        _notice.value=null
        _progress.value=audioProgress()
        _state.update { it.copy(currentIndex=index,isPlaying=false,isBuffering=true,durationMs=0,
            lyrics=LrcParser.parse(null,null),activeProviderName=null,activeQualityBadge=null,activeStreamSourceId=null) }
        if(song.source==MusicSource.HTTPS) {
            openNetworkTrack(song,index,play,resume,recovering)
            return
        }
        if (!song.isLocal) {
            val downloaded=if(forceSource)null else offline(song)
            if(downloaded!=null && openDownloaded(song,index,play,resume,downloaded)) return
            openSourceTrack(song,index,play,resume,prefer,exclude,qualityDecision(qualityOverride),askMedia)
            return
        }
        try {
            val path=directLocalAudioPath(Path.of(song.localUri ?: error("本地文件地址已失效。")))
            val decodedLength=engine.open(path)
            // STREAMINFO may deliberately leave the length unknown for Ogg FLAC.
            // The bounded local scan verified its same-stream final granule.
            val duration=decodedLength.takeIf{it>0L} ?: song.durationMs
            val summary = when {
                path.name.endsWith(".flac",true) -> "FLAC · "+(engine.rate()/1000)+" kHz"
                else -> path.name.substringAfterLast(".").uppercase()
            }
            val start=resume.coerceIn(0,(duration-1).coerceAtLeast(0))
            if(start>0) engine.seek(start)
            engine.volume(stored.value.gain)
            _progress.value = audioProgress(positionMs=start,durationMs=duration)
            val lyrics=localSidecarLyrics(path)
            if (play) engine.play()
            playable=true
            _state.update { now ->
                val src=now.queue.toMutableList()
                src[index]=song.copy(durationMs=duration)
                now.copy(queue=src,currentIndex=index,isPlaying=play,isBuffering=false,durationMs=duration,
                    activeProviderName="本地音乐",activeQualityBadge=summary,lyrics=lyrics,
                    canSkipPrevious=navigator.canSkipPrevious(src.size,index,now.repeatMode),
                    canSkipNext=navigator.canSkipNext(src.size,index,now.repeatMode))
            }
            if(play) rememberCurrent()
            persistLocked()
        } catch (e: Exception) {
            _state.update { it.copy(isBuffering=false,isPlaying=false) }
            _notice.value=e.message ?: "打开音频失败"
        }
    }

    private fun openDownloaded(song:Track,index:Int,play:Boolean,resume:Long,file:Path):Boolean {
        try {
            val duration=engine.open(file)
            check(duration>0L)
            val start=resume.coerceIn(0,duration-1)
            if(start>0) engine.seek(start)
            engine.volume(stored.value.gain)
            if(play) engine.play()
            playable=true
            _progress.value=audioProgress(positionMs=start,durationMs=duration)
            _state.update { now ->
                val rows=now.queue.toMutableList()
                rows[index]=song.copy(durationMs=duration)
                now.copy(queue=rows,currentIndex=index,isPlaying=play,isBuffering=false,durationMs=duration,
                    activeProviderName="离线下载",
                    canSkipPrevious=navigator.canSkipPrevious(rows.size,index,now.repeatMode),
                    canSkipNext=navigator.canSkipNext(rows.size,index,now.repeatMode))
            }
            if(play) rememberCurrent()
            if(!play && song.source!=MusicSource.HTTPS && _state.value.lyrics.lines.isEmpty()) requestLyrics(song)
            persistLocked()
            return true
        } catch (_: Exception) {
            engine.unload()
            return false
        }
    }

    private data class StagedAudio(val duration:Long,val candidate:ScriptCandidate)
    private suspend fun openRange(reader:DesktopAudioRanges,decoder:NativeSoundEngine=engine):Long = suspendCancellableCoroutine { ready->
        val opening=scope.launch(Dispatchers.IO) {
            try { ready.resume(decoder.openRange(reader)) }
            catch (failure:Exception) { ready.resumeWithException(failure) }
        }
        ready.invokeOnCancellation {reader.close();opening.cancel()}
    }
    /** A stalled CDN must not consume the entire budget and starve the next authorized source. */
    private suspend fun acceptBoundedSource(candidate:ScriptCandidate,play:Boolean,resume:Long,timeoutMs:Long):StagedAudio? {
        var reader:DesktopAudioRanges?=null
        var file:Path?=null
        var keep=false
        try {
            val playable=withTimeoutOrNull(timeoutMs) {
                val stream=try {range(candidate)}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
                if(stream!=null) {
                    reader=stream
                    activeRanges=stream
                    try {
                        val duration=openRange(stream)
                        if(!completeDecodedSource(candidate,duration) || stream.failed)stream.discardCachedEntity()
                        check(completeDecodedSource(candidate,duration) && !stream.failed)
                        if(resume>0L)engine.seek(resume.coerceAtMost(duration-1))
                        engine.volume(stored.value.gain)
                        if(play)engine.play()
                        return@withTimeoutOrNull StagedAudio(duration,candidate)
                    } catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){
                        stream.close();engine.unload();activeRanges=null;reader=null
                    }
                }
                val ready=try {stage(candidate)}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
                    ?:return@withTimeoutOrNull null
                file=ready
                try {
                    val duration=engine.open(ready)
                    check(completeDecodedSource(candidate,duration))
                    if(resume>0L)engine.seek(resume.coerceAtMost(duration-1))
                    engine.volume(stored.value.gain)
                    if(play)engine.play()
                    StagedAudio(duration,candidate)
                } catch(_:Exception){null}
            }
            if(playable!=null) {
                stagedPath=file
                keep=true
            }
            return playable
        } finally {
            if(!keep) {
                reader?.close()
                if(activeRanges===reader)activeRanges=null
                engine.unload()
                file?.let {runCatching{deleteStaged(it)}}
            }
        }
    }

    private suspend fun openSourceTrack(song:Track,index:Int,play:Boolean,resume:Long,prefer:String?,exclude:String?,selection:DesktopQualityDecision,askMedia:Boolean) {
        val active = runCatching(scripts).getOrDefault(emptyList()).filter { it.id!=exclude && it.id !in failedStreamIds }
        try {
            check(active.isNotEmpty()) {
                if(failedStreamIds.isNotEmpty())"当前音源已中断，没有其他已授权音源可接续。"
                else "还没有启用自定义音源，请在设置导入。"
            }
            val crossPlatform=stored.value.automaticCrossPlatform
            val linked=if(crossPlatform) (song.alternates+alternateLookup(song)).distinctBy(Track::id) else emptyList()
            val sourceFailures=linkedSetOf<com.lxpure.music.core.userapi.DesktopSourceFailure>()
            val resolved=fallback.firstPlayable(song.copy(alternates=linked),selection.quality,active,
                onFailure={sourceFailures.add(it)},
                approveNewMediaOrigin=if(play && askMedia) ::askForAudioOrigin else null,
                allowAlternates=crossPlatform,preferredSourceId=prefer,
                discoverAlternates={codes->dynamicLookup(song,codes)}) { candidate ->
                acceptBoundedSource(candidate,play,resume,if(active.size>1)sourceCandidateTimeoutMs else 30_000L)
            } ?: error((listOf(com.lxpure.music.core.userapi.DesktopSourceFailure.MEDIA_PERMISSION,
                com.lxpure.music.core.userapi.DesktopSourceFailure.MEDIA_UNSAFE) +
                com.lxpure.music.core.userapi.DesktopSourceFailure.entries).firstOrNull{it in sourceFailures}?.hint
                ?:com.lxpure.music.core.userapi.DesktopSourceFailure.UNSUPPORTED.hint)
            playable=true
            activeResolved=resolved.candidate.track
            activeOutputFingerprint=if(play)connectivity.outputFingerprint() else null
            _progress.value=audioProgress(positionMs=resume.coerceAtMost(resolved.duration-1),durationMs=resolved.duration)
            _state.update { now ->
                val rows=now.queue.toMutableList()
                rows[index]=song.copy(durationMs=resolved.duration)
                now.copy(queue=rows,currentIndex=index,isPlaying=play,isBuffering=false,durationMs=resolved.duration,
                    activeProviderName=resolved.candidate.source.name,
                    activeStreamSourceId=resolved.candidate.source.id,
                    activeQualityBadge=resolved.candidate.quality.badge+(if(selection.downgradedForMetered)" · 省流" else ""),
                    canSkipPrevious=navigator.canSkipPrevious(rows.size,index,now.repeatMode),
                    canSkipNext=navigator.canSkipNext(rows.size,index,now.repeatMode))
            }
            if(play) rememberCurrent()
            if(play || (song.source!=MusicSource.HTTPS && _state.value.lyrics.lines.isEmpty()))
                requestLyrics(song.copy(durationMs=resolved.duration),resolved.candidate.track)
            persistLocked()
        } catch (cancel:CancellationException) {
            releaseAudio()
            _state.update { it.copy(isBuffering=false,isPlaying=false) }
            throw cancel
        } catch(e:Exception) {
            releaseAudio()
            _state.update { it.copy(isBuffering=false,isPlaying=false) }
            _notice.value=e.message ?: "播放自定义音源失败。"
        }
    }
    fun toggle():Job=changePlayback(null)
    fun setPlayingFromSystem(playing:Boolean):Job=changePlayback(playing)
    private fun changePlayback(wanted:Boolean?):Job {
        if(wanted==true && waitingForInternet.get()!=null)return scope.launch {}
        if(waitingForInternet.getAndSet(null)?.also{it.cancel()}!=null)return scope.launch {guard.withLock {
            _notice.value="已取消回网自动续播。"
            persistLocked()
        }}
        if(_state.value.isBuffering) {
            if(wanted==true)return scope.launch {}
            return choose { guard.withLock {
                releaseAudio()
                _state.update { it.copy(isPlaying=false,isBuffering=false) }
            } }
        }
        return scope.launch { guard.withLock {
        invalidateGaplessLocked()
        val old=_state.value
        try {
            if (old.currentTrack==null || wanted==old.isPlaying) return@withLock
            if (!playable) { if(wanted!=false)openIndexLocked(old.currentIndex,true,askMedia=true);return@withLock }
            if (old.isPlaying) engine.pause() else {
                if (engine.ended()) engine.seek(0)
                engine.play()
            }
            _state.update { it.copy(isPlaying=!old.isPlaying) }
            if(!old.isPlaying) {
                if(activeResolved!=null)activeOutputFingerprint=connectivity.outputFingerprint()
                rememberCurrent()
                old.currentTrack?.takeIf{it.source==MusicSource.HTTPS && old.lyrics.lines.isEmpty()}?.let{song->
                    networkTrack(song.id)?.takeIf{it.first.loadLyrics}?.second?.address?.let{networkAddress(it)}
                        ?.let{requestNetworkLyrics(song,it)}
                }
            }
            persistLocked()
        } catch(cancel:CancellationException) { throw cancel }
        catch(e: Exception) { _notice.value = e.message }
        } }
    }
    fun seek(ms: Long) = scope.launch { guard.withLock {
        invalidateGaplessLocked()
        if (_state.value.durationMs<=0) return@withLock
        val pos=ms.coerceIn(0,_state.value.durationMs)
        if(waitingForInternet.get()!=null) {
            pendingResume=_state.value.currentTrack?.id?.let{it to pos}
            _progress.update {it.copy(positionMs=pos)}
            persistLocked()
            return@withLock
        }
        try { engine.seek(pos); _progress.update { it.copy(positionMs=pos) };persistLocked() }
        catch(e: Exception) { _notice.value=e.message }
    } }
    fun select(index: Int) = choose { guard.withLock {
        val s=_state.value
        navigator.onManualSelectIndex(s.queue.size,index,s.repeatMode)
        openIndexLocked(index,true,askMedia=true)
    } }
    fun move(next: Boolean) = choose { guard.withLock { moveLocked(next,auto=false) } }
    /** Android's bounded automatic skip: only when the queue itself is advancing, there
     * is a known playable authorized source, and the machine is connected. Never on a
     * manual source/quality selection, an unplayable local file, or the end of a sequence.
     */
    private suspend fun advancePlayableQueue(first:Int,knownSource:String?) {
        var index=first
        val skipped=linkedSetOf<Int>()
        var skippedNotice:String?=null
        while(true) {
            openIndexLocked(index,true)
            val current=_state.value
            if(current.isPlaying) {
                if(skippedNotice!=null)_notice.value=skippedNotice
                return
            }
            val song=current.currentTrack?:return
            if(song.isLocal || song.source==MusicSource.HTTPS || knownSource==null ||
                scripts().none{it.id==knownSource} || connectivity.hasInternet()!=true)return
            if(!skipped.add(index) || skipped.size>=minOf(current.queue.size,DesktopPlaybackRecoveryPolicy.MAX_AUTO_SKIP_CHAIN))
                return
            val planned=DesktopPlaybackRecoveryPolicy.computeAutoSkipNextIndex(current.queue.size,index,current.repeatMode,navigator)
                ?:return
            if(planned in skipped || planned==index)return
            if(current.repeatMode==RepeatMode.SHUFFLE)
                navigator.navigateNext(current.queue.size,index,current.repeatMode,true)
            skippedNotice="《"+song.title+"》没有可用音源，已跳到下一首。"
            index=planned
        }
    }
    private suspend fun moveLocked(next: Boolean, auto: Boolean) {
        val alreadyAdvanced=adoptGaplessLocked()
        if(auto && alreadyAdvanced)return
        invalidateGaplessLocked()
        val s = _state.value
        val result = if (next) navigator.navigateNext(s.queue.size,s.currentIndex,s.repeatMode,auto)
            else navigator.navigatePrevious(s.queue.size,s.currentIndex,s.repeatMode)
        when (result) {
            is QueueNavigationOutcome.SwitchTo -> if(auto)advancePlayableQueue(result.targetIndex,s.activeStreamSourceId)
                else openIndexLocked(result.targetIndex,true,askMedia=true)
            is QueueNavigationOutcome.RestartCurrent -> {
                if (s.currentIndex>=0 && !playable) openIndexLocked(s.currentIndex,true,askMedia=!auto)
                else if (s.currentIndex>=0) {
                    engine.seek(0)
                    engine.play()
                    _progress.update { it.copy(positionMs=0) }
                    _state.update { it.copy(isPlaying=true) }
                }
            }
            is QueueNavigationOutcome.StopAtEnd -> { engine.pause(); _state.update { it.copy(isPlaying=false) } }
            is QueueNavigationOutcome.StayAtBoundary -> _notice.value=result.message
            is QueueNavigationOutcome.NoOp -> Unit
        }
    }
    fun repeat() = scope.launch { guard.withLock {
        invalidateGaplessLocked()
        val s=_state.value
        val next=s.repeatMode.next()
        navigator.onModeChanged(s.queue.size,s.currentIndex,next)
        _state.update { it.copy(repeatMode=next) }
        persistLocked()
    } }
    fun sleep(minutes:Int?)=scope.launch {guard.withLock {
        sleepTimerJob?.cancel()
        invalidateGaplessLocked()
        val selected=minutes?.takeIf{it>0}?.coerceAtMost(720)
        val schedule=selected?.let{SleepDeadline(it*sleepMinuteMs)}
        sleepDeadline.set(schedule)
        _progress.update {it.copy(sleepTimerRemainingMs=schedule?.durationMs)}
        _state.update {it.copy(sleepTimerRemainingMs=schedule?.durationMs)}
        if(schedule==null) {
            _notice.value="已关闭睡眠定时"
            return@withLock
        }
        _notice.value="将在 $selected 分钟后暂停播放"
        // Like Android, the monotonic countdown is independent of playback. No timer at all when disabled.
        sleepTimerJob=scope.launch {
            while(isActive && sleepDeadline.get()===schedule) {
                val remaining=schedule.remainingMs()
                if(remaining==0L) {
                    // A source resolution can hold the playback lock. Stop its wait on expiry rather than
                    // letting the completed request start playing after the sleep timer.
                    if(sleepDeadline.get()===schedule && _state.value.isBuffering)transition.get()?.cancel()
                    guard.withLock {if(sleepDeadline.get()===schedule)expireSleepTimerLocked()}
                    break
                }
                // Updating the countdown must not wait for a decoder or script to release
                // the playback lock. StateFlow retries the update if the user replaced it.
                _progress.update {
                    if(sleepDeadline.get()===schedule)it.copy(sleepTimerRemainingMs=remaining) else it
                }
                delay(minOf(1_000L,remaining))
            }
        }
    } }
    fun volume(value: Float) = scope.launch { guard.withLock {
        if(value.isFinite()) {
            val gain=value.coerceIn(0f,1f)
            stored.update { it.copy(gain=gain) };engine.volume(gain)
        }
    } }
    fun remove(index: Int) = scope.launch { guard.withLock {
        invalidateGaplessLocked()
        val s=_state.value
        if (index !in s.queue.indices) return@withLock
        val rows=s.queue.toMutableList(); rows.removeAt(index)
        if (rows.isEmpty()) {
            waitingForInternet.getAndSet(null)?.cancel()
            navigator.reset()
            releaseAudio()
            _state.value=PlayerState(repeatMode=s.repeatMode,sleepTimerRemainingMs=sleepDeadline.get()?.remainingMs())
            _progress.value=audioProgress()
        } else {
            val newIndex=(if(index<s.currentIndex) s.currentIndex-1 else s.currentIndex).coerceIn(rows.indices)
            navigator.onTrackRemovedFromQueue(index,newIndex,rows.size,s.repeatMode)
            _state.update {it.copy(queue=rows,currentIndex=newIndex).withNavCapabilities()}
            if(index==s.currentIndex) {
                waitingForInternet.getAndSet(null)?.cancel()
                manualTransition.getAndSet(null)?.cancel()
                openIndexLocked(newIndex,true)
            }
        }
        persistLocked()
    } }
    fun clear() = choose { guard.withLock {
        dormantLegacyCursorMs=null
        releaseAudio(); navigator.reset()
        _state.value=PlayerState(repeatMode=_state.value.repeatMode,sleepTimerRemainingMs=sleepDeadline.get()?.remainingMs())
        _progress.value=audioProgress()
        persistLocked()
    } }
    override fun close() {
        fallback.closeReady()
        scope.cancel()
        persistLocked()
        activeRanges?.close()
        gaplessReady?.authorized?.audio?.close()
        engine.close()
        activeRanges=null
        stagedPath?.let { runCatching { deleteStaged(it) } }
    }
}
