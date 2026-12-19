package com.lxpure.music.core.karaoke

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class KaraokeLocalAiTest {
    @Test
    fun fft6144RoundTripIsAccurateAndFast() {
        val n = 6144
        val signal = DoubleArray(n) { i ->
            0.4 * sin(2.0 * PI * 440.0 * i / 44100.0) +
                0.25 * sin(2.0 * PI * 3271.0 * i / 44100.0 + 0.7) +
                0.15 * sin(2.0 * PI * 9777.0 * i / 44100.0)
        }
        val re = signal.copyOf()
        val im = DoubleArray(n)
        fft6144(re, im)
        ifft6144(re, im)
        var maxError = 0.0
        for (i in 0 until n) {
            maxError = maxOf(maxError, abs(re[i] - signal[i]), abs(im[i]))
        }
        assertTrue(maxError < 1e-4, "round-trip error too large: $maxError")

        val cosRe = DoubleArray(n) { i -> cos(2.0 * PI * 100.0 * i / n) }
        val cosIm = DoubleArray(n)
        fft6144(cosRe, cosIm)
        var peak = 0
        var peakMag = 0.0
        for (k in 0 until n) {
            val mag = abs(cosRe[k])
            if (mag > peakMag) {
                peakMag = mag
                peak = k
            }
        }
        assertTrue(peak == 100 || peak == n - 100, "unexpected peak bin $peak")
        assertTrue(abs(peakMag - n / 2.0) < 1e-6, "unexpected peak magnitude $peakMag")

        repeat(10) {
            fft6144(re, im)
            ifft6144(re, im)
        }
        val startNanos = System.nanoTime()
        repeat(100) {
            fft6144(re, im)
            ifft6144(re, im)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        println("fft6144 round-trip 100 frames: %.2f ms".format(elapsedMs))
        assertTrue(elapsedMs < 1000.0, "fft6144 too slow: $elapsedMs ms for 100 frames")
    }

    @Test
    fun serverConfigSerializationIsBackwardCompatible() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val legacy = json.decodeFromString<KaraokeServerConfig>(
            """{"serverUrl":"https://karaoke.example.com","apiToken":"secret"}"""
        )
        assertEquals("https://karaoke.example.com", legacy.serverUrl)
        assertEquals("secret", legacy.apiToken)
        assertFalse(legacy.useLocalAiCompute)
        assertFalse(legacy.autoUploadLocalStems)
        assertTrue(legacy.isConfigured)

        val localOnly = KaraokeServerConfig(useLocalAiCompute = true)
        assertFalse(localOnly.isConfigured)

        val updated = KaraokeServerConfig(
            serverUrl = "https://karaoke.example.com",
            apiToken = "secret",
            useLocalAiCompute = true,
            autoUploadLocalStems = true,
        )
        val encoded = json.encodeToString(updated)
        assertTrue(encoded.contains("useLocalAiCompute"))
        assertTrue(encoded.contains("autoUploadLocalStems"))
        assertEquals(updated, json.decodeFromString<KaraokeServerConfig>(encoded))
    }
}
