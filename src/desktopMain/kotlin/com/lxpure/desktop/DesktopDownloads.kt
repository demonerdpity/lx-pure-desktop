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
import java.security.MessageDigest

/** Requested downloads only; bounded, single-writer, separate from the temporary playback file. */
internal class DesktopDownloads(
    profile:Path,
    private val scripts:()->List<DesktopScript>,
    private val fetch:suspend (ScriptCandidate,Path)->Path?={candidate,root->DesktopSourceHttp.stage(candidate,root)},
    private val resolver:DesktopSourceFallback=DesktopSourceFallback(DesktopScriptRuntime(DesktopSourceHttp))
):AutoCloseable {
    private val root=privateRoot(profile)
    private val cache=privateRoot(root.resolve("audio"))
    private val protection=DesktopProfileProtection(root)
    private val index=root.resolve("downloads.v1.protected")
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val operation=Mutex()
    private val json=Json {ignoreUnknownKeys=true}
    private var done=load()
    private val state=MutableStateFlow(done.map(::display))
    val records=state.asStateFlow()
    private val maxCount=60
    private val maxBytes=1_000_000_000L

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

    fun enqueue(track:Track,quality:AudioQuality,allowAlternates:Boolean=true):Job {
        if(track.isLocal || available(track)!=null ||
            state.value.any { it.trackId==track.id && it.status in listOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING) }) {
            return completedJob()
        }
        val jobRecord=DownloadRecord(track.id,track,quality,DownloadStatus.QUEUED,0f,null,0,null,System.currentTimeMillis())
        update(jobRecord)
        return scope.launch {
            operation.withLock {
                update(jobRecord.copy(status=DownloadStatus.DOWNLOADING))
                var staged:Path?=null
                var published:Path?=null
                try {
                    check(done.size<maxCount && done.sumOf { it.size } < maxBytes) { "离线空间已满，请先移除旧下载。" }
                    val resolved=resolver.firstPlayable(track,quality,scripts(),allowAlternates=allowAlternates) { candidate ->
                        val path=try {fetch(candidate,cache)} catch(cancel:CancellationException) {throw cancel}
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
                    check(size>0 && done.sumOf { it.size }+size<=maxBytes) {"离线空间已满，请先移除旧下载。"}
                    val name=MessageDigest.getInstance("SHA-256").digest(track.id.toByteArray())
                        .take(20).joinToString("") { "%02x".format(it) } + ".audio"
                    val moved=cache.resolve(name)
                    check(!Files.exists(moved,NOFOLLOW_LINKS)) {"已有同名离线文件。"}
                    Files.move(resolved.first,moved,ATOMIC_MOVE)
                    published=moved
                    val next=Saved(track,resolved.second,name,size,System.currentTimeMillis())
                    val fresh=listOf(next)+done
                    save(fresh)
                    done=fresh
                    update(display(next))
                    published=null
                } catch (cancel:CancellationException) {
                    throw cancel
                } catch (error:Exception) {
                    update(jobRecord.copy(status=DownloadStatus.FAILED,errorMessage=error.message ?: "下载失败。"))
                } finally {
                    staged?.let { runCatching { Files.deleteIfExists(it) } }
                    published?.let { runCatching { Files.deleteIfExists(it) } }
                }
            }
        }
    }

    fun remove(id:String,currentlyPlaying: Boolean):Job = scope.launch {
        operation.withLock {
            if(currentlyPlaying) return@withLock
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
        state.update { (listOf(value)+it.filterNot { old -> old.trackId==value.trackId }).take(100) }
    }
    private fun completedJob():Job = Job().also { it.complete() }
    private fun load():List<Saved> {
        val encrypted=readBoundedFile(index,5_000_000L) ?: return emptyList()
        val raw=protection.protect(encrypted,false)
        return try { json.decodeFromString<List<Saved>>(raw.decodeToString()).filter { path(it)!=null }.take(60) }
        finally {raw.fill(0)}
    }
    private fun save(entries:List<Saved>) {
        val bytes=json.encodeToString(entries).encodeToByteArray()
        try {require(bytes.size<4_900_000);writeAtomic(index,protection.protect(bytes,true))}
        finally {bytes.fill(0)}
    }
    override fun close() {scope.cancel()}
}
