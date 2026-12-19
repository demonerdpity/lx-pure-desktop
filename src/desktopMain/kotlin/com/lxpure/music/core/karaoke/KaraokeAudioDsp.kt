package com.lxpure.music.core.karaoke

import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

private const val PCM_CHUNK_FRAMES = 4096

private const val STEREO_F32_BYTES_PER_FRAME = 8
private const val MONO_F32_BYTES_PER_FRAME = 4

private const val WAV_HEADER_BYTES = 44

/** Classic Schroeder/Freeverb reverb (parallel comb filters + series allpass filters). */
class FreeverbProcessor(private val sampleRate: Int = 44100) {
    private class Comb(val buffer: FloatArray) {
        var index = 0
        var filterStore = 0f
    }

    private class Allpass(val buffer: FloatArray) {
        var index = 0
    }

    private var combs: Array<Comb> = emptyArray()
    private var allpasses: Array<Allpass> = emptyArray()
    private var feedback = 0f
    private var damp1 = 0f
    private var damp2 = 1f

    private fun prepare(preset: ReverbPreset) {
        val scale = sampleRate / 44100.0
        feedback = preset.roomSize.coerceIn(0f, 1f) * 0.28f + 0.7f
        damp1 = preset.damping.coerceIn(0f, 1f) * 0.4f
        damp2 = 1f - damp1
        val combTunings = intArrayOf(1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617)
        val allpassTunings = intArrayOf(556, 441, 341, 225)
        combs = Array(combTunings.size) { i ->
            Comb(FloatArray(max(1, (combTunings[i] * scale).roundToInt())))
        }
        allpasses = Array(allpassTunings.size) { i ->
            Allpass(FloatArray(max(1, (allpassTunings[i] * scale).roundToInt())))
        }
    }

    private fun reverbSample(input: Float): Float {
        val fed = input * 0.015f
        var combSum = 0f
        for (comb in combs) {
            val delayed = comb.buffer[comb.index]
            comb.filterStore = delayed * damp2 + comb.filterStore * damp1
            comb.buffer[comb.index] = fed + comb.filterStore * feedback
            comb.index++
            if (comb.index >= comb.buffer.size) comb.index = 0
            combSum += delayed
        }
        var allpassOut = combSum
        for (allpass in allpasses) {
            val bufferOut = allpass.buffer[allpass.index]
            val out = -allpassOut + bufferOut
            allpass.buffer[allpass.index] = allpassOut + bufferOut * 0.5f
            allpass.index++
            if (allpass.index >= allpass.buffer.size) allpass.index = 0
            allpassOut = out
        }
        return allpassOut
    }

    fun applyInPlace(mono: FloatArray, preset: ReverbPreset) {
        if (preset.wet <= 0f) return
        prepare(preset)
        val wetSignal = FloatArray(mono.size)
        for (i in mono.indices) wetSignal[i] = reverbSample(mono[i])
        val wetMix = preset.wet.coerceIn(0f, 1f)
        for (i in mono.indices) {
            mono[i] = mono[i] * (1f - wetMix) + wetSignal[i] * wetMix * 3f
        }
    }

    internal fun beginStream(preset: ReverbPreset) {
        prepare(preset)
    }

    internal fun processStreamChunk(
        input: FloatArray,
        output: FloatArray,
        length: Int,
        preset: ReverbPreset,
    ) {
        if (preset.wet <= 0f) {
            for (i in 0 until length) output[i] = input[i]
            return
        }
        val wetMix = preset.wet.coerceIn(0f, 1f)
        for (i in 0 until length) {
            val dry = input[i]
            output[i] = dry * (1f - wetMix) + reverbSample(dry) * wetMix * 3f
        }
    }
}

/** Reads up to [buffer].size bytes, looping until full or EOF. Returns bytes read. */
private fun readUpTo(input: InputStream, buffer: ByteArray, length: Int = buffer.size): Int {
    var total = 0
    while (total < length) {
        val n = input.read(buffer, total, length - total)
        if (n < 0) break
        total += n
    }
    return total
}

