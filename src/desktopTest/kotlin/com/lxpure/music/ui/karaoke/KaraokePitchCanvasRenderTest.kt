package com.lxpure.music.ui.karaoke

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.lxpure.music.core.karaoke.PitchBar
import com.lxpure.music.core.karaoke.PitchTrack
import org.jetbrains.skia.Bitmap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private class RenderedFrame(val width: Int, val height: Int, val argb: IntArray) {
    fun red(x: Int, y: Int): Int = (argb[y * width + x] shr 16) and 0xFF

    fun maxRed(x0: Int, x1: Int, y0: Int, y1: Int): Int {
        var result = 0
        for (y in y0.coerceAtLeast(0)..y1.coerceAtMost(height - 1)) {
            for (x in x0.coerceAtLeast(0)..x1.coerceAtMost(width - 1)) {
                val r = red(x, y)
                if (r > result) result = r
            }
        }
        return result
    }

    fun rowMaxRed(y: Int, x0: Int, x1: Int): Int = maxRed(x0, x1, y, y)

    fun region(x0: Int, x1: Int, y0: Int, y1: Int): IntArray {
        val out = IntArray((x1 - x0 + 1) * (y1 - y0 + 1))
        var i = 0
        for (y in y0..y1) {
            for (x in x0..x1) out[i++] = argb[y * width + x]
        }
        return out
    }
}

