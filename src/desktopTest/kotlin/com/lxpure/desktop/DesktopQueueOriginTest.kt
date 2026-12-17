package com.lxpure.desktop

import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopQueueOriginTest {
    @Test fun keepsOriginalPhoneSourceAndNavigatesByStableDesktopIdWithoutGuessing() {
        val origin=desktopPlaylistOrigin("sync-random-18","原来歌单")!!
        assertEquals(DesktopQueueOrigin.SyncedList("sync-random-18"),origin.resolveDesktopOrigin(setOf("sync-random-18"),emptySet(),emptySet()))
        assertEquals(DesktopQueueOrigin.LocalList("sync-random-18"),origin.resolveDesktopOrigin(emptySet(),setOf("sync-random-18"),emptySet()))
        assertEquals(DesktopQueueOrigin.NetworkList("sync-random-18"),origin.resolveDesktopOrigin(emptySet(),emptySet(),setOf("sync-random-18")))
        assertNull(origin.resolveDesktopOrigin(setOf("different-18"),emptySet(),emptySet()))
        assertEquals(DesktopQueueOrigin.Collection("离线下载"),collectionOrigin("离线下载")!!.resolveDesktopOrigin(emptySet(),emptySet(),emptySet()))
        assertNull(PlaybackQueueSource(QueueSourceType.SEARCH,"搜索结果").resolveDesktopOrigin(emptySet(),emptySet(),emptySet()))
        val board=LeaderboardItem("fixture-chart","93","合成榜",source=MusicSource.KW)
        val online=OnlinePlaylist("103","合成手机歌单",source=MusicSource.WY)
        assertEquals(DesktopQueueOrigin.Chart(board),PlaybackQueueSource(QueueSourceType.LEADERBOARD,"合成榜",leaderboard=board)
            .resolveDesktopOrigin(emptySet(),emptySet(),emptySet()))
        assertEquals(DesktopQueueOrigin.PublicPlaylist(online),PlaybackQueueSource(QueueSourceType.ONLINE_PLAYLIST,"合成手机歌单",onlinePlaylist=online)
            .resolveDesktopOrigin(emptySet(),emptySet(),emptySet()))
    }
    @Test fun queueOriginIsRestoredAfterRestartAndNotKeptOnEmptyQueue()=runBlocking {
        val folder=Files.createTempDirectory("lx-origin-encrypted")
        try {
            val profile=DesktopPlaybackStore(folder)
            val song=assertNotNull(LocalMusicReader.track(Path.of("build/native/24-bit-fixture.flac")))
            val source=assertNotNull(desktopPlaylistOrigin("safe-synthetic-playlist","原歌单合成标题"))
            DesktopSession(silent=true,store=profile).use {player ->
                player.playRows(listOf(song),0,source).join()
                assertTrue(player.state.value.isPlaying,player.notice.value)
                assertEquals(source,player.state.value.queueSource)
                assertEquals(source,profile.load().queueSource)
            }
            assertFalse(Files.readAllBytes(folder.resolve("playback.v1.protected")).decodeToString().contains("原歌单合成标题"))
            DesktopSession(silent=true,store=profile).use {player ->
                assertEquals(source,player.state.value.queueSource)
                player.clear().join()
                assertNull(profile.load().queueSource)
                assertTrue(profile.load().queue.isEmpty())
            }
        } finally {folder.toFile().deleteRecursively()}
    }
}
