package com.lxpure.desktop

import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class DesktopGaplessPlaybackTest {
    @Test fun originalThresholdAndBoundaryDoNotAdvanceShuffleCursor() {
        val rows=(1..3).map{Track("local_$it","track $it","",source=MusicSource.LOCAL)}
        val queue=QueueNavigator()
        queue.onQueueReplaced(3,0,RepeatMode.SHUFFLE)
        val state=PlayerState(queue=rows,currentIndex=0,isPlaying=true,repeatMode=RepeatMode.SHUFFLE)
        assertNull(DesktopGaplessPlan.plan(state,PlaybackProgress(8_000,30_000),queue))
        assertNull(DesktopGaplessPlan.plan(state,PlaybackProgress(29_001,30_000),queue))
        assertNull(DesktopGaplessPlan.plan(state,PlaybackProgress(10_000,24_999),queue))
        assertNull(DesktopGaplessPlan.plan(state.copy(repeatMode=RepeatMode.SINGLE_LOOP),PlaybackProgress(10_000,30_000),queue))
        assertNull(DesktopGaplessPlan.plan(state.copy(isPlaying=false),PlaybackProgress(10_000,30_000),queue))
        val which=queue.peekNextIndexForAutoAdvance(3,0,RepeatMode.SHUFFLE)
        val plan=assertNotNull(DesktopGaplessPlan.plan(state,PlaybackProgress(10_000,30_000),queue))
        assertEquals(which,plan.nextIndex)
        assertTrue(plan.stillNext(state,queue))
        assertEquals(which,queue.peekNextIndexForAutoAdvance(3,0,RepeatMode.SHUFFLE))
    }

    @Test fun regularPlayerHandoffStagesOnlyNextAndKeepsNativePlaybackInQueue()=fixture {
        val first=assertNotNull(LocalMusicReader.track(wav("北.wav",30,1300)))
        val next=assertNotNull(LocalMusicReader.track(wav("南.wav",30,-2300)))
        runBlocking {
            DesktopSession(silent=true,store=DesktopPlaybackStore(resolve("private"))).use {session->
                session.playRows(listOf(first,next),0).join()
                assertTrue(session.state.value.isPlaying)
                session.seek(27000).join()
                withTimeout(8000) {while(session.queuedGaplessTrack()!=next.id)delay(50)}
                assertEquals(first.id,session.state.value.currentTrack?.id)
                withTimeout(8000) {
                    while(session.state.value.currentTrack?.id!=next.id || session.progress.value.positionMs<160)delay(40)
                }
                assertTrue(session.state.value.isPlaying)
                assertTrue(session.progress.value.positionMs<1800)
                assertEquals(listOf(first.id,next.id),session.state.value.queue.map{it.id})
                session.setPlayingFromSystem(false).join()
                session.setPlayingFromSystem(false).join()
                assertFalse(session.state.value.isPlaying)
                session.setPlayingFromSystem(true).join()
                session.setPlayingFromSystem(true).join()
                assertTrue(session.state.value.isPlaying)
            }
        }
    }

    @Test fun removingAnArmedSongPreventsStaleNextPlayback()=fixture {
        val first=assertNotNull(LocalMusicReader.track(wav("首.wav",30,1300)))
        val cancelled=assertNotNull(LocalMusicReader.track(wav("删.wav",30,-2300)))
        val remaining=assertNotNull(LocalMusicReader.track(wav("余.wav",30,1000)))
        runBlocking {
            DesktopSession(silent=true).use {session->
                session.playRows(listOf(first,cancelled,remaining),0).join()
                session.seek(23000).join()
                withTimeout(8000) {while(session.queuedGaplessTrack()!=cancelled.id)delay(50)}
                session.remove(1).join()
                assertEquals(listOf(first.id,remaining.id),session.state.value.queue.map{it.id})
                withTimeout(8000) {while(session.queuedGaplessTrack()!=remaining.id)delay(50)}
                session.seek(27900).join()
                withTimeout(8000) {while(session.state.value.currentTrack?.id!=remaining.id)delay(50)}
                assertTrue(session.state.value.isPlaying)
            }
        }
    }

    private class Fixture(val dir:Path) {
        fun resolve(file:String):Path=dir.resolve(file)
        fun wav(name:String,seconds:Int,value:Int):Path {
            val samples=seconds*16_000
            val buffer=ByteBuffer.allocate(44+samples*2).order(LITTLE_ENDIAN)
            buffer.put("RIFF".encodeToByteArray()).putInt(buffer.capacity()-8)
                .put("WAVEfmt ".encodeToByteArray()).putInt(16)
                .putShort(1).putShort(1).putInt(16_000).putInt(32_000).putShort(2).putShort(16)
                .put("data".encodeToByteArray()).putInt(samples*2)
            repeat(samples){buffer.putShort(value.toShort())}
            return Files.write(resolve(name),buffer.array())
        }
    }
    private fun fixture(run:Fixture.()->Unit) {
        val dir=Files.createTempDirectory("lx-gapless-local-fixture")
        try {Fixture(dir).run()} finally {dir.toFile().deleteRecursively()}
    }
}
