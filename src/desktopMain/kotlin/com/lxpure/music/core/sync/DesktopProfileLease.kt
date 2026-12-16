package com.lxpure.music.core.sync

import com.sun.jna.Platform
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.util.Comparator

/** Windows package directories are owned by MSI and are never safe for user data. */
internal class DesktopProfileLease private constructor(
    val root:Path,
    private val locks:List<FileChannel>
):AutoCloseable {
    override fun close() { locks.asReversed().forEach { runCatching { it.close() } } }

    companion object {
        internal const val LEGACY_WINDOWS_PROFILE="LXPureDeskCompose"
        internal const val WINDOWS_DATA_DIRECTORY="LXPureDeskData"

        fun open():DesktopProfileLease =
            if(Platform.isWindows()) openWindows(
                Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home")))
            else {
                val current=privateRoot(Path.of(System.getenv("XDG_DATA_HOME")
                    ?: Path.of(System.getProperty("user.home"),".local","share").toString(),"lx-pure-desk-compose"))
                DesktopProfileLease(current,listOf(lock(current.resolve("profile.lock"))))
            }

        /** Legacy lock is retained while the app runs, preventing two sessions on the same old sync identity. */
        internal fun openWindows(local:Path):DesktopProfileLease {
            val parent=local.toRealPath()
            val base=privateRoot(parent.resolve(WINDOWS_DATA_DIRECTORY))
            requirePlainDirectory(parent,base)
            val handles=mutableListOf<FileChannel>()
            try {
                handles+=lock(base.resolve("profile.lock"))
                val old=directory(parent,LEGACY_WINDOWS_PROFILE)
                if(old!=null) handles+=lock(old.resolve("profile.lock"))
                val profile=base.resolve("compose-v1")
                if(present(profile)) requirePlainDirectory(base,profile)
                else installData(base,profile,old)
                return DesktopProfileLease(profile,handles.toList())
            } catch (error:Exception) {
                handles.asReversed().forEach { runCatching { it.close() } }
                throw error
            }
        }

        private fun lock(path:Path):FileChannel {
            val channel=FileChannel.open(path,CREATE,WRITE,NOFOLLOW_LINKS)
            try {
                val acquired=try {channel.tryLock()} catch (_:OverlappingFileLockException) {null}
                if(acquired==null) throw LxSyncException("轻雪音乐或旧版仍在运行。请先从托盘退出，再打开新版。")
                return channel
            } catch(error:Exception) {
                channel.close()
                throw error
            }
        }

        private fun requirePlainDirectory(parent:Path,path:Path) {
            if(!Files.isDirectory(path,NOFOLLOW_LINKS) || path.toRealPath()!=parent.toRealPath().resolve(path.fileName))
                throw LxSyncException("本机资料目录包含无法安全使用的链接，原资料未改动。")
        }
        private fun present(path:Path):Boolean {
            if(Files.exists(path,NOFOLLOW_LINKS)) return true
            if(Files.notExists(path,NOFOLLOW_LINKS)) return false
            throw LxSyncException("无法确认旧版资料是否可读，已停止并保留原资料。")
        }
        private fun directory(parent:Path,name:String):Path? {
            val path=parent.resolve(name)
            if(!present(path)) return null
            requirePlainDirectory(parent,path)
            return path
        }

        private fun installData(base:Path,profile:Path,legacy:Path?) {
            if(legacy==null) {
                privateRoot(profile)
                return
            }
            // The previous install is never modified. Publish only a completed copy, in one rename on the same volume.
            val stage=Files.createTempDirectory(base,".profile-migration-")
            try {
                fun copyFile(source:Path?,destination:Path,name:String,limit:Long) {
                    if(source==null) return
                    val file=source.resolve(name)
                    if(!present(file)) return
                    copyKnown(file,privateRoot(destination).resolve(name),limit)
                }
                copyFile(legacy,stage,"hotkeys.v1.json",4096)
                val sync=directory(legacy,"sync")
                copyFile(sync,stage.resolve("sync"),"playlists.v1.json",20L*1024*1024)
                copyFile(sync,stage.resolve("sync"),"device.dpapi",64*1024)
                copyFile(directory(legacy,"playback"),stage.resolve("playback"),"playback.v1.protected",13_500_000)
                copyFile(directory(legacy,"source-library"),stage.resolve("source-library"),"sources.v1.protected",12_750_000)
                val downloads=directory(legacy,"downloads")
                copyFile(downloads,stage.resolve("downloads"),"downloads.v1.protected",5_000_000)
                val audio=downloads?.let {directory(it,"audio")}
                if(audio!=null) {
                    var count=0
                    var total=0L
                    val output=privateRoot(privateRoot(stage.resolve("downloads")).resolve("audio"))
                    Files.newDirectoryStream(audio) { file -> file.fileName.toString().matches(Regex("[0-9a-f]{40}\\.audio")) }.use {
                        for(file in it) {
                            if(++count>60) throw LxSyncException("旧版离线文件超过安全上限，原资料未改动。")
                            total+=copyKnown(file,output.resolve(file.fileName),1_000_000_000L-total)
                        }
                    }
                }
                Files.move(stage,profile,ATOMIC_MOVE)
            } finally {
                if(Files.exists(stage,NOFOLLOW_LINKS)) {
                    Files.walk(stage).use { stream ->
                        stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                    }
                }
            }
        }

        private fun copyKnown(source:Path,destination:Path,limit:Long):Long {
            if(!Files.isRegularFile(source,NOFOLLOW_LINKS) ||
               source.toRealPath()!=source.parent.toRealPath().resolve(source.fileName))
                throw LxSyncException("旧版资料包含不安全的链接，原资料未改动。")
            val length=Files.size(source)
            if(length>limit) throw LxSyncException("旧版资料超过安全上限，原资料未改动。")
            FileChannel.open(source,READ,NOFOLLOW_LINKS).use { input ->
                FileChannel.open(destination,CREATE_NEW,WRITE,NOFOLLOW_LINKS).use { output ->
                    var count=0L
                    val buffer=ByteBuffer.allocateDirect(64*1024)
                    while(true) {
                        buffer.clear()
                        val n=input.read(buffer)
                        if(n<0) break
                        count+=n
                        if(count>length) throw LxSyncException("旧版资料在复制中变化，原资料未改动。")
                        buffer.flip()
                        while(buffer.hasRemaining()) output.write(buffer)
                    }
                    if(count!=length) throw LxSyncException("旧版资料在复制中变化，原资料未改动。")
                    output.force(true)
                }
            }
            if(Files.mismatch(source,destination)!=-1L)
                throw LxSyncException("复制的本机资料校验未通过，原资料未改动。")
            return length
        }
    }
}
