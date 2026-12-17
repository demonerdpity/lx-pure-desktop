package com.lxpure.desktop

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.domain.model.Track
import kotlin.test.*
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

class DesktopPlaybackStoreTest {
    @Test fun submittedSearchHistoryIsBoundedDeduplicatedAndEncrypted() {
        val root=Files.createTempDirectory("lx-history-acceptance")
        try {
            val store=DesktopPlaybackStore(root)
            DesktopSession(silent=true,store=store).use { session ->
                runBlocking {
                    repeat(55) { session.rememberSearch("synthetic-phrase-"+it).join() }
                    session.rememberSearch("合成 查询").join()
                    session.rememberSearch("  SYNTHETIC-PHRASE-54  ").join()
                    session.rememberSearch("SYNTHETIC-PHRASE-54").join()
                    session.rememberSearch("有\u0000无").join()
                    // Android Room keys keywords by exact text and retains the last 50.
                    assertEquals(50,session.settings.value.searchHistory.size)
                    assertEquals("SYNTHETIC-PHRASE-54",session.settings.value.searchHistory.first())
                    assertEquals(1,session.settings.value.searchHistory.count {it=="SYNTHETIC-PHRASE-54"})
                    assertEquals(1,session.settings.value.searchHistory.count {it=="synthetic-phrase-54"})
                    assertFalse(session.settings.value.searchHistory.any{it.contains('\u0000')})
                    assertEquals(session.settings.value.searchHistory,store.load().searchHistory)
                    val ciphertext=Files.readAllBytes(root.resolve("playback.v1.protected")).decodeToString()
                    assertFalse(ciphertext.contains("SYNTHETIC-PHRASE-54"))
                    session.clearSearchHistory().join()
                    assertTrue(store.load().searchHistory.isEmpty())
                }
            }
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun clearingRecentDuringRealLocalPlaybackDoesNotAffectMusicOrTheQueue() {
        val root=Files.createTempDirectory("lx-history-local")
        try {
            val store=DesktopPlaybackStore(root)
            DesktopSession(silent=true,store=store).use { session ->
                runBlocking {
                    val audio=Path.of("build/native/24-bit-fixture.flac")
                    require(Files.isRegularFile(audio)) { "Expected the generated FLAC fixture." }
                    session.open(listOf(audio))
                    assertTrue(session.state.value.isPlaying)
                    val row=assertNotNull(session.state.value.currentTrack)
                    session.toggleLocalFavorite(row.id).join()
                    assertTrue(session.settings.value.recent.any { it.id==row.id })
                    session.rememberSearch("独立搜索记录").join()
                    session.clearRecentPlayback().join()
                    assertTrue(session.settings.value.recent.isEmpty())
                    assertTrue(session.state.value.isPlaying)
                    withTimeout(4000) {while(session.progress.value.positionMs<500) delay(40)}
                    val data=store.load()
                    assertTrue(data.recent.isEmpty())
                    assertEquals(listOf("独立搜索记录"),data.searchHistory)
                    assertEquals(listOf(row.id),data.queue.map { it.id })
                    assertTrue(row.id in data.localLoved)
                    assertTrue(Files.isRegularFile(audio))
                }
            }
        } finally {root.toFile().deleteRecursively()}
    }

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
    @Test fun largeQueueKeepsTheExactActiveSongAndUsesAndroidHistoryLimitsAfterRestart() {
        val root=Files.createTempDirectory("lx-phone-queue-window")
        try {
            val queue=List(6_001){i->Track("wy_${1_000_000+i}","合成曲 $i","合成作者",songmid="${1_000_000+i}",durationMs=9_000)}
            val last=5_851
            val old=DesktopPlaybackStore(root)
            old.save(DesktopPlaybackProfile(queue=queue,queueIndex=last,resumeMs=8_400,
                recent=queue.take(280),searchHistory=List(70){"合成搜索 $it"}))
            val restarted=DesktopPlaybackStore(root).load()
            assertEquals(5_000,restarted.queue.size)
            assertEquals(queue[last].id,restarted.queue[restarted.queueIndex].id)
            assertEquals(queue.takeLast(5_000),restarted.queue)
            assertEquals(8_400L,restarted.resumeMs)
            assertEquals(200,restarted.recent.size)
            assertEquals(50,restarted.searchHistory.size)
            DesktopSession(silent=true,store=DesktopPlaybackStore(root)).use{player->
                assertEquals(queue[last].id,player.state.value.currentTrack?.id)
                assertEquals(7_000L,player.progress.value.positionMs) // same near-end rule as Android
                assertFalse(player.state.value.isPlaying)
            }
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun legacyCursorWithoutAMatchingSongSurvivesOrdinaryStartupButCannotAutoPlay() {
        val root=Files.createTempDirectory("lx-legacy-detached-cursor")
        try {
            val store=DesktopPlaybackStore(root)
            store.save(DesktopPlaybackProfile(theme=ThemeMode.LIGHT,resumeMs=1234,noAutoStart=false))
            DesktopSession(silent=true,store=store).use {player->
                assertNull(player.state.value.currentTrack)
                assertNull(player.applyStartupPlayback())
                assertEquals(0L,player.progress.value.positionMs)
            }
            assertEquals(1234L,store.load().resumeMs)
            assertEquals(ThemeMode.LIGHT,store.load().theme)
            DesktopSession(silent=true,store=store).use {player->
                runBlocking {player.clear().join()}
            }
            assertEquals(0L,store.load().resumeMs)
        } finally {root.toFile().deleteRecursively()}
    }

}
