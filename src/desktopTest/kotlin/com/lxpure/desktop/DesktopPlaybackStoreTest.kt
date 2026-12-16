package com.lxpure.desktop

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.domain.model.Track
import kotlin.test.*
import java.nio.file.Files

class DesktopPlaybackStoreTest {
    @Test fun neverReplacesAnExistingUnreadableProfileWithAnEmptyOne() {
        val root=Files.createTempDirectory("lx-profile-guard")
        try {
            val cipher=root.resolve("playback.v1.protected")
            val fingerprint="synthetic unreadable data, do not replace".encodeToByteArray()
            Files.write(cipher,fingerprint)
            DesktopSession(silent=true,store=DesktopPlaybackStore(root)).use { session ->
                assertTrue(session.notice.value.orEmpty().contains("未改动"))
            }
            assertContentEquals(fingerprint,Files.readAllBytes(cipher))
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun restoresTrackOrderArtistPrivacyAndNoAutoplayConfiguration() {
        val root=Files.createTempDirectory("lxp-persist")
        try {
            val file=Track("local-test","合成曲","测试",source=MusicSource.LOCAL,localUri="fixture/only.flac")
            val cloud=Track("wy-test","合成远程","测试",songmid="test")
            val initial=DesktopPlaybackProfile(local=listOf(file,cloud,file),recent=listOf(cloud,file,cloud),
                localLoved=setOf(file.id),queue=listOf(cloud,file),queueIndex=1,resumeMs=4850,
                theme=ThemeMode.LIGHT,quality=AudioQuality.FLAC24,showLyricTranslation=false)
            DesktopPlaybackStore(root).save(initial)
            val reopened=DesktopPlaybackStore(root).load()
            assertEquals(listOf(file),reopened.local)
            assertEquals(listOf(cloud,file),reopened.recent)
            assertEquals(listOf(cloud,file),reopened.queue)
            assertEquals(1,reopened.queueIndex)
            assertEquals(4850L,reopened.resumeMs)
            assertEquals(ThemeMode.LIGHT,reopened.theme)
            assertEquals(AudioQuality.FLAC24,reopened.quality)
            assertFalse(reopened.showLyricTranslation)
            assertFalse(Files.readAllBytes(root.resolve("playback.v1.protected")).decodeToString().contains("fixture/only.flac"))
        } finally {root.toFile().deleteRecursively()}
    }
}