/**
 * Pure-Kotlin offline fallback separation on interleaved stereo float32 PCM:
 * a one-pole 150Hz low-pass keeps the bass in the accompaniment while the
 * center vocal (mid minus low band) is written to both vocal channels.
 * Guarantees acc + voc == input per sample within float rounding.
 */
fun separateMidSidePcmFiles(
    inputStereoF32Pcm: Path,
    accOutPcm: Path,
    vocOutPcm: Path,
    sampleRate: Int = 44100,
) {
    accOutPcm.parent?.let { Files.createDirectories(it) }
    vocOutPcm.parent?.let { Files.createDirectories(it) }

    val chunkBytes = PCM_CHUNK_FRAMES * STEREO_F32_BYTES_PER_FRAME
    val inBytes = ByteArray(chunkBytes)
    val accBytes = ByteArray(chunkBytes)
    val vocBytes = ByteArray(chunkBytes)
    val inBuffer = ByteBuffer.wrap(inBytes).order(ByteOrder.LITTLE_ENDIAN)
    val accBuffer = ByteBuffer.wrap(accBytes).order(ByteOrder.LITTLE_ENDIAN)
    val vocBuffer = ByteBuffer.wrap(vocBytes).order(ByteOrder.LITTLE_ENDIAN)
    val lowPassAlpha = 1f - exp(-2.0 * PI * 150.0 / sampleRate).toFloat()
    var lowPassState = 0f

    FileInputStream(inputStereoF32Pcm.toFile()).buffered(64 * 1024).use { input ->
        FileOutputStream(accOutPcm.toFile()).buffered(64 * 1024).use { accOut ->
            FileOutputStream(vocOutPcm.toFile()).buffered(64 * 1024).use { vocOut ->
                while (true) {
                    val read = readUpTo(input, inBytes)
                    if (read == 0) break
                    if (read % STEREO_F32_BYTES_PER_FRAME != 0) {
                        error("PCM 文件不是立体声 float32 帧的整数倍")
                    }
                    val frames = read / STEREO_F32_BYTES_PER_FRAME
                    inBuffer.clear()
                    accBuffer.clear()
                    vocBuffer.clear()
                    for (i in 0 until frames) {
                        val left = inBuffer.float
                        val right = inBuffer.float
                        val mid = (left + right) * 0.5f
                        lowPassState += lowPassAlpha * (mid - lowPassState)
                        val vocal = mid - lowPassState
                        accBuffer.putFloat(left - vocal)
                        accBuffer.putFloat(right - vocal)
                        vocBuffer.putFloat(vocal)
                        vocBuffer.putFloat(vocal)
                    }
                    accOut.write(accBytes, 0, frames * STEREO_F32_BYTES_PER_FRAME)
                    vocOut.write(vocBytes, 0, frames * STEREO_F32_BYTES_PER_FRAME)
                    if (read < chunkBytes) break
                }
            }
        }
    }
}

