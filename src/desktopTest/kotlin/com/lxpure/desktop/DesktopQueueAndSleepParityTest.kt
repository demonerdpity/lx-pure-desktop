package com.lxpure.desktop

import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import java.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class DesktopQueueAndSleepParityTest {
    private fun local(index:Int):Track=assertNotNull(
        LocalMusicReader.track(Path.of("build/native/24-bit-fixture.flac"))
    ).copy(id="synthetic-queue-$index",title="合成音频 $index")

    @Test fun playNextMovesTheExistingRowAndDoesNotReplayTheCurrentSong()=runBlocking {
        val a=local(1);val now=local(2);val c=local(3);val d=local(4)
        DesktopSession(silent=true).use { player ->
            val origin=desktopPlaylistOrigin("fixture-queue","合成列表")
            player.playRows(listOf(a,now,c,d),1,origin).join()
            assertTrue(player.state.value.isPlaying,player.notice.value)
            while(player.state.value.repeatMode!=RepeatMode.SHUFFLE)player.repeat().join()
            player.enqueue(d,next=false).join()
            assertEquals(listOf(a.id,now.id,c.id,d.id),player.state.value.queue.map{it.id})
            assertTrue(player.notice.value.orEmpty().contains("已在播放队列中"))
            player.enqueue(now,next=true).join()
            assertEquals(1,player.state.value.currentIndex)
            assertTrue(player.notice.value.orEmpty().contains("正在播放"))
            player.enqueue(a,next=true).join()
            assertEquals(listOf(now.id,a.id,c.id,d.id),player.state.value.queue.map{it.id})
            assertEquals(0,player.state.value.currentIndex)
            assertEquals(origin,player.state.value.queueSource)
            // Both the displayed order and Android's shuffle timeline honor Play Next.
            player.move(next=true).join()
            assertEquals(a.id,player.state.value.currentTrack?.id)
            player.remove(3).join()
            player.move(next=false).join()
            assertEquals(now.id,player.state.value.currentTrack?.id)
        }
    }

    @Test fun countdownContinuesWhilePausedAndWhenTheQueueIsCleared()=runBlocking {
        DesktopSession(silent=true,sleepMinuteMs=1_500L).use { player ->
            player.open(listOf(Path.of("build/native/24-bit-fixture.flac")),play=false)
            assertFalse(player.state.value.isPlaying)
            player.sleep(1).join()
            assertEquals(1_500L,player.state.value.sleepTimerRemainingMs)
            withTimeout(4_500L) {
                player.progress.first {it.sleepTimerRemainingMs?.let { value -> value in 1L..1_499L }==true}
            }
            player.clear().join()
            assertNotNull(player.progress.value.sleepTimerRemainingMs)
            assertTrue(player.state.value.queue.isEmpty())
            withTimeout(4_500L) {player.notice.first{it=="睡眠定时已到，已暂停播放"}}
            assertFalse(player.state.value.isPlaying)
            assertNull(player.progress.value.sleepTimerRemainingMs)
        }
    }

    @Test fun expiryPausesActualPlaybackAndExplicitCancelRemovesTheOldDeadline()=runBlocking {
        DesktopSession(silent=true,sleepMinuteMs=550L).use { player ->
            player.playRows(listOf(local(1),local(2)),0).join()
            assertTrue(player.state.value.isPlaying)
            player.sleep(1).join()
            withTimeout(5_000L) { player.notice.first {it=="睡眠定时已到，已暂停播放"} }
            assertFalse(player.state.value.isPlaying)
            assertNull(player.state.value.sleepTimerRemainingMs)
            val before=player.progress.value.positionMs
            delay(300L)
            assertEquals(before,player.progress.value.positionMs)
            player.toggle().join()
            assertTrue(player.state.value.isPlaying)
            player.sleep(1).join()
            player.sleep(0).join()
            assertEquals("已关闭睡眠定时",player.notice.value)
            assertNull(player.progress.value.sleepTimerRemainingMs)
            delay(700L)
            assertTrue(player.state.value.isPlaying)
        }
    }
}
