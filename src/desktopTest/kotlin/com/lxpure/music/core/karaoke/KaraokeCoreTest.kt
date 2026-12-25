package com.lxpure.music.core.karaoke

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KaraokeCoreTest {
    @Test
    fun songKeyNormalizesAcrossPlatformsAndStemKeyBucketsDuration() {
        val key = karaokeSongKey("晴天", "周杰伦 / 方文山")
        assertEquals(key, karaokeSongKey(" 晴 天 ", "周杰伦"))
        assertTrue(key.matches(Regex("[0-9a-f]{16}")), "key=$key")
        assertEquals(karaokeSongKey("Hello World", "Artist"), karaokeSongKey("hello world", "ARTIST"))
        assertNotEquals(karaokeSongKey("晴天", "周杰伦"), karaokeSongKey("七里香", "周杰伦"))

        assertEquals("${key}_268", karaokeStemKey(key, 267_000))
        assertEquals("${key}_268", karaokeStemKey(key, 268_000))
        assertEquals("${key}_270", karaokeStemKey(key, 269_000))
        assertEquals("${key}_270", karaokeStemKey(key, 270_000))
        assertNotEquals(karaokeStemKey(key, 268_000), karaokeStemKey(key, 269_000))
    }

    @Test
    fun yinDetectorTracksStandardPitches() {
        val detector = YinPitchDetector(44100, 2048)
        val a4 = detector.detectMidi(sine(440.0))
        assertNotNull(a4)
        assertEquals(69f, a4, 0.3f)
        val c4 = detector.detectMidi(sine(261.63))
        assertNotNull(c4)
        assertEquals(60f, c4, 0.3f)
        assertNull(detector.detectMidi(FloatArray(2048)))
    }

    @Test
    fun scorerFoldsOctavesAndAccumulatesScores() {
        val scorer = KaraokeScorer(PitchTrack(bars = listOf(PitchBar(0L, 2000L, 69f))))
        var result: PitchHitResult? = null
        for (i in 0 until 20) {
            result = scorer.evaluateFrame(i * 100L, 57f) // A3 sung against an A4 reference
            assertEquals(PitchVerdict.PERFECT, result.verdict)
        }
        val last = assertNotNull(result)
        assertEquals(0f, assertNotNull(last.semitonesOff), 0.001f)
        assertEquals(20, last.combo)
        val summary = scorer.summary()
        assertEquals(100f, summary.pitchScore, 0.001f)
        assertEquals(100f, summary.rhythmScore, 0.001f)
        assertTrue(summary.totalScore >= 92f)
        assertEquals("SSS", summary.grade)
        assertEquals("SSS", scorer.finishLine(0L, 2000L))

        val octaveUp = KaraokeScorer(PitchTrack(bars = listOf(PitchBar(0L, 1000L, 60f))))
        assertEquals(PitchVerdict.PERFECT, octaveUp.evaluateFrame(0L, 72f).verdict)

        val mixed = KaraokeScorer(PitchTrack(bars = listOf(PitchBar(0L, 1000L, 60f))))
        assertEquals(PitchVerdict.PERFECT, mixed.evaluateFrame(0L, 60f).verdict)
        assertEquals(PitchVerdict.GOOD, mixed.evaluateFrame(100L, 61.2f).verdict)
        assertEquals(PitchVerdict.MISS, mixed.evaluateFrame(200L, 63f).verdict)
        val silence = mixed.evaluateFrame(300L, null)
        assertEquals(PitchVerdict.MISS, silence.verdict)
        assertEquals(0, silence.combo)
        assertNull(mixed.finishLine(5000L, 6000L))
        assertTrue(mixed.summary().totalScore < 100f)
    }

    @Test
    fun pitchV2SegmenterAbsorbsVibratoDropsSpikesBridgesGapsAndGatesBleed() {
        // Vibrato around 60 with amplitude 0.3 must stay in one integer-MIDI bar.
        val vibratoMidi = List(20) { i -> 60f + 0.3f * sin(i * 0.9).toFloat() }
        val vibratoBars = segmentPitchFramesToBars(vibratoMidi, List(20) { 0.1f })
        assertEquals(1, vibratoBars.size)
        assertEquals(60f, vibratoBars.single().midi)
        assertEquals(0L, vibratoBars.single().startMs)
        assertEquals(400L, vibratoBars.single().endMs)

        // A 4-frame (80 ms) excursion to 67 is shorter than 140 ms and must be dropped.
        val spikeMidi = MutableList<Float?>(40) { 60f }
        for (i in 8..11) spikeMidi[i] = 67f
        val spikeBars = segmentPitchFramesToBars(spikeMidi, List(40) { 0.1f })
        assertTrue(spikeBars.all { it.midi == 60f }, "bars=$spikeBars")
        assertTrue(spikeBars.none { it.midi == 67f }, "bars=$spikeBars")

        // Two same-note runs separated by an 80 ms (<=100 ms) unvoiced gap merge.
        val gapMidi = MutableList<Float?>(34) { i -> if (i in 15..18) null else 60f }
        val gapBars = segmentPitchFramesToBars(gapMidi, List(34) { 0.1f })
        assertEquals(1, gapBars.size, "bars=$gapBars")
        assertEquals(60f, gapBars.single().midi)
        assertEquals(0L, gapBars.single().startMs)
        assertEquals(680L, gapBars.single().endMs)

        // Quiet bleed below the adaptive RMS gate produces no bars.
        val bleedBars = segmentPitchFramesToBars(List(20) { 60f }, List(20) { 0.005f })
        assertTrue(bleedBars.isEmpty(), "bars=$bleedBars")
    }

    @Test
    fun smoothPitchTrackUpgradesLegacyV1Bars() {
        val legacy = PitchTrack(
            version = 1,
            bars = listOf(
                PitchBar(0, 60, 59.7f),
                PitchBar(80, 180, 60.2f),
                PitchBar(260, 420, 64.6f),
                PitchBar(500, 560, 70.2f),
            ),
        )
        val smoothed = smoothPitchTrack(legacy)
        assertEquals(2, smoothed.version)
        assertEquals(
            listOf(PitchBar(0, 180, 60f), PitchBar(260, 420, 65f)),
            smoothed.bars,
        )
        val alreadyV2 = PitchTrack(version = 2, bars = listOf(PitchBar(0, 200, 60.4f)))
        assertEquals(alreadyV2, smoothPitchTrack(alreadyV2))
    }

    @Test
    fun scorerRewindDropsFutureFramesAndRestoresTrailingCombo() {
        val scorer = KaraokeScorer(PitchTrack(bars = listOf(PitchBar(0L, 2000L, 69f))))
        for (position in listOf(0L, 100L, 200L)) {
            assertEquals(PitchVerdict.PERFECT, scorer.evaluateFrame(position, 69f).verdict)
        }
        assertEquals(PitchVerdict.MISS, scorer.evaluateFrame(300L, 75f).verdict)
        assertEquals(PitchVerdict.PERFECT, scorer.evaluateFrame(400L, 69f).verdict)
        assertEquals(2, scorer.evaluateFrame(500L, 69f).combo)

        // Rewinding to 300 removes frames >= 300; the three leading PERFECT frames remain.
        scorer.rewindTo(300L)
        assertEquals(4, scorer.evaluateFrame(300L, 69f).combo)

        // A trailing MISS keeps combo at 0; rewinding past that MISS restores the hit streak.
        val fresh = KaraokeScorer(PitchTrack(bars = listOf(PitchBar(0L, 2000L, 69f))))
        for (position in listOf(0L, 100L, 200L)) fresh.evaluateFrame(position, 69f)
        assertEquals(PitchVerdict.MISS, fresh.evaluateFrame(300L, 75f).verdict)
        fresh.rewindTo(400L)
        assertEquals(1, fresh.evaluateFrame(400L, 69f).combo)
        fresh.rewindTo(300L)
        assertEquals(4, fresh.evaluateFrame(300L, 69f).combo)
        assertEquals(100f, fresh.summary().pitchScore, 0.001f)
    }

    @Test
    fun offlineSeparationAndMixWriteValidWav() {
        val dir = Files.createTempDirectory("karaoke-dsp-test")
        try {
            val frames = 6000 // crosses the 4096-frame streaming chunk boundary
            val left = FloatArray(frames) { i ->
                (0.4 * sin(2.0 * PI * 440.0 * i / 44100.0) + 0.2 * sin(2.0 * PI * 100.0 * i / 44100.0)).toFloat()
            }
            val right = FloatArray(frames) { i ->
                (0.4 * sin(2.0 * PI * 440.0 * i / 44100.0) - 0.15 * sin(2.0 * PI * 100.0 * i / 44100.0)).toFloat()
            }
            val input = dir.resolve("input.f32")
            writeStereoF32(input, left, right)
            val acc = dir.resolve("acc.f32")
            val voc = dir.resolve("voc.f32")
            separateMidSidePcmFiles(input, acc, voc)

            val original = readAllFloats(input)
            val accFloats = readAllFloats(acc)
            val vocFloats = readAllFloats(voc)
            assertEquals(original.size, accFloats.size)
            assertEquals(original.size, vocFloats.size)
            for (i in original.indices) {
                assertEquals(original[i], accFloats[i] + vocFloats[i], 1e-5f)
            }
            for (frame in 0 until frames) {
                assertEquals(vocFloats[frame * 2], vocFloats[frame * 2 + 1], 1e-6f)
            }

            val recPcm = dir.resolve("rec.f32")
            val rec = FloatArray(frames) { i -> (0.3 * sin(2.0 * PI * 523.25 * i / 44100.0)).toFloat() }
            writeMonoF32(recPcm, rec)
            val wav = dir.resolve("mix.wav")
            mixKaraokeToWav(
                acc,
                recPcm,
                wav,
                KaraokeMixSettings(offsetMs = 50, reverb = ReverbPreset.KTV),
            )

            val bytes = Files.readAllBytes(wav)
            assertEquals("RIFF", String(bytes.copyOfRange(0, 4), Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes.copyOfRange(8, 12), Charsets.US_ASCII))
            assertEquals(44 + frames * 4, bytes.size)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1, header.getShort(20).toInt()) // PCM
            assertEquals(2, header.getShort(22).toInt()) // stereo
            assertEquals(44100, header.getInt(24))
            assertEquals(16, header.getShort(34).toInt()) // 16-bit
            assertEquals(frames * 4, header.getInt(40))
            val data = ByteBuffer.wrap(bytes, 44, frames * 4).order(ByteOrder.LITTLE_ENDIAN)
            var nonZeroSamples = 0
            repeat(frames * 2) { if (data.short != 0.toShort()) nonZeroSamples++ }
            assertTrue(nonZeroSamples > 0)

            val originalSignal = FloatArray(4410) { i -> (0.2 * sin(2.0 * PI * 330.0 * i / 44100.0)).toFloat() }
            val reverbed = originalSignal.copyOf()
            FreeverbProcessor().applyInPlace(reverbed, ReverbPreset.KTV)
            assertTrue(reverbed.all { it.isFinite() })
            val untouched = originalSignal.copyOf()
            FreeverbProcessor().applyInPlace(untouched, ReverbPreset.ORIGINAL)
            assertTrue(originalSignal.contentEquals(untouched))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun extractLocalPitchTrackFindsSustainedNote() {
        val dir = Files.createTempDirectory("karaoke-pitch-test")
        try {
            val samples = FloatArray(22050) { i -> (0.4 * sin(2.0 * PI * 440.0 * i / 44100.0)).toFloat() }
            val pcm = dir.resolve("vocal.f32")
            writeMonoF32(pcm, samples)
            val track = extractLocalPitchTrack(pcm, channels = 1)
            assertTrue(track.bars.isNotEmpty(), "expected at least one pitch bar")
            val bar = track.bars.maxBy { it.endMs - it.startMs }
            assertEquals(69f, bar.midi, 0.3f)
            assertTrue(bar.endMs - bar.startMs >= 80L)
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun acousticLatencyMeasurementFindsArtificialDelay() {
        val chirp = generateCalibrationChirp(44100)
        val delaySamples = 44100 * 165 / 1000
        val recorded = FloatArray(delaySamples + chirp.size)
        for (i in chirp.indices) recorded[delaySamples + i] = chirp[i] * 0.7f
        val measured = measureAcousticLatencyMs(chirp, recorded, 44100)
        assertNotNull(measured)
        assertTrue(measured in 162..168, "measured=$measured")
        assertNull(measureAcousticLatencyMs(chirp, FloatArray(chirp.size)))
    }

    @Test
    fun localStorePersistsConfigRecordsLatencyAndCleansAudio() {
        val dir = Files.createTempDirectory("karaoke-store-test")
        try {
            val store = KaraokeLocalStore(dir)
            assertFalse(store.loadConfig().isConfigured)
            val config = KaraokeServerConfig("http://127.0.0.1:8080", "secret")
            store.saveConfig(config)
            assertEquals(config, KaraokeLocalStore(dir).loadConfig())
            assertTrue(store.loadConfig().isConfigured)

            val works = store.worksDir()
            assertTrue(Files.isDirectory(works))
            val stemsDir = store.stemsCacheDir("abc_268")
            assertTrue(Files.isDirectory(stemsDir))
            Files.writeString(stemsDir.resolve("vocal.f32"), "x")
            store.pruneStemsCache(0L)
            assertFalse(Files.exists(stemsDir))
            val secondStem = store.stemsCacheDir("def_270")
            Files.writeString(secondStem.resolve("vocal.f32"), "y")
            store.clearStemsCache()
            assertFalse(Files.exists(secondStem))

            val audioFile = works.resolve("rec-1.wav")
            Files.writeString(audioFile, "audio")
            val record = KaraokeRecord(
                recordId = "rec-1",
                songKey = "songkey",
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                totalScore = 95f,
                pitchScore = 96f,
                rhythmScore = 93f,
                grade = "SSS",
                durationMs = 269000,
                deviceName = "PC",
                deviceOs = "windows",
                sungAt = 1000L,
                updatedAt = 1000L,
                localAudioPath = audioFile.toString(),
            )
            store.saveRecord(record)
            store.saveRecord(record.copy(recordId = "rec-2", songKey = "other", sungAt = 2000L, localAudioPath = null))
            assertEquals(listOf("rec-2", "rec-1"), store.listRecords().map { it.recordId })
            assertEquals(listOf("rec-1"), store.listRecords("songkey").map { it.recordId })
            assertTrue(Files.exists(audioFile))
            store.deleteRecord("rec-1")
            assertFalse(Files.exists(audioFile))
            assertEquals(listOf("rec-2"), KaraokeLocalStore(dir).listRecords().map { it.recordId })

            assertNull(store.getLatency("airpods"))
            val profile = LatencyProfile("airpods", "windows", "AirPods Pro", "bluetooth", 165, "user", 5000L)
            store.saveLatency(profile)
            assertEquals(profile, KaraokeLocalStore(dir).getLatency("airpods"))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun scorerHonorsSemitoneOffsetAndNativePitchShiftPreservesFrameCount() {
        val track = PitchTrack(bars = listOf(PitchBar(0L, 1000L, 69f)))
        val scorer = KaraokeScorer(track).apply { semitoneOffset = -2f }
        val hit = scorer.evaluateFrame(200L, 67f)
        assertEquals(67f, hit.targetMidi)
        assertEquals(PitchVerdict.PERFECT, hit.verdict)

        val dir = Files.createTempDirectory("karaoke-pitch-shift-test")
        try {
            val frames = 22050
            val left = sine(440.0, size = frames, amplitude = 0.35f)
            val right = sine(554.37, size = frames, amplitude = 0.35f)
            val inPcm = dir.resolve("in.pcm")
            val outPcm = dir.resolve("out.pcm")
            writeStereoF32(inPcm, left, right)
            com.lxpure.desktop.NativeKaraokeEngine.pitchShiftPcm(inPcm, outPcm, 2f)
            assertEquals(Files.size(inPcm), Files.size(outPcm))
            val shifted = readAllFloats(outPcm)
            assertTrue(shifted.all { it.isFinite() })
            assertTrue(shifted.any { kotlin.math.abs(it) > 0.1f })
        } finally {
            deleteTree(dir)
        }
    }
}

private fun sine(freq: Double, sampleRate: Int = 44100, size: Int = 2048, amplitude: Float = 0.5f): FloatArray =
    FloatArray(size) { i -> (amplitude * sin(2.0 * PI * freq * i / sampleRate)).toFloat() }

private fun writeStereoF32(path: Path, left: FloatArray, right: FloatArray) {
    val buffer = ByteBuffer.allocate(left.size * 8).order(ByteOrder.LITTLE_ENDIAN)
    for (i in left.indices) {
        buffer.putFloat(left[i])
        buffer.putFloat(right[i])
    }
    Files.write(path, buffer.array())
}

private fun writeMonoF32(path: Path, samples: FloatArray) {
    val buffer = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
    for (sample in samples) buffer.putFloat(sample)
    Files.write(path, buffer.array())
}

private fun readAllFloats(path: Path): FloatArray {
    val bytes = Files.readAllBytes(path)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    return FloatArray(bytes.size / 4) { buffer.float }
}

private fun deleteTree(path: Path) {
    if (!Files.exists(path)) return
    Files.walk(path).use { stream ->
        stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}
