package com.lxpure.desktop

import com.lxpure.music.core.player.QueueNavigator
import com.lxpure.music.domain.model.RepeatMode

/** Exact portable Android 1.1.19 decoded-duration and premature-EOF rules. */
internal object DesktopPlaybackRecoveryPolicy {
    // Android's first two ready-stream transient windows. A refusal is never eligible.
    fun knownTransientRetryDelay(attempts:Int):Long? = when(attempts) {
        0 -> 1_200L
        1 -> 2_500L
        else -> null
    }

    const val MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS = 90_000L
    const val MAX_PREVIEW_ACTUAL_DURATION_MS = 75_000L
    const val PREVIEW_DURATION_RATIO_THRESHOLD = 0.55
    const val MIN_DURATION_FOR_TRUNCATED_EOF_CHECK_MS = 60_000L
    const val MIN_REMAINING_FOR_TRUNCATED_EOF_MS = 20_000L
    const val TRUNCATED_EOF_COMPLETION_RATIO_THRESHOLD = 0.85

    /**
     * Layer 2 (runtime) safety net: flags a decoded remote stream whose duration looks like a
     * VIP trial clip (<= 75s) and is far shorter than [expectedDurationMs] (< 55%).
     */
    fun isSuspectedPreviewOrTruncatedDuration(
        expectedDurationMs: Long,
        actualDurationMs: Long,
        isLocalOrOfflineTrack: Boolean
    ): Boolean {
        if (isLocalOrOfflineTrack ||
            expectedDurationMs < MIN_EXPECTED_DURATION_FOR_PREVIEW_CHECK_MS ||
            actualDurationMs <= 0L ||
            actualDurationMs > MAX_PREVIEW_ACTUAL_DURATION_MS
        ) {
            return false
        }
        return actualDurationMs < (expectedDurationMs.toDouble() * PREVIEW_DURATION_RATIO_THRESHOLD).toLong()
    }

    /**
     * Detects premature mid-song EOF on remote streams (e.g. CDN connection silently closing
     * mid-track without raising an IO exception), using `min(expected, player)` duration so
     * VBR overestimates and shorter cross-platform edits never false-trigger.
     */
    fun isPrematureTruncatedEof(
        expectedDurationMs: Long,
        playerDurationMs: Long,
        endedPositionMs: Long,
        isLocalOrOfflineTrack: Boolean
    ): Boolean {
        if (isLocalOrOfflineTrack) return false
        val referenceDurationMs = when {
            expectedDurationMs > 0L && playerDurationMs > 0L -> minOf(expectedDurationMs, playerDurationMs)
            playerDurationMs > 0L -> playerDurationMs
            expectedDurationMs > 0L -> expectedDurationMs
            else -> return false
        }
        if (referenceDurationMs < MIN_DURATION_FOR_TRUNCATED_EOF_CHECK_MS) return false
        val clampedPos = endedPositionMs.coerceAtLeast(0L)
        val remainingMs = referenceDurationMs - clampedPos
        return remainingMs >= MIN_REMAINING_FOR_TRUNCATED_EOF_MS &&
            clampedPos < (referenceDurationMs.toDouble() * TRUNCATED_EOF_COMPLETION_RATIO_THRESHOLD).toLong()
    }

    const val MAX_AUTO_SKIP_CHAIN=10

    /**
     * Computes the next candidate queue index when auto-skipping after all sources fail.
     * Critically, for [RepeatMode.SINGLE_LOOP] with `queueSize > 1`, advances to `(currentIndex + 1) % queueSize`
     * instead of restarting the unplayable track.
     */
    fun computeAutoSkipNextIndex(
        queueSize: Int,
        currentIndex: Int,
        mode: RepeatMode,
        queueNavigator: QueueNavigator
    ): Int? {
        if (queueSize <= 1 || currentIndex !in 0 until queueSize) return null
        return when (mode) {
            RepeatMode.SEQUENTIAL -> if (currentIndex + 1 < queueSize) currentIndex + 1 else null
            RepeatMode.LIST_LOOP, RepeatMode.SINGLE_LOOP -> (currentIndex + 1) % queueSize
            RepeatMode.SHUFFLE -> queueNavigator.peekNextIndexForAutoAdvance(queueSize, currentIndex, mode)
        }
    }

}
