package com.lxpure.desktop

import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlin.test.*

class DesktopSystemMediaStateTest {
    @Test fun nativeProtocolPublishesOnlyDisplayFieldsAndBoundedTimeline() {
        val audio=Track("private-track","安静\u0000曲","合成歌手",source=MusicSource.LOCAL,
            localUri="C:/fixture/private-area/never-expose.flac",coverUrl="https://fixture.example/private?token=test")
        val state=PlayerState(queue=listOf(audio),currentIndex=0,isPlaying=true,canSkipNext=true)
        val frame=desktopMediaSnapshot(state,PlaybackProgress(69_000,60_000))
        assertEquals("安静曲",frame.title)
        assertEquals("合成歌手",frame.artist)
        assertEquals(2,frame.status)
        assertEquals(60_000,frame.position)
        assertTrue(frame.next);assertFalse(frame.previous)
        assertFalse("private-area" in frame.toString())
        assertFalse("token=" in frame.toString())
        assertEquals(3,desktopMediaSnapshot(state.copy(isBuffering=true),PlaybackProgress(1,500)).status)
        assertEquals(1,desktopMediaSnapshot(state.copy(isPlaying=false),PlaybackProgress()).status)
        assertEquals(0,desktopMediaSnapshot(PlayerState(),PlaybackProgress()).status)
        assertEquals(frame.updateKey(),frame.copy(position=61_000).updateKey())
    }

    @Test fun mediaActionsDistinguishPlayFromPauseAndRejectUnknownOrOutOfRangePositions() {
        assertEquals(DesktopMediaAction.PLAY to 0L,desktopMediaAction(1,9300))
        assertEquals(DesktopMediaAction.PAUSE to 0L,desktopMediaAction(2,0))
        assertEquals(DesktopMediaAction.PREVIOUS to 0L,desktopMediaAction(3,0))
        assertEquals(DesktopMediaAction.NEXT to 0L,desktopMediaAction(4,0))
        assertEquals(DesktopMediaAction.SEEK to 3200L,desktopMediaAction(5,3200))
        assertNull(desktopMediaAction(26,0))
        assertNull(desktopMediaAction(5,-1))
        assertNull(desktopMediaAction(5,86_400_001))
    }
}
