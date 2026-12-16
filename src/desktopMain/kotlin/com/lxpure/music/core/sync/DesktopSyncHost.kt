package com.lxpure.music.core.sync

import java.nio.file.Path

internal class DesktopSyncHost : AutoCloseable {
    private val profile=DesktopProfileLease.open()
    private val root=profile.root
    val hotkeyFile:Path get()=root.resolve("hotkeys.v1.json")
    val ledger:DesktopLxLedger
    val sync:LxAutoSync
    val downloads by lazy { com.lxpure.desktop.DesktopDownloads(root.resolve("downloads"),scripts={sourceLibrary.active()}) }
    val playbackStore by lazy { com.lxpure.desktop.DesktopPlaybackStore(root.resolve("playback")) }
    val qqCatalogue by lazy { com.lxpure.music.core.catalog.QqPersonalCatalogueSettings(root.resolve("catalogue")) }
    val sourceLibrary by lazy { com.lxpure.music.core.userapi.DesktopSourceLibrary(root.resolve("source-library")) }
    init {
        try {
            ledger=DesktopLxLedger(root.resolve("sync"))
            sync=LxAutoSync(ledger,DesktopSyncDeviceStore(root.resolve("sync")))
        } catch (failure:Exception) {
            profile.close()
            throw failure
        }
    }
    override fun close() {
        try { sync.close() } finally { profile.close() }
    }
}