/** Extracts a reference pitch track from a vocal stem using streaming YIN detection. */
fun extractLocalPitchTrack(
    vocalStereoOrMonoF32Pcm: Path,
    channels: Int,
    sampleRate: Int = 44100,
): PitchTrack {
    require(channels in 1..2) { "channels must be 1 or 2" }
    val hopMs = 20
    val frameSize = 2048
    val hopSamples = sampleRate * hopMs / 1000
    val frameBytes = channels * MONO_F32_BYTES_PER_FRAME
    val chunkBytes = PCM_CHUNK_FRAMES * frameBytes
    val bytes = ByteArray(chunkBytes)
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val detector = YinPitchDetector(sampleRate, frameSize)
    val ring = FloatArray(frameSize)
    val frame = FloatArray(frameSize)
    var writePos = 0
    var totalSamples = 0L
    var sinceEmit = 0
    val times = ArrayList<Long>()
    val rawMidi = ArrayList<Float?>()

    fun emitFrame() {
        for (i in 0 until frameSize) frame[i] = ring[(writePos + i) % frameSize]
        rawMidi += detector.detectMidi(frame)
        val centerSamples = totalSamples - frameSize / 2
        times += max(0L, centerSamples * 1000L / sampleRate)
        sinceEmit = 0
    }

    FileInputStream(vocalStereoOrMonoF32Pcm.toFile()).buffered(64 * 1024).use { input ->
        while (true) {
            val read = readUpTo(input, bytes)
            if (read == 0) break
            if (read % frameBytes != 0) error("人声 PCM 不是 float32 帧的整数倍")
            val frames = read / frameBytes
            buffer.clear()
            for (i in 0 until frames) {
                val mono = if (channels == 1) {
                    buffer.float
                } else {
                    val first = buffer.float
                    val second = buffer.float
                    (first + second) * 0.5f
                }
                ring[writePos] = mono
                writePos++
                if (writePos >= frameSize) writePos = 0
                totalSamples++
                sinceEmit++
                if (totalSamples >= frameSize && sinceEmit >= hopSamples) emitFrame()
            }
            if (read < chunkBytes) break
        }
    }

    // 5-frame median smoothing, requiring at least 3 valid frames in the window.
    val smoothed = ArrayList<Float?>(rawMidi.size)
    for (i in rawMidi.indices) {
        val window = ArrayList<Float>(5)
        for (offset in -2..2) {
            val j = i + offset
            if (j in rawMidi.indices) rawMidi[j]?.let { window += it }
        }
        if (window.size >= 3) {
            window.sort()
            smoothed += window[window.size / 2]
        } else {
            smoothed += null
        }
    }

    // Merge same-pitch segments and drop fragments shorter than 80ms.
    val bars = ArrayList<PitchBar>()
    var segmentStart = -1
    var segmentSum = 0.0
    var segmentCount = 0

    fun closeSegment(endIndex: Int) {
        if (segmentStart < 0) return
        val startMs = times[segmentStart]
        val endMs = times[endIndex] + hopMs
        if (endMs - startMs >= 80L && segmentCount > 0) {
            bars += PitchBar(startMs = startMs, endMs = endMs, midi = (segmentSum / segmentCount).toFloat())
        }
        segmentStart = -1
        segmentSum = 0.0
        segmentCount = 0
    }

    for (i in smoothed.indices) {
        val midi = smoothed[i]
        if (midi == null) {
            closeSegment(i - 1)
            continue
        }
        if (segmentStart < 0) {
            segmentStart = i
            segmentSum = midi.toDouble()
            segmentCount = 1
        } else if (abs(midi - (segmentSum / segmentCount).toFloat()) <= 0.5f) {
            segmentSum += midi
            segmentCount++
        } else {
            closeSegment(i - 1)
            segmentStart = i
            segmentSum = midi.toDouble()
            segmentCount = 1
        }
    }
    if (segmentStart >= 0) closeSegment(smoothed.size - 1)

    return PitchTrack(version = 1, sampleRate = sampleRate, hopMs = hopMs, bars = bars)
}

private class MonoF32Reader(path: Path) : Closeable {
    private val input = FileInputStream(path.toFile()).buffered(64 * 1024)
    private val bytes = ByteArray(PCM_CHUNK_FRAMES * MONO_F32_BYTES_PER_FRAME)
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private var remainingFrames = Files.size(path) / MONO_F32_BYTES_PER_FRAME

    fun skipFrames(count: Long) {
        val target = min(count, remainingFrames).coerceAtLeast(0L)
        var toSkip = target
        while (toSkip > 0) {
            val chunk = min(toSkip, (bytes.size / MONO_F32_BYTES_PER_FRAME).toLong()).toInt()
            val wantBytes = chunk * MONO_F32_BYTES_PER_FRAME
            val got = readUpTo(input, bytes, wantBytes)
            val frames = got / MONO_F32_BYTES_PER_FRAME
            if (frames <= 0) break
            toSkip -= frames
            if (got < wantBytes) break
        }
        remainingFrames = (remainingFrames - (target - toSkip)).coerceAtLeast(0L)
    }

