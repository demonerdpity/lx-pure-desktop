package com.lxpure.desktop

import com.lxpure.music.core.sync.DesktopProfileProtection
import com.lxpure.music.core.sync.privateRoot
import com.lxpure.music.core.sync.readBoundedFile
import com.lxpure.music.core.sync.writeAtomic
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.ScriptCandidate
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

internal data class BatchDownloadEnqueueResult(
    val queued: Int,
    val skippedExisting: Int,
    val skippedUnsupported: Int
)

/** Requested downloads only; bounded, single-writer, separate from the temporary playback file. */
internal class DesktopDownloads(
    profile:Path,
    private val scripts:()->List<DesktopScript>,
    private val fetch:suspend (ScriptCandidate,Path,(Long,Long?)->Unit)->Path?={c,root,onBytes->DesktopSourceHttp.stage(c,root,onBytes)},
    private val resolver:DesktopSourceFallback=DesktopSourceFallback(DesktopScriptRuntime(DesktopSourceHttp))
):AutoCloseable {
    private val root=privateRoot(profile)
    private val cache=privateRoot(root.resolve("audio"))
    private val protection=DesktopProfileProtection(root)
    private val index=root.resolve("downloads.v1.protected")
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val operation=Mutex()
    private val activeJobs=ConcurrentHashMap<String,Job>()
    private val json=Json {ignoreUnknownKeys=true}
    private var done=load()
    private val state=MutableStateFlow(done.map(::display))
    val records=state.asStateFlow()
    private val maxCount=2000
    private val maxBytes=20_000_000_000L

    @Serializable private data class Saved(val track:Track,val quality:AudioQuality,val fileId:String,
        val size:Long,val storedAt:Long)

    private fun path(item:Saved):Path? {
        if(!item.fileId.matches(Regex("[0-9a-f]{40}\\.audio")))return null
        return cache.resolve(item.fileId).takeIf { Files.isRegularFile(it,NOFOLLOW_LINKS) }
    }
    private fun display(saved:Saved)=DownloadRecord(saved.track.id,saved.track,saved.quality,
        DownloadStatus.COMPLETED,1f,path(saved)?.toString(),saved.size,null,saved.storedAt)
    fun available(track:Track):Path? = records.value.firstOrNull {
        it.trackId==track.id && it.status==DownloadStatus.COMPLETED
    }?.filePath?.let { Path.of(it) }?.takeIf { Files.isRegularFile(it,NOFOLLOW_LINKS) }

    fun completedQuality(track:Track):AudioQuality? = records.value.firstOrNull {
        it.trackId==track.id && it.status==DownloadStatus.COMPLETED &&
            it.filePath?.let { p -> Files.isRegularFile(Path.of(p),NOFOLLOW_LINKS) } == true
    }?.quality

    fun enqueueBatch(tracks:List<Track>,quality:AudioQuality,allowAlternates:Boolean=true):BatchDownloadEnqueueResult {
        var queued=0
        var skippedExisting=0
        var skippedUnsupported=0
        for(track in tracks.distinctBy(Track::id)) {
            if(track.isLocal || track.source==MusicSource.HTTPS) {
                skippedUnsupported++
                continue
            }
            val existingQuality=completedQuality(track)
            if((existingQuality!=null && existingQuality.priority>=quality.priority) || activeJobs.containsKey(track.id)) {
                skippedExisting++
                continue
            }
            enqueue(track,quality,allowAlternates)
            queued++
        }
        return BatchDownloadEnqueueResult(queued,skippedExisting,skippedUnsupported)
    }

    fun enqueue(track:Track,quality:AudioQuality,allowAlternates:Boolean=true):Job {
        if(track.isLocal || track.source==MusicSource.HTTPS)return completedJob()
        val existingQuality=completedQuality(track)
        if(existingQuality!=null && existingQuality.priority>=quality.priority)return completedJob()
        activeJobs[track.id]?.let{return it}
        val jobRecord=DownloadRecord(track.id,track,quality,DownloadStatus.QUEUED,0f,null,0,null,System.currentTimeMillis())
        val job=scope.launch(start=CoroutineStart.LAZY) {
            operation.withLock {
                update(jobRecord.copy(status=DownloadStatus.DOWNLOADING))
                var staged:Path?=null
                var published:Path?=null
                try {
                    val remainingDone=done.filterNot { it.track.id==track.id }
                    val previousSaved=done.firstOrNull { it.track.id==track.id }
                    check(remainingDone.size<maxCount && remainingDone.sumOf { it.size } < maxBytes) { "离线空间已满，请先移除旧下载。" }
                    val resolved=resolver.firstPlayable(track,quality,scripts(),allowAlternates=allowAlternates) { candidate ->
                        val loading=jobRecord.copy(status=DownloadStatus.DOWNLOADING,quality=candidate.quality)
                        update(loading)
                        val path=try {fetch(candidate,cache){transferred,expected->
                            if(transferred>=0) {
                                val progress=if(expected!=null && expected>0)
                                    (transferred.toDouble()/expected).coerceIn(0.0,0.99).toFloat() else 0f
                                state.update { rows -> rows.map { row ->
                                    if(row.trackId==track.id && row.status==DownloadStatus.DOWNLOADING)
                                        loading.copy(progress=progress,totalBytes=expected?:0L,transferredBytes=transferred)
                                    else row
                                }}
                            }
                        }} catch(cancel:CancellationException) {throw cancel}
                        catch (_:Exception) {null} ?: return@firstPlayable null
                        val length=runCatching {
                            NativeSoundEngine(silent=true).use { decoder -> decoder.open(path) }
                        }.getOrDefault(0)
                        val preview=DesktopPlaybackRecoveryPolicy.isSuspectedPreviewOrTruncatedDuration(
                            candidate.track.durationMs,length,isLocalOrOfflineTrack=false)
                        if(length<=0 || preview) { Files.deleteIfExists(path);null } else path to candidate.quality
                    } ?: error("没有可保存且可播放的授权音源。")
                    staged=resolved.first
                    val size=Files.size(resolved.first)
                    check(size>0 && remainingDone.sumOf { it.size }+size<=maxBytes) {"离线空间已满，请先移除旧下载。"}
                    val name=MessageDigest.getInstance("SHA-256").digest(track.id.toByteArray())
                        .take(20).joinToString("") { "%02x".format(it) } + ".audio"
                    val moved=cache.resolve(name)
                    if(previousSaved==null && Files.exists(moved,NOFOLLOW_LINKS)) {
                        Files.deleteIfExists(moved)
                    }
                    try {
                        Files.move(resolved.first,moved,ATOMIC_MOVE,REPLACE_EXISTING)
                    } catch (_:Exception) {
                        Files.move(resolved.first,moved,REPLACE_EXISTING)
                    }
                    published=moved
                    val next=Saved(track,resolved.second,name,size,System.currentTimeMillis())
                    val fresh=listOf(next)+remainingDone
                    save(fresh)
                    done=fresh
                    update(display(next))
                    published=null
                } catch (cancel:CancellationException) {
                    throw cancel
                } catch (error:Exception) {
                    val existing=done.firstOrNull { it.track.id==track.id }
                    if(existing!=null && path(existing)!=null) {
                        update(display(existing))
                    } else {
                        update(jobRecord.copy(status=DownloadStatus.FAILED,errorMessage=error.message ?: "下载失败。"))
                    }
                } finally {
                    staged?.let { runCatching { Files.deleteIfExists(it) } }
                    published?.let { runCatching { Files.deleteIfExists(it) } }
                }
            }
        }
        val previous=activeJobs.putIfAbsent(track.id,job)
        if(previous!=null) {
            job.cancel()
            return previous
        }
        update(jobRecord)
        job.invokeOnCompletion { reason->
            if(activeJobs.remove(track.id,job) && reason is CancellationException) {
                state.update { rows -> rows.filterNot { record ->
                    record.trackId==track.id && record.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING)
                }}
            }
        }
        job.start()
        return job
    }

    fun remove(id:String,currentlyPlaying:Boolean):Job=scope.launch {
        if(currentlyPlaying)return@launch
        activeJobs[id]?.cancelAndJoin()
        operation.withLock {
            val previous=done.find { it.track.id==id }
            val path=previous?.let(::path)
            // Do not hide an in-use file that Windows would not let us remove.
            if(path!=null) Files.deleteIfExists(path)
            val next=done.filterNot { it.track.id==id }
            save(next)
            done=next
            state.update { it.filterNot { record -> record.trackId==id } }
        }
    }

    private fun update(value:DownloadRecord) {
        state.update { (listOf(value)+it.filterNot { old -> old.trackId==value.trackId }).take(maxCount) }
    }
    private fun completedJob():Job = Job().also { it.complete() }
    private fun load():List<Saved> {
        val encrypted=readBoundedFile(index,16_000_000L) ?: return emptyList()
        val raw=protection.protect(encrypted,false)
        return try { json.decodeFromString<List<Saved>>(raw.decodeToString()).filter { path(it)!=null }.take(maxCount) }
        finally {raw.fill(0)}
    }
    private fun save(entries:List<Saved>) {
        val bytes=json.encodeToString(entries).encodeToByteArray()
        try {require(bytes.size<15_500_000);writeAtomic(index,protection.protect(bytes,true))}
        finally {bytes.fill(0)}
    }
    override fun close() {scope.cancel()}
}
