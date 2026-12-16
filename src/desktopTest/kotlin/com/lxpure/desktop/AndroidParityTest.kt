package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.LrcParser
import com.lxpure.music.core.player.QueueNavigationOutcome
import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.RepeatMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AndroidParityTest {
    @Test fun retainsArtistLyricsAndChineseTranslation() {
        val lyrics = LrcParser.parse("[00:12.0]海边 &amp; 灯塔\n[00:17.20]第二句",
            "[00:12.05]Seaside and lighthouse")
        assertEquals("海边 & 灯塔",lyrics.lines[0].text)
        assertEquals("Seaside and lighthouse",lyrics.lines[0].translation)
        assertEquals(1,lyrics.activeIndexAt(17800))
    }
    @Test fun androidInfiniteAndSequentialQueues() {
        val queue = QueueNavigator()
        assertEquals(QueueNavigationOutcome.SwitchTo(0),queue.navigateNext(3,2,RepeatMode.LIST_LOOP,true))
        assertTrue(queue.navigateNext(3,2,RepeatMode.SEQUENTIAL,true) is QueueNavigationOutcome.StopAtEnd)
    }
    @Test fun androidHiResFallbackOrder() {
        assertEquals(listOf(AudioQuality.FLAC24,AudioQuality.FLAC,AudioQuality.Q320K,AudioQuality.Q128K),
            AudioQuality.fallbackChain(AudioQuality.FLAC24))
    }
}
