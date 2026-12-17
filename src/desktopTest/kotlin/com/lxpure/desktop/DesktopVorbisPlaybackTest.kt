package com.lxpure.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class DesktopVorbisPlaybackTest {
    @Test fun genuineLocalVorbisIsScannedWithTagsAndPlayedThroughTheActualSession()=runBlocking {
        val encoded=Base64.getMimeDecoder().decode(Files.readString(Path.of("native/tests/synthetic-vorbis-fixture.b64")))
        val room=Files.createTempDirectory("lx-vorbis-playback")
        try {
            assertTrue(DesktopAudioRuntime.supportsVorbis,"Build this verification snapshot with the pinned Xiph decoder.")
            val selected=Files.write(room.resolve("合成 Ogg.ogg"),encoded)
            val wrongContainer=encoded.copyOf().also { bytes->
                val index=27+(bytes[26].toInt() and 255)
                "OpusHead".encodeToByteArray().copyInto(bytes,index)
            }
            val notVorbis=Files.write(room.resolve("不支持的变体.ogg"),wrongContainer)
            assertNull(LocalMusicReader.track(notVorbis))
            DesktopSession(silent=true).use {session->
                assertEquals(1,session.scanLocalFolder(room))
                val track=session.localSongs.value.single()
                assertEquals("合成Ogg标题",track.title)
                assertEquals("合成演示者",track.artist)
                assertEquals("离线合成测试",track.album)
                assertEquals(3200L,track.durationMs)
                session.open(listOf(selected))
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertEquals(track.id,session.state.value.currentTrack?.id)
                withTimeout(3600){while(session.progress.value.positionMs<180)delay(30)}
                session.seek(1700L).join()
                withTimeout(3600){while(session.progress.value.positionMs<1750L)delay(30)}
                session.toggle().join()
                assertFalse(session.state.value.isPlaying)
            }
        } finally{room.toFile().deleteRecursively()}
    }

    @Test fun originalOpusFileReadsDurationTagsAndSupportsRealPlaybackWithoutAdditionalApps()=runBlocking {
        val encoded=Base64.getMimeDecoder().decode(Files.readString(Path.of("native/tests/synthetic-opus-fixture.b64")))
        val room=Files.createTempDirectory("lx-opus-playback")
        try {
            assertTrue(DesktopAudioRuntime.supportsOpus,"Build this snapshot with the pinned file-only Opus decoder.")
            val selected=Files.write(room.resolve("合成 Opus.opus"),encoded)
            assertEquals(LocalMusicDuration.OggCodec.OPUS,LocalMusicDuration.oggCodec(selected))
            assertEquals(3200L,LocalMusicDuration.read(selected,"opus"))
            DesktopSession(silent=true).use {session->
                assertEquals(1,session.scanLocalFolder(room))
                val track=session.localSongs.value.single()
                assertEquals("合成Opus标题",track.title)
                assertEquals("合成Opus歌手",track.artist)
                assertEquals("合成Opus专辑",track.album)
                session.open(listOf(selected))
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertEquals(track.id,session.state.value.currentTrack?.id)
                withTimeout(3800){while(session.progress.value.positionMs<180L)delay(30)}
                session.seek(1700L).join()
                withTimeout(3800){while(session.progress.value.positionMs<1750L)delay(30)}
                session.toggle().join()
                assertFalse(session.state.value.isPlaying)
            }
        } finally{room.toFile().deleteRecursively()}
    }

    @Test fun keepsVerifiedOggFlacDurationEvenWhenNativeStreamInfoOmitsTheLength()=runBlocking {
        val encoded=Base64.getMimeDecoder().decode(Files.readString(Path.of("native/tests/synthetic-ogg-flac-fixture.b64")))
        val room=Files.createTempDirectory("lx-ogg-flac-playback")
        try {
            val selected=Files.write(room.resolve("合成 Ogg 无损.ogg"),encoded)
            assertEquals(LocalMusicDuration.OggCodec.FLAC,LocalMusicDuration.oggCodec(selected))
            assertEquals(3200L,LocalMusicDuration.read(selected,"ogg"))
            DesktopSession(silent=true).use {session->
                assertEquals(1,session.scanLocalFolder(room))
                val track=session.localSongs.value.single()
                assertEquals("合成OggFLAC标题",track.title)
                assertEquals("合成无损作者",track.artist)
                assertEquals("合成无损专辑",track.album)
                session.open(listOf(selected))
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertEquals(3200L,session.progress.value.durationMs)
                session.seek(1500L).join()
                withTimeout(3800){while(session.progress.value.positionMs<1550L)delay(30)}
                assertEquals(track.id,session.state.value.currentTrack?.id)
                session.toggle().join()
                assertFalse(session.state.value.isPlaying)
            }
        } finally{room.toFile().deleteRecursively()}
    }
}
