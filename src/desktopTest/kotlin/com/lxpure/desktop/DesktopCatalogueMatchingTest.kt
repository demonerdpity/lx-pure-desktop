package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.LxTrackMatch
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.MusicSource
import kotlin.test.*

class DesktopCatalogueMatchingTest {
    @Test fun preservesMobileMatchingOfKnownTracksWithoutUsingLiveRemixes() {
        val original=Track("wy_test","印月","轻雪乐团",source=MusicSource.WY,durationMs=220_000)
        val permitted=original.copy(id="tx_test",title="印月·",source=MusicSource.TX,durationMs=223_800)
        assertTrue(LxTrackMatch.isTrackMatch(original,permitted))
        assertFalse(LxTrackMatch.isTrackMatch(original,permitted.copy(title="印月 (Live)")))
        assertFalse(LxTrackMatch.isTrackMatch(original,permitted.copy(artist="其他歌手")))
        assertFalse(LxTrackMatch.isTrackMatch(original,permitted.copy(durationMs=233_000)))
        assertEquals(listOf(MusicSource.TX,MusicSource.KG),listOf(MusicSource.KG,MusicSource.TX).sortedByDescending(LxTrackMatch::platformPriority))
    }
}