private class CanvasScene(
    private val width: Int,
    private val height: Int,
    initialDensity: Density = Density(1f, 1f),
) : AutoCloseable {
    val track = mutableStateOf(PitchTrack())
    val positionMs = mutableStateOf(0L)
    val sungMidi = mutableStateOf<Float?>(null)
    val density = mutableStateOf(initialDensity)
    private var frameTimeNs = 0L

    private val scene = ImageComposeScene(width = width, height = height, density = initialDensity) {
        CompositionLocalProvider(LocalDensity provides density.value) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                KaraokePitchCanvas(
                    pitchTrack = track.value,
                    positionMs = positionMs.value,
                    currentSungMidi = sungMidi.value,
                    recentSungTrail = emptyList(),
                    hitQuality = PitchHitQuality.IDLE,
                    totalScore = 0f,
                    combo = 0,
                    lastLineGrade = null,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    fun renderFrame(): RenderedFrame {
        Snapshot.sendApplyNotifications()
        frameTimeNs += 16_000_000L
        val image = scene.render(frameTimeNs)
        try {
            val bitmap = Bitmap().apply { allocN32Pixels(image.width, image.height) }
            try {
                check(image.readPixels(bitmap))
                val pixels = IntArray(bitmap.width * bitmap.height)
                for (y in 0 until bitmap.height) {
                    for (x in 0 until bitmap.width) {
                        pixels[y * bitmap.width + x] = bitmap.getColor(x, y)
                    }
                }
                return RenderedFrame(bitmap.width, bitmap.height, pixels)
            } finally {
                bitmap.close()
            }
        } finally {
            image.close()
        }
    }

    override fun close() {
        scene.close()
    }
}

private data class InkCluster(val startRow: Int, val endRow: Int, val centerY: Float)

private val CALIBRATION_TRACK = PitchTrack(
    bars = listOf(
        PitchBar(0L, 800L, 60f),
        PitchBar(1000L, 1800L, 61f),
        PitchBar(2000L, 2800L, 72f),
    )
)

private fun labelInkClusters(frame: RenderedFrame): List<InkCluster> {
    // The first 36 px never contain the guide line; skip the top score overlay.
    val rows = (52 until frame.height).map { y -> y to frame.rowMaxRed(y, 8, 36).takeIf { it > 80 } }
    val clusters = ArrayList<InkCluster>()
    var start = -1
    var last = -1
    fun flush() {
        if (start >= 0) clusters += InkCluster(start, last, (start + last) * 0.5f)
    }
    for ((y, value) in rows) {
        if (value != null) {
            if (start < 0) start = y
            last = y
        } else {
            flush()
            start = -1
        }
    }
    flush()
    return clusters
}

private fun guideLineClusters(frame: RenderedFrame): List<InkCluster> {
    val x0 = floor(frame.width * 0.80f).toInt()
    val x1 = floor(frame.width * 0.88f).toInt()
    val clusters = ArrayList<InkCluster>()
    var start = -1
    var last = -1
    fun flush() {
        if (start >= 0) clusters += InkCluster(start, last, (start + last) * 0.5f)
    }
    for (y in 40 until frame.height) {
        if (frame.rowMaxRed(y, x0, x1) > 2) {
            if (start < 0) start = y
            last = y
        } else {
            flush()
            start = -1
        }
    }
    flush()
    return clusters
}

private fun guideLineStart(frame: RenderedFrame, guideRows: InkCluster): Int {
    // Find the longest non-black horizontal run across the guide-line rows.
    val columns = (0 until frame.width).map { x ->
        x to (guideRows.startRow..guideRows.endRow).any { y -> frame.red(x, y) > 2 }
    }
    var bestStart = -1
    var bestLength = 0
    var runStart = -1
    for ((x, lit) in columns) {
        if (lit) {
            if (runStart < 0) runStart = x
        } else if (runStart >= 0) {
            val length = x - runStart
            if (length > bestLength) {
                bestLength = length
                bestStart = runStart
            }
            runStart = -1
        }
    }
    if (runStart >= 0) {
        val length = frame.width - runStart
        if (length > bestLength) {
            bestStart = runStart
            bestLength = length
        }
    }
    return bestStart
}

class KaraokePitchCanvasRenderTest {
    @Test
    fun consecutiveFramesUpdateTargetLabelYGuideAndClearOnSeekOrEmptyBars() {
        CanvasScene(480, 220).use { scene ->
            scene.track.value = CALIBRATION_TRACK
            val first = scene.renderFrame()

            // Labels are drawn after DstIn: leftmost glyph columns keep full text alpha (~158).
            assertTrue(first.maxRed(8, 13, 45, 209) >= 140, "labels must not be faded by the edge mask")

            val firstLabels = labelInkClusters(first)
            val firstGuides = guideLineClusters(first)
            assertEquals(2, firstLabels.size, "expected two rendered labels")
            assertEquals(2, firstGuides.size, "only selected semitone guide lines should be drawn")
            for (i in firstLabels.indices) {
                assertTrue(
                    abs(firstLabels[i].centerY - firstGuides[i].centerY) <= 1.5f,
                    "guide ${firstGuides[i].centerY} must share label y ${firstLabels[i].centerY}",
                )
            }
            val firstBottomLabel = firstLabels.last()
            val firstBottomGuide = firstGuides.last()

            // Consecutive frame: target moves to C#4, so label name and y both change.
            scene.positionMs.value = 1_100L
            val second = scene.renderFrame()
            assertTrue(second.maxRed(8, 13, 45, 209) >= 140, "labels still unfaded on second frame")
            val secondGuides = guideLineClusters(second)
            assertEquals(2, secondGuides.size)
            assertTrue(
                abs(secondGuides.last().centerY - firstBottomGuide.centerY) > 5f,
                "target y change must invalidate the draw",
            )
            assertTrue(
                !first.region(0, 60, 40, 209).contentEquals(second.region(0, 60, 40, 209)),
                "gutter pixels must change when the target note name changes",
            )
            val secondLabels = labelInkClusters(second)
            assertEquals(2, secondLabels.size)
            for (i in secondLabels.indices) {
                assertTrue(
                    abs(secondLabels[i].centerY - secondGuides[i].centerY) <= 1.5f,
                    "moved guide must stay aligned with moved label",
                )
            }

            // Seek backwards: the previous target label and guide row are restored.
            scene.positionMs.value = 0L
            val third = scene.renderFrame()
            val thirdGuides = guideLineClusters(third)
            assertEquals(2, thirdGuides.size)
            assertTrue(abs(thirdGuides.last().centerY - firstBottomGuide.centerY) <= 0.5f)
            assertTrue(third.region(0, 60, 40, 209).contentEquals(first.region(0, 60, 40, 209)))

            // Clear bars: no labels, no guide lines, no stale gutter pixels.
            scene.track.value = PitchTrack(bars = emptyList())
            val cleared = scene.renderFrame()
            assertEquals(0, cleared.maxRed(0, 100, 45, 209), "stale labels must be cleared with empty bars")
            assertEquals(0, cleared.maxRed(180, 460, 45, 209), "no guide lines when there are no labels")

            // Bars restored: the same frame content is redrawn.
            scene.track.value = CALIBRATION_TRACK
            val restored = scene.renderFrame()
            assertEquals(2, guideLineClusters(restored).size)
            assertTrue(restored.region(0, 60, 40, 209).contentEquals(first.region(0, 60, 40, 209)))

            // Seek to a viewport with no bars: gutter stays (whole-song width) but labels/guides clear.
            scene.positionMs.value = 9_000L
            val emptyViewport = scene.renderFrame()
            assertEquals(0, emptyViewport.maxRed(0, 100, 45, 209), "stale labels must clear on seek to empty viewport")
            assertEquals(0, emptyViewport.maxRed(180, 460, 45, 209), "no guide lines for invisible bars")
        }
    }

    @Test
    fun fontScaleChangeInvalidatesLabelCacheGutterAndLayout() {
        CanvasScene(480, 220, Density(1f, 1f)).use { scene ->
            scene.track.value = CALIBRATION_TRACK
            val normal = scene.renderFrame()
            val normalLabels = labelInkClusters(normal)
            val normalGuides = guideLineClusters(normal)
            assertEquals(2, normalLabels.size)
            assertEquals(2, normalGuides.size)
            val normalGutterStart = guideLineStart(normal, normalGuides.first())
            assertTrue(normalGutterStart > 0)
            val normalInkHeight = normalLabels.maxOf { it.endRow - it.startRow + 1 }

            scene.density.value = Density(1f, 1.6f)
            val scaled = scene.renderFrame()
            assertTrue(scaled.maxRed(8, 13, 45, 209) >= 140, "scaled labels must still render after the mask")
            val scaledLabels = labelInkClusters(scaled)
            val scaledGuides = guideLineClusters(scaled)
            assertEquals(2, scaledLabels.size, "scaled labels must be re-measured and selected")
            assertEquals(2, scaledGuides.size)
            val scaledInkHeight = scaledLabels.maxOf { it.endRow - it.startRow + 1 }
            assertTrue(
                scaledInkHeight > normalInkHeight + 2,
                "fontScale must invalidate cached TextLayoutResult (normal=$normalInkHeight scaled=$scaledInkHeight)",
            )
            for (i in scaledLabels.indices) {
                assertTrue(abs(scaledLabels[i].centerY - scaledGuides[i].centerY) <= 1.5f)
            }
            val scaledGutterStart = guideLineStart(scaled, scaledGuides.first())
            assertTrue(
                scaledGutterStart > normalGutterStart + 5,
                "fontScale must widen the cached gutter (normal=$normalGutterStart scaled=$scaledGutterStart)",
            )
        }
    }

    @Test
    fun narrowAndWideWindowsShareFixedGutterAndScalePlotContent() {
        CanvasScene(300, 220).use { narrowScene ->
            CanvasScene(520, 220).use { wideScene ->
                narrowScene.track.value = CALIBRATION_TRACK
                wideScene.track.value = CALIBRATION_TRACK
                val narrow = narrowScene.renderFrame()
                val wide = wideScene.renderFrame()

                for ((name, frame) in listOf("narrow" to narrow, "wide" to wide)) {
                    assertTrue(frame.maxRed(8, 13, 45, 209) >= 140, "$name labels must render unfaded")
                    val labels = labelInkClusters(frame)
                    val guides = guideLineClusters(frame)
                    assertEquals(2, labels.size, "$name should show two labels")
                    assertEquals(2, guides.size, "$name should show two guides")
                    for (i in labels.indices) {
                        assertTrue(
                            abs(labels[i].centerY - guides[i].centerY) <= 1.5f,
                            "$name guide must align with label",
                        )
                    }
                }

                val narrowGutter = guideLineStart(narrow, guideLineClusters(narrow).first())
                val wideGutter = guideLineStart(wide, guideLineClusters(wide).first())
                assertTrue(narrowGutter > 0 && wideGutter > 0)
                assertTrue(
                    abs(narrowGutter - wideGutter) <= 2,
                    "gutter must stay fixed to whole-song label width (narrow=$narrowGutter wide=$wideGutter)",
                )

                // Active C4 capsule (white) at the target pitch row scales with plot width.
                val row = floor(labelInkClusters(narrow).last().centerY).toInt()
                val narrowBar = brightRun(narrow, row, narrowGutter)
                val wideBar = brightRun(wide, row, wideGutter)
                val narrowWidth = narrowBar.last - narrowBar.first + 1
                val wideWidth = wideBar.last - wideBar.first + 1
                assertTrue(
                    wideWidth > narrowWidth + 15,
                    "bar/playhead geometry must use shared plot width (narrow=$narrowWidth wide=$wideWidth)",
                )
                assertTrue(wideBar.first > narrowBar.first + 20, "playhead x must move with plot width")
            }
        }
    }

    private fun brightRun(frame: RenderedFrame, row: Int, fromX: Int): IntRange {
        var first = -1
        var last = -1
        for (x in fromX until frame.width) {
            if (frame.red(x, row) >= 200) {
                if (first < 0) first = x
                last = x
            }
        }
        check(first >= 0 && last >= first) { "no bright bar pixels on row $row" }
        return first..last
    }
}