    /** Reads up to [count] frames into [out] starting at [offset]; returns frames read. */
    fun read(out: FloatArray, offset: Int, count: Int): Int {
        val want = min(count.toLong(), remainingFrames).toInt()
        if (want <= 0) return 0
        val wantBytes = want * MONO_F32_BYTES_PER_FRAME
        var got = 0
        while (got < wantBytes) {
            val n = input.read(bytes, got, wantBytes - got)
            if (n < 0) break
            got += n
        }
        val frames = got / MONO_F32_BYTES_PER_FRAME
        buffer.clear()
        for (i in 0 until frames) out[offset + i] = buffer.float
        remainingFrames = if (got < wantBytes) 0L else remainingFrames - frames
        return frames
    }

    override fun close() = input.close()
}

private fun softClip(value: Float): Float {
    if (!value.isFinite()) return 0f
    val magnitude = abs(value)
    if (magnitude <= 0.9f) return value
    val limited = 0.9f + 0.1f * tanh((magnitude - 0.9f) / 0.1f)
    return if (value < 0f) -limited else limited
}

/**
 * Streams accompaniment stereo + recorded mono vocals, applies the latency offset,
 * reverb and gains, soft-clips, and writes a standard 44.1kHz 16-bit stereo WAV.
 * A positive [KaraokeMixSettings.offsetMs] advances the recorded vocal (compensating
 * recording delay); a negative value delays it with silence.
 */
