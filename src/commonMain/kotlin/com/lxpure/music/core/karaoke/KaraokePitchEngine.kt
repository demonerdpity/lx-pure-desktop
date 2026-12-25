package com.lxpure.music.core.karaoke

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

/** Pure-Kotlin YIN monophonic pitch detector tuned for the human vocal range. */
class YinPitchDetector(
    private val sampleRate: Int = 44100,
    private val frameSize: Int = 2048,
) {
    private val minFrequency = 75f
    private val maxFrequency = 1050f
    private val rmsThreshold = 0.008f
    private val yinThreshold = 0.15f
    private val minTau = maxOf(2, (sampleRate / maxFrequency).toInt())
    private val maxTau = minOf(frameSize / 2 - 1, (sampleRate / minFrequency).toInt())
    private val windowSize = min(frameSize - maxTau, frameSize / 2)
    private val difference = FloatArray(maxTau + 2)
    private val cumulative = FloatArray(maxTau + 2)

    /** Returns a fractional MIDI note number, or null for silence/unvoiced input. */
    fun detectMidi(frame: FloatArray): Float? {
        if (frame.size < frameSize || maxTau <= minTau) return null
        var energy = 0.0
        for (i in 0 until windowSize) {
            val v = frame[i]
            energy += v * v
        }
        val rms = sqrt(energy / windowSize).toFloat()
        if (rms < rmsThreshold) return null

        // Difference function d(tau).
        difference[0] = 0f
        for (tau in 1..maxTau) {
            var sum = 0f
            for (j in 0 until windowSize) {
                val delta = frame[j] - frame[j + tau]
                sum += delta * delta
            }
            difference[tau] = sum
        }

        // Cumulative mean normalized difference function (CMNDF).
        cumulative[0] = 1f
        var runningSum = 0f
        for (tau in 1..maxTau) {
            runningSum += difference[tau]
            cumulative[tau] = if (runningSum > 1e-12f) difference[tau] * tau / runningSum else 1f
        }

        // First dip below threshold, then descend to its local minimum.
        var bestTau = -1
        for (tau in minTau..maxTau) {
            if (cumulative[tau] < yinThreshold) {
                var t = tau
                while (t + 1 <= maxTau && cumulative[t + 1] < cumulative[t]) t++
                bestTau = t
                break
            }
        }
        if (bestTau < 0) {
            // Fallback to the global minimum, rejecting clearly unvoiced frames.
            var minTauFound = minTau
            for (tau in minTau..maxTau) {
                if (cumulative[tau] < cumulative[minTauFound]) minTauFound = tau
            }
            if (cumulative[minTauFound] > 0.5f) return null
            bestTau = minTauFound
        }

        // Parabolic interpolation around bestTau.
        var betterTau = bestTau.toFloat()
        if (bestTau > minTau && bestTau < maxTau) {
            val x0 = cumulative[bestTau - 1]
            val x1 = cumulative[bestTau]
            val x2 = cumulative[bestTau + 1]
            val denominator = 2f * (2f * x1 - x0 - x2)
            if (abs(denominator) > 1e-9f) {
                val delta = (x2 - x0) / denominator
                if (abs(delta) <= 1f) betterTau = bestTau + delta
            }
        }
        if (betterTau <= 0f) return null

        val frequency = sampleRate / betterTau
        if (frequency !in minFrequency..maxFrequency) return null
        return 69f + 12f * log2(frequency / 440f)
    }
}

private val MIDI_NOTE_NAMES = arrayOf(
    "C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B",
)

/** 将有效有限 MIDI 映射到 0..127 的半音整数；NaN/Infinity/越界/空值返回 null。 */
internal fun midiSemitoneOrNull(midi: Float?): Int? {
    if (midi == null || !midi.isFinite() || midi < 0f || midi > 127f) return null
    return round(midi).toInt()
}

/**
 * MIDI 音名（A4=440=MIDI 69，C4=MIDI 60）。升号统一使用 U+266F "♯"。
 * 仅命名有限且位于 0..127 的 MIDI；空值/NaN/Infinity/越界返回 null，不静默回退为 C。
 */
fun midiNoteName(midi: Float?): String? {
    val semitone = midiSemitoneOrNull(midi) ?: return null
    return MIDI_NOTE_NAMES[semitone % 12] + (semitone / 12 - 1)
}

enum class PitchVerdict { PERFECT, GOOD, MISS }

data class PitchHitResult(
    val targetMidi: Float?,
    val semitonesOff: Float?,
    val verdict: PitchVerdict?,
    val rhythmHit: Boolean,
    val combo: Int,
)

