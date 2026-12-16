package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.LrcParser
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.QueueNavigationOutcome
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.ScriptCandidate
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

internal class DesktopSession(
    silent: Boolean = false,
    private val scripts: () -> List<DesktopScript> = { emptyList() },
    private val stage: (ScriptCandidate) -> Path? = { null },
    private val deleteStaged: (Path) -> Unit = { },
    private val fallback: DesktopSourceFallback = DesktopSourceFallback(DesktopScriptRuntime(DesktopSourceHttp))
): AutoCloseable {
    private val engine = NativeSoundEngine(silent)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val guard = Mutex()
    private val navigator = QueueNavigator()
    private val _state = MutableStateFlow(PlayerState())
    val state = _state.asStateFlow()
    private val _progress = MutableStateFlow(PlaybackProgress())
    val progress = _progress.asStateFlow()
    private val _notice = MutableStateFlow<String?>(null)
    val notice = _notice.asStateFlow()
    private var sleepyUntilNanos: Long? = null
    private var stagedPath: Path? = null
    private var playable = false
    private val _localSongs = MutableStateFlow<List<Track>>(emptyList())
    val localSongs = _localSongs.asStateFlow()
    private val _quality = MutableStateFlow(AudioQuality.FLAC)
    val preferredQuality = _quality.asStateFlow()
    private fun releaseAudio() {
        engine.unload()
        stagedPath?.let { runCatching { deleteStaged(it) } }
        stagedPath=null
        playable=false
    }

    init {
        scope.launch {
            while (isActive) {
                val playing = _state.value.isPlaying
                delay(if (playing) 250 else 650)
                guard.withLock {
                    val old = _state.value
                    if (!old.isPlaying) return@withLock
                    _progress.update {
                        it.copy(positionMs=engine.position(),
                            sleepTimerRemainingMs=sleepyUntilNanos?.let { end -> ((end-System.nanoTime())/1_000_000).coerceAtLeast(0) })
                    }
                    if (_progress.value.sleepTimerRemainingMs == 0L) {
                        engine.pause()
                        sleepyUntilNanos=null
                        _progress.update { it.copy(sleepTimerRemainingMs=null) }
                        _state.update { it.copy(isPlaying=false) }
                    } else if (engine.ended()) moveLocked(true,auto=true)
                }
            }
        }
    }

    suspend fun open(files: List<Path>, play: Boolean = true) = withContext(Dispatchers.IO) {
        guard.withLock {
            val songs = files.distinct().take(250).filter { Files.isRegularFile(it) }.map { path ->
                val absolute=path.toAbsolutePath().normalize()
                val id = MessageDigest.getInstance("SHA-256").digest(absolute.toString().toByteArray(StandardCharsets.UTF_8))
                    .take(10).joinToString("") { "%02x".format(it.toInt() and 255) }
                Track(id="local_$id",title=path.nameWithoutExtension,artist="本地音乐",
                    source=MusicSource.LOCAL,localUri=absolute.toString())
            }
            if (songs.isEmpty()) return@withLock
            _localSongs.update { (it+songs).distinctBy(Track::id).take(2500) }
            _state.update { it.copy(queue=songs,currentIndex=0) }
            navigator.onQueueReplaced(songs.size,0,_state.value.repeatMode)
            openIndexLocked(0,play)
        }
    }

    fun playRows(rows: List<Track>, index: Int) = scope.launch {
        guard.withLock {
            if (index !in rows.indices) return@withLock
            _state.update { it.copy(queue=rows,currentIndex=index) }
            navigator.onQueueReplaced(rows.size,index,_state.value.repeatMode)
            openIndexLocked(index,true)
        }
    }
    fun selectQuality(value:AudioQuality) = scope.launch { guard.withLock {
        _quality.value=value
        val current=_state.value
        if (current.currentTrack?.isLocal==false) openIndexLocked(current.currentIndex,current.isPlaying)
    } }
    private suspend fun openIndexLocked(index: Int, play: Boolean) {
        val s = _state.value
        val song = s.queue.getOrNull(index) ?: return
        releaseAudio()
        _notice.value=null
        _progress.value=PlaybackProgress()
        _state.update { it.copy(currentIndex=index,isPlaying=false,isBuffering=true,durationMs=0,
            lyrics=LrcParser.parse(null,null),activeProviderName=null,activeQualityBadge=null) }
        if (!song.isLocal) {
            openSourceTrack(song,index,play)
            return
        }
        try {
            val path = Path.of(song.localUri ?: error("本地文件地址已失效。"))
            val duration = engine.open(path)
            val summary = when {
                path.name.endsWith(".flac",true) -> "FLAC · "+(engine.rate()/1000)+" kHz"
                else -> path.name.substringAfterLast(".").uppercase()
            }
            _progress.value = PlaybackProgress(durationMs=duration)
            val stem=path.nameWithoutExtension
            fun sidecar(name: String): String? = runCatching {
                val text=path.resolveSibling(name)
                if (Files.isRegularFile(text) && Files.size(text)<=262144) Files.readString(text) else null
            }.getOrNull()
            val lyrics=LrcParser.parse(sidecar(stem+".lrc"),sidecar(stem+".tr.lrc"))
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
        } catch (e: Exception) {
            _state.update { it.copy(isBuffering=false,isPlaying=false) }
            _notice.value=e.message ?: "打开音频失败"
        }
    }

    private data class StagedAudio(val path:Path,val duration:Long,val candidate:ScriptCandidate)
    private suspend fun openSourceTrack(song:Track,index:Int,play:Boolean) {
        val active = runCatching(scripts).getOrDefault(emptyList())
        try {
            check(active.isNotEmpty()) { "还没有启用自定义音源，请在设置导入。" }
            val resolved=fallback.firstPlayable(song,_quality.value,active) { candidate ->
                val file = runCatching { stage(candidate) }.getOrNull() ?: return@firstPlayable null
                try {
                    val duration=engine.open(file)
                    check(duration>0L)
                    if(play) engine.play()
                    StagedAudio(file,duration,candidate).also { stagedPath=file }
                } catch (_:Exception) {
                    engine.unload()
                    runCatching { deleteStaged(file) }
                    null
                }
            } ?: error("所有已授权音源都没能播放这首歌；可检查域名权限、脚本或音质。")
            playable=true
            _progress.value=PlaybackProgress(durationMs=resolved.duration)
            _state.update { now ->
                val rows=now.queue.toMutableList()
                rows[index]=song.copy(durationMs=resolved.duration)
                now.copy(queue=rows,currentIndex=index,isPlaying=play,isBuffering=false,durationMs=resolved.duration,
                    activeProviderName=resolved.candidate.source.name,
                    activeQualityBadge=resolved.candidate.quality.badge,
                    canSkipPrevious=navigator.canSkipPrevious(rows.size,index,now.repeatMode),
                    canSkipNext=navigator.canSkipNext(rows.size,index,now.repeatMode))
            }
        } catch (cancel:CancellationException) {
            releaseAudio()
            throw cancel
        } catch(e:Exception) {
            releaseAudio()
            _state.update { it.copy(isBuffering=false,isPlaying=false) }
            _notice.value=e.message ?: "播放自定义音源失败。"
        }
    }
    fun toggle() = scope.launch { guard.withLock {
        val old=_state.value
        try {
            if (old.currentTrack==null) return@withLock
            if (!playable) { openIndexLocked(old.currentIndex,true);return@withLock }
            if (old.isPlaying) engine.pause() else {
                if (engine.ended()) engine.seek(0)
                engine.play()
            }
            _state.update { it.copy(isPlaying=!old.isPlaying) }
        } catch(e: Exception) { _notice.value = e.message }
    } }
    fun seek(ms: Long) = scope.launch { guard.withLock {
        if (_state.value.durationMs<=0) return@withLock
        val pos=ms.coerceIn(0,_state.value.durationMs)
        try { engine.seek(pos); _progress.update { it.copy(positionMs=pos) } }
        catch(e: Exception) { _notice.value=e.message }
    } }
    fun select(index: Int) = scope.launch { guard.withLock {
        val s=_state.value
        navigator.onManualSelectIndex(s.queue.size,index,s.repeatMode)
        openIndexLocked(index,true)
    } }
    fun move(next: Boolean) = scope.launch { guard.withLock { moveLocked(next,auto=false) } }
    private suspend fun moveLocked(next: Boolean, auto: Boolean) {
        val s = _state.value
        val result = if (next) navigator.navigateNext(s.queue.size,s.currentIndex,s.repeatMode,auto)
            else navigator.navigatePrevious(s.queue.size,s.currentIndex,s.repeatMode)
        when (result) {
            is QueueNavigationOutcome.SwitchTo -> openIndexLocked(result.targetIndex,true)
            is QueueNavigationOutcome.RestartCurrent -> {
                if (s.currentIndex>=0 && !playable) openIndexLocked(s.currentIndex,true)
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
        val s=_state.value
        val next=s.repeatMode.next()
        navigator.onModeChanged(s.queue.size,s.currentIndex,next)
        _state.update { it.copy(repeatMode=next) }
    } }
    fun sleep(minutes: Int?) = scope.launch { guard.withLock {
        sleepyUntilNanos=minutes?.let { System.nanoTime()+it.coerceIn(1,720)*60_000_000_000L }
        _progress.update { it.copy(sleepTimerRemainingMs=minutes?.times(60_000L)) }
    } }
    fun volume(value: Float) = scope.launch { guard.withLock { engine.volume(value) } }
    fun remove(index: Int) = scope.launch { guard.withLock {
        val s=_state.value
        if (index !in s.queue.indices) return@withLock
        val rows=s.queue.toMutableList(); rows.removeAt(index)
        if (rows.isEmpty()) {
            releaseAudio(); _state.value=PlayerState(repeatMode=s.repeatMode); _progress.value=PlaybackProgress()
        } else {
            val newIndex=(if(index<s.currentIndex) s.currentIndex-1 else s.currentIndex).coerceIn(rows.indices)
            _state.update { it.copy(queue=rows,currentIndex=newIndex) }
            navigator.onQueueReplaced(rows.size,newIndex,s.repeatMode)
            if(index==s.currentIndex) openIndexLocked(newIndex,s.isPlaying)
        }
    } }
    fun clear() = scope.launch { guard.withLock {
        releaseAudio(); navigator.reset(); _state.value=PlayerState(repeatMode=_state.value.repeatMode)
        _progress.value=PlaybackProgress()
    } }
    override fun close() {
        scope.cancel()
        engine.close()
        stagedPath?.let { runCatching { deleteStaged(it) } }
    }
}
