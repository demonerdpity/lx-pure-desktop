package com.lxpure.music.core.sync

import com.lxpure.desktop.DesktopPlaybackProfile
import com.lxpure.desktop.DesktopPlaybackStore
import com.lxpure.music.domain.model.ThemeMode
import com.sun.jna.Platform
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopProfileLeaseTest {
    private fun fixture(action:(Path)->Unit) {
        val base=Files.createTempDirectory("lx-profile-migration")
        try { action(base) } finally {base.toFile().deleteRecursively()}
    }
    @Test fun firstStartupCopiesKnownDataOnceAndSurvivesRemovalOfTheOldProgram()=fixture { base ->
        val legacy=privateRoot(base.resolve(DesktopProfileLease.LEGACY_WINDOWS_PROFILE))
        val oldLedger=DesktopLxLedger(legacy.resolve("sync"))
        val id=runBlocking { oldLedger.create("合成资料保留") }
        Files.writeString(legacy.resolve("hotkeys.v1.json"),"""{"toggle":"Ctrl+Alt+Shift+F6"}""")
        val audio=privateRoot(legacy.resolve("downloads").resolve("audio"))
        val file="b".repeat(40)+".audio"
        Files.write(audio.resolve(file),byteArrayOf(1,3,4,7,8,10))
        val executable=legacy.resolve("LXPureDeskCompose.exe")
        Files.writeString(executable,"not a program; synthetic installer-owned file")
        if(Platform.isWindows()) {
            DesktopPlaybackStore(legacy.resolve("playback")).save(DesktopPlaybackProfile(theme=ThemeMode.LIGHT,resumeMs=1234))
        }

        val target=DesktopProfileLease.openWindows(base).use { storage ->
            assertTrue(storage.root.startsWith(base.toRealPath().resolve("LXPureDeskData")))
            assertFalse(storage.root.startsWith(legacy))
            assertFalse(Files.exists(storage.root.resolve(executable.fileName)))
            assertEquals(-1L,Files.mismatch(legacy.resolve("hotkeys.v1.json"),storage.root.resolve("hotkeys.v1.json")))
            assertEquals(-1L,Files.mismatch(audio.resolve(file),storage.root.resolve("downloads").resolve("audio").resolve(file)))
            assertTrue(Files.exists(legacy.resolve("sync").resolve("playlists.v1.json")))
            assertTrue(DesktopLxLedger(storage.root.resolve("sync")).view.value.lists.any { it.id==id })
            if(Platform.isWindows()) {
                val protected=DesktopPlaybackStore(storage.root.resolve("playback")).load()
                assertEquals(ThemeMode.LIGHT,protected.theme)
                assertEquals(1234L,protected.resumeMs)
            }
            assertFailsWith<LxSyncException> { DesktopProfileLease.openWindows(base) }
            storage.root
        }
        legacy.toFile().deleteRecursively()
        DesktopProfileLease.openWindows(base).use { reopened ->
            assertEquals(target,reopened.root)
            assertTrue(DesktopLxLedger(reopened.root.resolve("sync")).view.value.lists.any { it.id==id })
            assertTrue(Files.exists(reopened.root.resolve("downloads").resolve("audio").resolve(file)))
        }
    }

    @Test fun busyLegacyAndIncompleteCopiesNeverReplaceEitherLibrary()=fixture { base ->
        val legacy=privateRoot(base.resolve(DesktopProfileLease.LEGACY_WINDOWS_PROFILE))
        val oldLock=legacy.resolve("profile.lock")
        FileChannel.open(oldLock,CREATE,WRITE).use { held ->
            held.lock().use {
                assertFailsWith<LxSyncException> { DesktopProfileLease.openWindows(base) }
            }
        }
        val newData=base.resolve(DesktopProfileLease.WINDOWS_DATA_DIRECTORY)
        assertFalse(Files.exists(newData.resolve("compose-v1")))
        val marker=legacy.resolve("hotkeys.v1.json")
        val large=ByteArray(4097) {7}
        Files.write(marker,large)
        assertFailsWith<LxSyncException> { DesktopProfileLease.openWindows(base) }
        assertContentEquals(large,Files.readAllBytes(marker))
        assertFalse(Files.exists(newData.resolve("compose-v1")))
        assertFalse(Files.list(newData).use { entries -> entries.anyMatch { it.fileName.toString().startsWith(".profile-migration-") } })
        Files.writeString(marker,"{}")
        DesktopProfileLease.openWindows(base).use { opened ->
            assertEquals("{}",Files.readString(opened.root.resolve("hotkeys.v1.json")))
        }
        Files.writeString(marker,"leave old copy alone")
        DesktopProfileLease.openWindows(base).use { opened ->
            assertEquals("{}",Files.readString(opened.root.resolve("hotkeys.v1.json")))
        }
    }
}