class KaraokeScorer(private val pitchTrack: PitchTrack) {
    private data class FrameRecord(
        val positionMs: Long,
        val points: Float,
        val pitchPoints: Float,
        val rhythmHit: Boolean,
    )

    private val frames = ArrayList<FrameRecord>()
    private var combo = 0

    @Volatile
    var semitoneOffset: Float = 0f

    val currentCombo: Int get() = combo

    private fun targetBarAt(positionMs: Long): PitchBar? {
        // Bars are normally sorted by startMs; linear scan keeps arbitrary input safe.
        for (bar in pitchTrack.bars) {
            if (positionMs >= bar.startMs && positionMs < bar.endMs) return bar
        }
        return null
    }

    fun evaluateFrame(positionMs: Long, sungMidi: Float?): PitchHitResult {
        val bar = targetBarAt(positionMs)
        if (bar == null) {
            return PitchHitResult(
                targetMidi = null,
                semitonesOff = null,
                verdict = null,
                rhythmHit = false,
                combo = combo,
            )
        }
        val targetMidi = bar.midi + semitoneOffset
        if (sungMidi == null) {
            combo = 0
            frames += FrameRecord(positionMs, 0f, 0f, false)
            return PitchHitResult(
                targetMidi = targetMidi,
                semitonesOff = null,
                verdict = PitchVerdict.MISS,
                rhythmHit = false,
                combo = combo,
            )
        }

        val diff = sungMidi - targetMidi
        // Octave folding: singing an octave above/below the reference is still acceptable.
        val foldedDiff = minOf(abs(diff), abs(diff - 12f), abs(diff + 12f))
        val verdict = when {
            foldedDiff <= 0.8f -> PitchVerdict.PERFECT
            foldedDiff <= 1.6f -> PitchVerdict.GOOD
            else -> PitchVerdict.MISS
        }
        val pitchPoints = when (verdict) {
            PitchVerdict.PERFECT -> 1f
            PitchVerdict.GOOD -> 0.75f
            PitchVerdict.MISS -> 0f
        }
        val rhythmHit = true
        val totalPoints = pitchPoints * 0.7f + 0.3f
        if (verdict == PitchVerdict.MISS) {
            combo = 0
        } else {
            combo++
        }
        frames += FrameRecord(positionMs, totalPoints, pitchPoints, rhythmHit)
        return PitchHitResult(
            targetMidi = targetMidi,
            semitonesOff = foldedDiff,
            verdict = verdict,
            rhythmHit = rhythmHit,
            combo = combo,
        )
    }

    /** Grade for frames inside [lineStartMs, lineEndMs], or null when the line has no frames. */
    fun finishLine(lineStartMs: Long, lineEndMs: Long): String? {
        val lineFrames = frames.filter { it.positionMs >= lineStartMs && it.positionMs <= lineEndMs }
        if (lineFrames.isEmpty()) return null
        val score = lineFrames.sumOf { it.points.toDouble() }.toFloat() * 100f / lineFrames.size
        return karaokeGrade(score)
    }

    fun summary(): KaraokeScoreSummary {
        if (frames.isEmpty()) {
            return KaraokeScoreSummary(
                totalScore = 0f,
                pitchScore = 0f,
                rhythmScore = 0f,
                grade = karaokeGrade(0f),
            )
        }
        val count = frames.size
        val total = frames.sumOf { it.points.toDouble() }.toFloat() * 100f / count
        val pitch = frames.sumOf { it.pitchPoints.toDouble() }.toFloat() * 100f / count
        val rhythm = frames.count { it.rhythmHit }.toFloat() * 100f / count
        return KaraokeScoreSummary(
            totalScore = total,
            pitchScore = pitch,
            rhythmScore = rhythm,
            grade = karaokeGrade(total),
        )
    }

    /** Drops frames at or after [positionMs] (for rewind) and restores the trailing combo. */
    fun rewindTo(positionMs: Long) {
        frames.removeAll { it.positionMs >= positionMs }
        combo = 0
        for (i in frames.indices.reversed()) {
            if (frames[i].pitchPoints > 0f) combo++ else break
        }
    }
}

private fun medianOf(values: List<Float>): Float {
    if (values.isEmpty()) return 0f
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5f
}

/**
 * Pitch v2 frame segmentation: adaptive RMS noise gate, ±12 semitone octave-glitch
 * correction against ±4-frame neighbors, 7-frame median filter, integer MIDI
 * quantization with 3-frame / 0.65-semitone hysteresis lock, 100 ms same-note gap
 * bridge, and a 140 ms minimum bar duration.
 */
