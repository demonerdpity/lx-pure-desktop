package com.lxpure.desktop

import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import com.sun.jna.Platform
import java.time.LocalDate
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopLocalCatalogueTest {
    @Test fun orderedLocalPlaylistIsEncryptedPlayableAndNeverSyncable() {
        val sandbox=Files.createTempDirectory("lx-local-discovery")
        try {
            val root=Files.createDirectory(sandbox.resolve("library"))
            val sub=Files.createDirectory(root.resolve("子目录"))
            val fixture=Path.of("build/native/24-bit-fixture.flac")
            val first=Files.copy(fixture,root.resolve("海岸.flac"))
            val second=Files.copy(fixture,sub.resolve("夜色.flac"))
            val list=Files.writeString(root.resolve("合成歌单.m3u8"),
                "\uFEFF#EXTM3U\r\n#EXTINF:15,合成音频\r\n子目录\\夜色.flac\r\n海岸.flac\r\n海岸.flac\r\n")
            val save=DesktopPlaybackStore(sandbox.resolve("private"))
            val proposal=readLocalPlaylist(list)
            assertEquals(1,proposal.skipped)
            assertEquals(listOf(second,first).map {it.toRealPath().toString()},proposal.songs.map(Track::localUri))
            assertEquals(proposal.songs.map(Track::id),proposal.playlist.trackIds)
            assertTrue(proposal.songs.all {toLxTrack(it)==null})
            DesktopSession(silent=true,store=save).use { session ->
                runBlocking {
                    assertTrue(session.saveLocalPlaylist(proposal))
                    assertFalse(session.saveLocalPlaylist(proposal))
                    assertFalse(session.state.value.isPlaying)
                }
            }
            DesktopSession(silent=true,store=save).use { restored ->
                runBlocking {
                    assertEquals(listOf(proposal.playlist),restored.settings.value.localPlaylists)
                    val byId=restored.localSongs.value.associateBy(Track::id)
                    val ordered=proposal.playlist.trackIds.map(byId::getValue)
                    restored.playRows(ordered,0).join()
                    assertEquals(second.toRealPath().toString(),restored.state.value.currentTrack?.localUri)
                    assertTrue(restored.state.value.isPlaying)
                    withTimeout(4_000){while(restored.progress.value.positionMs<500)delay(25)}
                    assertTrue(restored.removeLocalPlaylist(proposal.playlist.id))
                    assertTrue(restored.state.value.isPlaying)
                    assertTrue(save.load().localPlaylists.isEmpty())
                    assertEquals(2,save.load().local.size)
                    assertTrue(listOf(list,first,second).all(Files::isRegularFile))
                }
            }
            assertFalse(Files.readAllBytes(sandbox.resolve("private/playback.v1.protected")).decodeToString().contains("合成歌单"))
        } finally {sandbox.toFile().deleteRecursively()}
    }

    @Test fun traversalNetworkAlternatesAndUnboundedFilesNeverEnterTheLibrary() {
        val temp=Files.createTempDirectory("lx-m3u-unsafe")
        try {
            val dir=Files.createDirectory(temp.resolve("catalogue"))
            Files.write(temp.resolve("outside.wav"),byteArrayOf(1))
            val okay=Files.write(dir.resolve("within.wav"),byteArrayOf(1))
            val m3u=dir.resolve("unsafe.m3u")
            Files.writeString(m3u, listOf("../outside.wav","..\\outside.wav","https://localhost/stream.wav",
                "file:///data/track.wav","\\\\private-server\\share\\track.wav","C:\\demo.wav",
                "within.wav:alternate.wav","CON.wav","no-file.flac","within.wav").joinToString("\n"))
            val result=readLocalPlaylist(m3u)
            assertEquals(9,result.skipped)
            assertEquals(listOf(okay.toRealPath().toString()),result.songs.map(Track::localUri))
            Files.writeString(m3u,"#EXTM3U\n${"x".repeat(200_000)}")
            assertFails {readLocalPlaylist(m3u)}
            Files.write(m3u,byteArrayOf(0xC0.toByte(),0xA9.toByte()))
            assertFails {readLocalPlaylist(m3u)}
        } finally {temp.toFile().deleteRecursively()}
    }

    @Test fun aDirectoryLinkNeverImportsAudioOutsideTheSelectedRoot() {
        val scratch=Files.createTempDirectory("lx-catalog-link")
        val outside=Files.createDirectory(scratch.resolve("outside"))
        val catalogue=Files.createDirectory(scratch.resolve("catalogue"))
        val alias=catalogue.resolve("link")
        try {
            Files.write(outside.resolve("secret-synthetic.wav"),byteArrayOf(42))
            val safe=Files.write(catalogue.resolve("okay.wav"),byteArrayOf(42))
            if(Platform.isWindows()) {
                val result=ProcessBuilder("cmd.exe","/d","/c","mklink","/J",alias.toString(),outside.toString())
                    .redirectErrorStream(true).start()
                val output=result.inputStream.bufferedReader().use {it.readText()}
                assertEquals(0,result.waitFor(),output)
            } else Files.createSymbolicLink(alias,outside)
            val selected=Files.writeString(catalogue.resolve("local.m3u8"),
                "#EXTM3U\nlink/secret-synthetic.wav\nokay.wav\n")
            val result=readLocalPlaylist(selected)
            assertEquals(1,result.skipped)
            assertEquals(listOf(safe.toRealPath().toString()),result.songs.map(Track::localUri))
            assertFails {directLocalAudioPath(alias.resolve("secret-synthetic.wav"))}
        } finally {
            Files.deleteIfExists(alias)
            scratch.toFile().deleteRecursively()
        }
    }

    @Test fun discoveryIsDeterministicAndDoesNotMixPersonalPathsIntoTheCloudSection() {
        val local=Track("local-test","本地曲目","合成",source=MusicSource.LOCAL,localUri="/only/local.flac")
        val bySync=Track("wy-test","已同步歌曲","合成",source=MusicSource.WY,songmid="777")
        val date=LocalDate.parse("2026-12-16")
        val sections=desktopLocalDiscovery(listOf(local),listOf(bySync,bySync),listOf(local),listOf(bySync,local),date)
        assertEquals(listOf("今日混音","最近听过","我的收藏","来自同步歌单"),sections.map {it.label})
        assertEquals(setOf(local.id,bySync.id),sections[0].tracks.map(Track::id).toSet())
        assertEquals(listOf(bySync),sections.last().tracks)
        assertEquals(sections[0],desktopLocalDiscovery(listOf(local),emptyList(),emptyList(),listOf(bySync),date).first())
        assertTrue(desktopLocalDiscovery(emptyList(),emptyList(),emptyList(),emptyList(),date).isEmpty())
    }
}
