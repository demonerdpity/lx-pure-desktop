package com.lxpure.music.core.sync

import com.sun.jna.Platform
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

internal class DesktopSyncHost : AutoCloseable {
    private val root = privateRoot(
        if (Platform.isWindows()) Path.of(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"),"LXPureDeskCompose")
        else Path.of(System.getenv("XDG_DATA_HOME") ?: Path.of(System.getProperty("user.home"),".local","share").toString(),"lx-pure-desk-compose")
    )
    private val guard=FileChannel.open(root.resolve("profile.lock"),CREATE,WRITE,NOFOLLOW_LINKS)
    private val lease:FileLock
    val hotkeyFile:Path get()=root.resolve("hotkeys.v1.json")
    val ledger:DesktopLxLedger
    val sync:LxAutoSync
    val downloads by lazy { com.lxpure.desktop.DesktopDownloads(root.resolve("downloads"),scripts={sourceLibrary.active()}) }
    val playbackStore by lazy { com.lxpure.desktop.DesktopPlaybackStore(root.resolve("playback")) }
    val sourceLibrary by lazy { com.lxpure.music.core.userapi.DesktopSourceLibrary(root.resolve("source-library")) }
    init {
        try {
            lease=guard.tryLock() ?: throw LxSyncException("轻雪桌面已经打开。")
            ledger=DesktopLxLedger(root.resolve("sync"))
            sync=LxAutoSync(ledger,DesktopSyncDeviceStore(root.resolve("sync")))
        } catch (failure:Exception) {
            guard.close()
            throw failure
        }
    }
    override fun close() {
        sync.close()
        lease.release()
        guard.close()
    }
}
