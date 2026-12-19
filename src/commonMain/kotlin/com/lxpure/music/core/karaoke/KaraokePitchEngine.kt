package com.lxpure.music.core.karaoke

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.min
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
        if (sungMidi == null) {
            combo = 0
            frames += FrameRecord(positionMs, 0f, 0f, false)
            return PitchHitResult(
                targetMidi = bar.midi,
                semitonesOff = null,
                verdict = PitchVerdict.MISS,
                rhythmHit = false,
                combo = combo,
            )
        }

        val diff = sungMidi - bar.midi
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
            targetMidi = bar.midi,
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
}
