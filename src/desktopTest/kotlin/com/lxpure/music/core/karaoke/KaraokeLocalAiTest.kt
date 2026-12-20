package com.lxpure.music.core.karaoke

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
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
    fun rejectsInstrumentLeakButKeepsIndependentQuietNoteAndUnison() {
        fun tone(hz: Int) = FloatArray(16000) { sin(2 * PI * hz * it / 16000).toFloat() }
        val backing = tone(440)
        val other = tone(330)
        val voice = FloatArray(16000) {
            when {
                it < 5000 -> backing[it] * 0.18f
                it < 10000 -> other[it] * 0.18f
                else -> backing[it]
            }
        }
        val notes = mutableListOf<Float?>(69f, 64f, 69f)
        rejectInstrumentBleed(notes, voice, backing, 5000, 2500)
        assertEquals(listOf(null, 64f, 69f), notes)
    }

    @Test
    fun fft5120RoundTripIsAccurateAndFast() {
        val n = 5120
        val signal = DoubleArray(n) { i ->
            0.4 * sin(2.0 * PI * 440.0 * i / 44100.0) +
                0.25 * sin(2.0 * PI * 3271.0 * i / 44100.0 + 0.7) +
                0.15 * sin(2.0 * PI * 9777.0 * i / 44100.0)
        }
        val re = signal.copyOf()
        val im = DoubleArray(n)
        fft5120(re, im)
        ifft5120(re, im)
        var maxError = 0.0
        for (i in 0 until n) {
            maxError = maxOf(maxError, abs(re[i] - signal[i]), abs(im[i]))
        }
        assertTrue(maxError < 1e-4, "round-trip error too large: $maxError")

        val cosRe = DoubleArray(n) { i -> cos(2.0 * PI * 100.0 * i / n) }
        val cosIm = DoubleArray(n)
        fft5120(cosRe, cosIm)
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
            fft5120(re, im)
            ifft5120(re, im)
        }
        val startNanos = System.nanoTime()
        repeat(100) {
            fft5120(re, im)
            ifft5120(re, im)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000.0
        println("fft5120 round-trip 100 frames: %.2f ms".format(elapsedMs))
        assertTrue(elapsedMs < 1000.0, "fft5120 too slow: $elapsedMs ms for 100 frames")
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
        assertTrue(legacy.useLocalAiCompute)
        assertFalse(legacy.cloudAiExplicit)
        assertFalse(legacy.autoUploadLocalStems)
        assertTrue(legacy.isConfigured)

        val localOnly = KaraokeServerConfig()
        assertFalse(localOnly.isConfigured)
        assertTrue(localOnly.useLocalAiCompute)
        assertTrue(localOnly.isKaraokeReady)

        val explicitCloud = KaraokeServerConfig(
            useLocalAiCompute = false,
            cloudAiExplicit = true,
        )
        assertFalse(explicitCloud.useLocalAiCompute)
        assertFalse(explicitCloud.isKaraokeReady)

        val updated = KaraokeServerConfig(
            serverUrl = "https://karaoke.example.com",
            apiToken = "secret",
            useLocalAiCompute = false,
            cloudAiExplicit = true,
            autoUploadLocalStems = true,
        )
        val encoded = json.encodeToString(updated)
        assertTrue(encoded.contains("useLocalAiCompute"))
        assertTrue(encoded.contains("cloudAiExplicit"))
        assertTrue(encoded.contains("autoUploadLocalStems"))
        assertEquals(updated, json.decodeFromString<KaraokeServerConfig>(encoded))
    }

    private class IdentityMdxModel : MdxSpectralModel {
        override fun infer(input: FloatArray, consume: (FloatBuffer) -> Unit) {
            consume(FloatBuffer.wrap(input))
        }
    }

    private fun oracleTotalFrames(totalSamples: Long, nFft: Int, hop: Int): Long {
        if (totalSamples <= 0L) return 0L
        val pad = nFft / 2
        var count = 0L
        var k = 0L
        while (k * hop - pad < totalSamples) {
            if (k * hop + pad > 0L) count++
            k++
        }
        return count
    }

    private fun writeStereoPcm(path: Path, left: FloatArray, right: FloatArray) {
        val bytes = ByteArray(left.size * 8)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in left.indices) {
            buffer.putFloat(left[i])
            buffer.putFloat(right[i])
        }
        Files.write(path, bytes)
    }

    private fun readStereoPcm(path: Path): Pair<FloatArray, FloatArray> {
        val bytes = Files.readAllBytes(path)
        val count = bytes.size / 8
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val left = FloatArray(count)
        val right = FloatArray(count)
        for (i in 0 until count) {
            left[i] = buffer.float
            right[i] = buffer.float
        }
        return left to right
    }

    private fun smoothStep(u: Double): Double = u * u * u * (u * (u * 6.0 - 15.0) + 10.0)

    private fun testTone(totalSamples: Int, nFft: Int, channel: Int): FloatArray {
        val out = FloatArray(totalSamples)
        if (totalSamples <= 0) return out
        val taper = minOf(1024, totalSamples / 4)
        for (i in 0 until totalSamples) {
            val envelope = if (taper >= 2) {
                when {
                    i < taper -> smoothStep(i.toDouble() / taper)
                    i >= totalSamples - taper -> smoothStep((totalSamples - 1 - i).toDouble() / taper)
                    else -> 1.0
                }
            } else {
                0.0
            }
            val value = if (channel == 0) {
                0.30 * cos(2.0 * PI * 30.0 * i / nFft) + 0.20 * sin(2.0 * PI * 100.0 * i / nFft + 0.4)
            } else {
                0.25 * cos(2.0 * PI * 30.0 * i / nFft + 0.5) + 0.15 * sin(2.0 * PI * 100.0 * i / nFft + 1.1)
            }
            out[i] = (value * envelope).toFloat()
        }
        return out
    }

    @Test
    fun mdxTotalFramesMatchesIndependentWindowOracleForBothSpecs() {
        val hop = 1024
        val nFfts = intArrayOf(5120, 4096)
        for (nFft in nFfts) {
            val pad = nFft / 2
            val lengths = mutableSetOf<Long>()
            lengths += listOf(0L, 1L, 2L, 17L, (hop - 1).toLong(), hop.toLong(), (hop + 1).toLong())
            lengths += listOf((pad - 1).toLong(), pad.toLong(), (pad + 1).toLong())
            lengths += listOf((2 * hop - 1).toLong(), (2 * hop).toLong(), (2 * hop + 1).toLong())
            for (k in longArrayOf(4, 5, 33, 256, 257, 448, 449, 480, 481, 482, 673, 674)) {
                for (delta in -1L..1L) {
                    val n = k * hop - pad + delta
                    if (n > 0L) lengths += n
                }
            }
            for (q in 1L..3L) {
                val base = q * 224L * hop
                lengths += listOf(base - 1, base, base + 1)
            }
            for (totalSamples in lengths) {
                val expected = oracleTotalFrames(totalSamples, nFft, hop)
                val actual = mdxTotalFrames(totalSamples, nFft, hop)
                assertEquals(expected, actual, "nFft=$nFft N=$totalSamples")
            }
        }
    }

    @Test
    fun identityPipelineReconstructsWholeBandlimitedSignalIncludingHeadTailAndSeams() {
        val dir = Files.createTempDirectory("mdx-identity-seam")
        val orig = dir.resolve("orig.f32")
        val acc = dir.resolve("acc.f32")
        val voc = dir.resolve("voc.f32")
        val progress = ArrayList<Int>()
        val lengths = listOf(
            1, 2, 1024, 1025, 2047, 2048, 2049, 3071, 4096, 44100, 44101, 44110,
            488449, 489472,
        )
        for (totalSamples in lengths) {
            val left = testTone(totalSamples, 5120, 0)
            val right = testTone(totalSamples, 5120, 1)
            if (totalSamples < 8) {
                for (i in 0 until totalSamples) {
                    left[i] = 0.15f + 0.01f * i
                    right[i] = -0.12f - 0.01f * i
                }
            }
            writeStereoPcm(orig, left, right)
            progress.clear()
            runMdxSeparationPipeline(
                origPcmFile = orig,
                accOutFile = acc,
                vocOutFile = voc,
                totalSamples = totalSamples.toLong(),
                model = IdentityMdxModel(),
                compensate = 1f,
                onProgress = { progress += it },
            )
            val (accL, accR) = readStereoPcm(acc)
            val (vocL, vocR) = readStereoPcm(voc)
            assertEquals(totalSamples, accL.size, "N=$totalSamples acc size")
            assertEquals(totalSamples, vocL.size, "N=$totalSamples voc size")
            var maxAccError = 0f
            var maxVocError = 0f
            for (i in 0 until totalSamples) {
                assertTrue(accL[i].isFinite() && accR[i].isFinite() && vocL[i].isFinite() && vocR[i].isFinite())
                maxAccError = maxOf(maxAccError, abs(accL[i] - left[i]), abs(accR[i] - right[i]))
                maxVocError = maxOf(maxVocError, abs(vocL[i]), abs(vocR[i]))
            }
            // Impulses span the omitted bins above 17.64 kHz. The residual must
            // contain that energy, while both stems still reconstruct the input.
            if (totalSamples < 8) {
                for (i in 0 until totalSamples) {
                    assertEquals(left[i], accL[i] + vocL[i], 1e-6f)
                    assertEquals(right[i], accR[i] + vocR[i], 1e-6f)
                }
                if (totalSamples == 1) assertEquals(left[0] * 4095f / 5120f, accL[0], 1e-6f)
                continue
            }
            val tolerance = 2e-4f
            assertTrue(maxAccError < tolerance, "N=$totalSamples acc error=$maxAccError")
            assertTrue(maxVocError < tolerance, "N=$totalSamples voc error=$maxVocError")
            assertEquals(90, progress.lastOrNull() ?: -1, "N=$totalSamples progress")
        }
        // 零长度输入不崩溃，写出空输出
        Files.write(orig, ByteArray(0))
        runMdxSeparationPipeline(
            origPcmFile = orig,
            accOutFile = acc,
            vocOutFile = voc,
            totalSamples = 0L,
            model = IdentityMdxModel(),
            compensate = 1f,
            onProgress = { },
        )
        assertEquals(0L, Files.size(acc))
        assertEquals(0L, Files.size(voc))
    }

    @Test
    fun realModelClipWhenProvided() {
        val dir = System.getenv("LX_MDX_SMOKE")?.let { Path.of(it) } ?: return
        val acc = dir.resolve("desktop-acc.f32")
        val voc = dir.resolve("desktop-voc.f32")
        runLocalMdxSeparation(dir.resolve("clip.f32"), acc, voc, dir.resolve("Inst_Main.onnx"), 3) {}
        val track = extractCrepePitchTrack(voc, dir.resolve("crepe_small.onnx"), accPcmPath = acc)
        assertTrue(track.bars.isNotEmpty())
        assertEquals(5, track.version)
    }

    @Test
    fun crepeSmallTracksWeakFundamentalVocalsWithoutOctaveError() {
        val model = Path.of("src", "desktopMain", "resources", "models", "crepe_small.onnx")
        assertTrue(Files.isRegularFile(model), "missing bundled CREPE model: ${model.toAbsolutePath()}")
        val dir = Files.createTempDirectory("crepe-pitch-test")
        try {
            val cases = listOf(110.0 to 45f, 196.0 to 55f)
            for ((frequency, expectedMidi) in cases) {
                val samples = FloatArray(44100 * 3 / 2) { i ->
                    val phase = 2.0 * PI * frequency * i / 44100.0
                    (0.2 * (
                        0.15 * sin(phase) + sin(2.0 * phase) +
                            0.6 * sin(3.0 * phase) + 0.3 * sin(4.0 * phase)
                        )).toFloat()
                }
                val pcm = dir.resolve("vocal-$frequency.f32")
                writeStereoPcm(pcm, samples, samples)
                val track = extractCrepePitchTrack(pcm, model)
                assertEquals(5, track.version)
                assertTrue(track.bars.isNotEmpty(), "expected pitch bars for $frequency Hz")
                val bar = track.bars.maxBy { it.endMs - it.startMs }
                assertEquals(
                    expectedMidi,
                    bar.midi,
                    0.5f,
                    "frequency=$frequency Hz bars=${track.bars}",
                )
            }
            val silence = FloatArray(44100 * 3 / 2)
            val silentPcm = dir.resolve("silence.f32")
            writeStereoPcm(silentPcm, silence, silence)
            val silentTrack = extractCrepePitchTrack(silentPcm, model)
            assertEquals(5, silentTrack.version)
            assertTrue(silentTrack.bars.isEmpty(), "silence should yield no bars: ${silentTrack.bars}")
        } finally {
            runCatching {
                Files.walk(dir).use { stream ->
                    stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                }
            }
        }
    }

}