internal fun segmentPitchFramesToBars(
    rawMidis: List<Float?>,
    rawRms: List<Float>,
    hopMs: Int = 20,
    medianRadius: Int = 3,
    minBarMs: Long = 140L,
): List<PitchBar> {
    if (rawMidis.isEmpty()) return emptyList()

    val rmsThreshold = maxOf(0.015f, medianOf(rawRms) * 0.22f)
    val gated = ArrayList<Float?>(rawMidis.size)
    for (i in rawMidis.indices) {
        val rms = rawRms.getOrElse(i) { 0f }
        gated += rawMidis[i]?.takeIf { rms >= rmsThreshold }
    }

    val corrected = ArrayList<Float?>(gated.size)
    for (i in gated.indices) {
        val midi = gated[i]
        if (midi == null) {
            corrected += null
            continue
        }
        val neighbors = listOfNotNull(gated.getOrNull(i - 4), gated.getOrNull(i + 4))
        val firstDiff = neighbors.firstOrNull()?.let { midi - it }
        val octaveOff = firstDiff != null && abs(firstDiff) in 10.5f..13.5f &&
            neighbors.all { neighbor ->
                val diff = midi - neighbor
                abs(diff) in 10.5f..13.5f && (diff > 0f) == (firstDiff > 0f)
            }
        corrected += if (octaveOff) midi - (if (firstDiff!! > 0f) 12f else -12f) else midi
    }

    val smoothed = ArrayList<Float?>(corrected.size)
    for (i in corrected.indices) {
        val window = ArrayList<Float>(7)
        for (offset in -medianRadius..medianRadius) {
            corrected.getOrNull(i + offset)?.let { window += it }
        }
        if (window.size >= 4) {
            window.sort()
            smoothed += window[window.size / 2]
        } else {
            smoothed += null
        }
    }

    val locked = ArrayList<Int?>(smoothed.size)
    var lock: Int? = null
    var candidate: Int? = null
    var candidateFrames = 0
    for (value in smoothed) {
        if (value == null) {
            locked += null
            lock = null
            candidate = null
            candidateFrames = 0
            continue
        }
        val current = lock
        if (current == null) {
            lock = round(value).toInt()
            locked += lock
            continue
        }
        if (abs(value - current) <= 0.65f) {
            candidate = null
            candidateFrames = 0
            locked += current
            continue
        }
        val quantized = round(value).toInt()
        if (quantized == current) {
            candidate = null
            candidateFrames = 0
            locked += current
            continue
        }
        if (quantized == candidate) {
            candidateFrames++
        } else {
            candidate = quantized
            candidateFrames = 1
        }
        if (candidateFrames >= 3) {
            lock = quantized
            candidate = null
            candidateFrames = 0
        }
        locked += lock
    }

    val segments = ArrayList<IntArray>() // [midi, startFrame, endFrameExclusive]
    var index = 0
    while (index < locked.size) {
        val note = locked[index]
        if (note == null) {
            index++
            continue
        }
        var end = index + 1
        while (end < locked.size && locked[end] == note) end++
        segments += intArrayOf(note, index, end)
        index = end
    }

    val merged = ArrayList<IntArray>()
    for (segment in segments) {
        val last = merged.lastOrNull()
        if (last != null && last[0] == segment[0] && (segment[1] - last[2]) * hopMs <= 100) {
            last[2] = maxOf(last[2], segment[2])
        } else {
            merged += segment.copyOf()
        }
    }

    return merged.mapNotNull { segment ->
        val startMs = segment[1].toLong() * hopMs
        val endMs = segment[2].toLong() * hopMs
        if (endMs - startMs < minBarMs) null else PitchBar(startMs = startMs, endMs = endMs, midi = segment[0].toFloat())
    }
}

/**
 * Upgrades legacy v1 pitch tracks: snaps bars to integer MIDI, merges adjacent
 * same-note bars with gaps up to 100 ms, and drops bars shorter than 140 ms.
 */
fun smoothPitchTrack(track: PitchTrack): PitchTrack {
    if (track.version >= 2 || track.bars.isEmpty()) return track
    val merged = ArrayList<PitchBar>()
    for (bar in track.bars) {
        val snapped = round(bar.midi)
        val last = merged.lastOrNull()
        if (last != null && last.midi == snapped && bar.startMs <= last.endMs + 100L) {
            merged[merged.size - 1] = last.copy(endMs = maxOf(last.endMs, bar.endMs))
        } else {
            merged += PitchBar(startMs = bar.startMs, endMs = bar.endMs, midi = snapped)
        }
    }
    val bars = merged.filter { it.endMs - it.startMs >= 140L }
    return track.copy(version = 2, bars = bars)
}
