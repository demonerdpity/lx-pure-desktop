package com.lxpure.music.ui.karaoke

import com.lxpure.music.core.karaoke.KaraokeServerConfig
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MonitorGainTest {
    @Test fun savedLevelsKeepTheirMeaningAcrossSliderRanges() {
        assertEquals(0.75f, Json.decodeFromString<KaraokeServerConfig>("{}").monitorGain)
        var last = -1f
        for (percent in 0..2400) {
            val gain = percent / 100f
            val position = monitorSliderPosition(gain)
            assertTrue(position > last && position in 0f..6f)
            last = position
            assertEquals(gain, monitorSliderGain(position), 0.00001f)
        }
        assertEquals(6f, last)
        for (gain in listOf(0f, 0.75f, 8f, 12f, 24f)) {
            val saved = Json.encodeToString(KaraokeServerConfig.serializer(), KaraokeServerConfig(monitorGain = gain))
            assertEquals(gain, Json.decodeFromString<KaraokeServerConfig>(saved).monitorGain)
        }
    }
}