fun mixKaraokeToWav(
    accStereoF32Pcm: Path,
    recMonoF32Pcm: Path,
    outWavPath: Path,
    mix: KaraokeMixSettings,
    sampleRate: Int = 44100,
) {
    outWavPath.parent?.let { Files.createDirectories(it) }
    val totalFrames = Files.size(accStereoF32Pcm) / STEREO_F32_BYTES_PER_FRAME
    val dataBytes = totalFrames * 4L

    val reverb = FreeverbProcessor(sampleRate)
    reverb.beginStream(mix.reverb)

    val offsetSamples = mix.offsetMs.toLong() * sampleRate / 1000L
    val accF32Bytes = PCM_CHUNK_FRAMES * STEREO_F32_BYTES_PER_FRAME
    val accBytes = ByteArray(accF32Bytes)
    val accBuffer = ByteBuffer.wrap(accBytes).order(ByteOrder.LITTLE_ENDIAN)
    val pcmOutBytes = ByteArray(PCM_CHUNK_FRAMES * 4)
    val pcmOutBuffer = ByteBuffer.wrap(pcmOutBytes).order(ByteOrder.LITTLE_ENDIAN)
    val vocalIn = FloatArray(PCM_CHUNK_FRAMES)
    val vocalWet = FloatArray(PCM_CHUNK_FRAMES)

    FileInputStream(accStereoF32Pcm.toFile()).buffered(64 * 1024).use { accInput ->
        MonoF32Reader(recMonoF32Pcm).use { recReader ->
            FileOutputStream(outWavPath.toFile()).buffered(64 * 1024).use { wavOut ->
                val header = ByteBuffer.allocate(WAV_HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray(Charsets.US_ASCII))
                header.putInt((36L + dataBytes).coerceAtMost(0xFFFFFFFFL).toInt())
                header.put("WAVE".toByteArray(Charsets.US_ASCII))
                header.put("fmt ".toByteArray(Charsets.US_ASCII))
                header.putInt(16)
                header.putShort(1)
                header.putShort(2)
                header.putInt(sampleRate)
                header.putInt(sampleRate * 4)
                header.putShort(4)
                header.putShort(16)
                header.put("data".toByteArray(Charsets.US_ASCII))
                header.putInt(dataBytes.toInt())
                wavOut.write(header.array())

                var delayRemaining = 0L
                if (offsetSamples > 0) recReader.skipFrames(offsetSamples) else delayRemaining = -offsetSamples

                var framesLeft = totalFrames
                while (framesLeft > 0) {
                    val wantFrames = min(framesLeft, PCM_CHUNK_FRAMES.toLong()).toInt()
                    val wantBytes = wantFrames * STEREO_F32_BYTES_PER_FRAME
                    val read = readUpTo(accInput, accBytes, wantBytes)
                    if (read == 0) break
                    if (read % STEREO_F32_BYTES_PER_FRAME != 0) error("伴奏 PCM 帧不完整")
                    val frames = read / STEREO_F32_BYTES_PER_FRAME
                    framesLeft -= frames

                    java.util.Arrays.fill(vocalIn, 0, frames, 0f)
                    var readOffset = 0
                    if (delayRemaining > 0) {
                        val delayed = min(delayRemaining, frames.toLong()).toInt()
                        delayRemaining -= delayed
                        readOffset = delayed
                    }
                    if (readOffset < frames) {
                        recReader.read(vocalIn, readOffset, frames - readOffset)
                    }
                    reverb.processStreamChunk(vocalIn, vocalWet, frames, mix.reverb)

                    accBuffer.clear()
                    pcmOutBuffer.clear()
                    for (i in 0 until frames) {
                        val accLeft = accBuffer.float * mix.accGain
                        val accRight = accBuffer.float * mix.accGain
                        val vocal = vocalWet[i] * mix.vocalGain
                        val left = softClip(accLeft + vocal)
                        val right = softClip(accRight + vocal)
                        pcmOutBuffer.putShort((left * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                        pcmOutBuffer.putShort((right * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                    }
                    wavOut.write(pcmOutBytes, 0, frames * 4)
                    if (read < wantBytes) break
                }
            }
        }
    }
}

/** Three short 800Hz→2000Hz Hann-windowed chirp pulses with silent gaps. */
fun generateCalibrationChirp(sampleRate: Int = 44100): FloatArray {
    val pulseSamples = sampleRate * 30 / 1000
    val gapSamples = sampleRate * 70 / 1000
    val out = FloatArray(3 * pulseSamples + 2 * gapSamples)
    val startHz = 800.0
    val endHz = 2000.0
    for (pulse in 0 until 3) {
        val start = pulse * (pulseSamples + gapSamples)
        var phase = 0.0
        for (i in 0 until pulseSamples) {
            val t = i.toDouble() / pulseSamples
            val frequency = startHz + (endHz - startHz) * t
            phase += 2.0 * PI * frequency / sampleRate
            val envelope = 0.5 - 0.5 * cos(2.0 * PI * t)
            out[start + i] = (sin(phase) * envelope * 0.8).toFloat()
        }
    }
    return out
}

/** Measures round-trip acoustic latency from a delayed microphone recording via normalized correlation. */
fun measureAcousticLatencyMs(
    referenceChirp: FloatArray,
    recordedMic: FloatArray,
    sampleRate: Int = 44100,
    minMs: Int = 5,
    maxMs: Int = 450,
): Int? {
    if (referenceChirp.isEmpty() || recordedMic.isEmpty()) return null
    val minOverlap = max(1, referenceChirp.size / 2)
    if (recordedMic.size < minOverlap) return null
    val minLag = max(0, sampleRate * minMs / 1000)
    val maxLag = min(sampleRate * maxMs / 1000, recordedMic.size - minOverlap)
    if (maxLag < minLag) return null

    val refPrefixEnergy = DoubleArray(referenceChirp.size + 1)
    for (i in referenceChirp.indices) {
        val v = referenceChirp[i].toDouble()
        refPrefixEnergy[i + 1] = refPrefixEnergy[i] + v * v
    }

    var bestLag = -1
    var bestScore = 0.0
    for (lag in minLag..maxLag) {
        val overlap = min(referenceChirp.size, recordedMic.size - lag)
        if (overlap < minOverlap) continue
        var dot = 0.0
        var recEnergy = 0.0
        for (i in 0 until overlap) {
            val ref = referenceChirp[i].toDouble()
            val mic = recordedMic[lag + i].toDouble()
            dot += ref * mic
            recEnergy += mic * mic
        }
        val refEnergy = refPrefixEnergy[overlap]
        if (refEnergy <= 1e-12 || recEnergy <= 1e-12) continue
        val coefficient = dot / sqrt(refEnergy * recEnergy)
        val score = coefficient * overlap / referenceChirp.size
        if (score > bestScore) {
            bestScore = score
            bestLag = lag
        }
    }
    if (bestLag < 0 || bestScore < 0.35) return null
    return (bestLag * 1000.0 / sampleRate).roundToInt()
}
