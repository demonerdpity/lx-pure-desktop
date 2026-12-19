package com.lxpure.music.ui.karaoke

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxpure.music.core.karaoke.PitchTrack
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

internal enum class PitchHitQuality { PERFECT, GOOD, MISS, IDLE }

internal fun formatKaraokeScore(score: Float): String =
    String.format(Locale.US, "%,d", score.roundToInt().coerceAtLeast(0))

internal fun karaokeGradeColor(grade: String): Color = when (grade.trim().uppercase()) {
    "SSS" -> Color(0xFFFBBF24)
    "SS" -> Color(0xFFF9A8D4)
    "S" -> Color(0xFF38BDF8)
    "A" -> Color(0xFF34D399)
    else -> Color(0xFFE2E8F0)
}

@Composable
internal fun KaraokeGradeBadge(
    grade: String,
    modifier: Modifier = Modifier,
    large: Boolean = false,
) {
    val color = karaokeGradeColor(grade)
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.55f), shape)
            .padding(
                horizontal = if (large) 22.dp else 10.dp,
                vertical = if (large) 12.dp else 4.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = grade.ifBlank { "B" }.uppercase(),
            color = color,
            fontSize = if (large) 40.sp else 14.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = if (large) 2.sp else 1.sp,
        )
    }
}

/**
 * 全民K歌式横向滑动音高轨道画布。
 * 视口固定为 [positionMs - 1500, positionMs + 4500]，播放准线位于宽度 24% 处，
 * 纵轴随当前视口内参考音条自动缩放，并绘制实时演唱光标与拖尾。
 */
@Composable
internal fun KaraokePitchCanvas(
    pitchTrack: PitchTrack,
    positionMs: Long,
    currentSungMidi: Float?,
    recentSungTrail: List<Pair<Long, Float>>,
    hitQuality: PitchHitQuality,
    totalScore: Float,
    combo: Int,
    lastLineGrade: String?,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(22.dp)
    val gold = Color(0xFFFBBF24)
    val sky = Color(0xFF38BDF8)
    val missColor = Color(0xFFFB7185)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.26f))
            .border(1.dp, Color.White.copy(alpha = 0.12f), shape)
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas

            // 5 条极细五线谱辅助横线
            for (index in 0 until 5) {
                val y = h * (0.16f + 0.17f * index)
                drawLine(
                    color = Color.White.copy(alpha = 0.06f),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            val viewportStart = positionMs - 1_500L
            val viewportEnd = positionMs + 4_500L
            val visibleBars = pitchTrack.bars.filter {
                it.endMs > it.startMs && it.endMs >= viewportStart && it.startMs <= viewportEnd
            }
            val lowMidi: Float
            val highMidi: Float
            if (visibleBars.isEmpty()) {
                lowMidi = 52f
                highMidi = 76f
            } else {
                val minMidi = visibleBars.minOf { it.midi }
                val maxMidi = visibleBars.maxOf { it.midi }
                lowMidi = minMidi - 3f
                highMidi = max(maxMidi + 3f, lowMidi + 6f)
            }

            val topPad = 40.dp.toPx()
            val bottomPad = 18.dp.toPx()
            val usableHeight = (h - topPad - bottomPad).coerceAtLeast(1f)
            fun midiToY(midi: Float): Float {
                val fraction = ((midi - lowMidi) / (highMidi - lowMidi)).coerceIn(0f, 1f)
                return topPad + (1f - fraction) * usableHeight
            }

            fun timeToX(ms: Long): Float {
                val span = (viewportEnd - viewportStart).toFloat()
                val fraction = 0.24f + (ms - positionMs).toFloat() / span
                return fraction * w
            }

            clipRect {
                val barHeight = 9.dp.toPx()
                val barRadius = CornerRadius(barHeight / 2f, barHeight / 2f)
                for (bar in visibleBars) {
                    val x1 = timeToX(bar.startMs)
                    val x2 = timeToX(bar.endMs)
                    if (x2 < 0f || x1 > w) continue
                    val width = max(barHeight, x2 - x1)
                    val color = when {
                        bar.endMs <= positionMs -> gold
                        bar.startMs <= positionMs -> sky
                        else -> Color.White.copy(alpha = 0.28f)
                    }
                    val y = midiToY(bar.midi) - barHeight / 2f
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x1, y),
                        size = Size(width, barHeight),
                        cornerRadius = barRadius,
                    )
                }

                val playX = w * 0.24f
                val cursorColor = when (hitQuality) {
                    PitchHitQuality.PERFECT -> gold
                    PitchHitQuality.GOOD -> sky
                    PitchHitQuality.MISS -> missColor
                    PitchHitQuality.IDLE -> Color.White
                }

                if (recentSungTrail.size >= 2) {
                    val path = Path()
                    var started = false
                    for ((timeMs, midi) in recentSungTrail) {
                        val x = timeToX(timeMs)
                        val y = midiToY(midi)
                        if (started) path.lineTo(x, y) else {
                            path.moveTo(x, y)
                            started = true
                        }
                    }
                    if (started) {
                        drawPath(
                            path = path,
                            color = cursorColor.copy(alpha = 0.55f),
                            style = Stroke(
                                width = 2.5.dp.toPx(),
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round,
                            ),
                        )
                    }
                }

                if (currentSungMidi != null) {
                    val cursorY = midiToY(currentSungMidi)
                    drawCircle(
                        color = cursorColor.copy(alpha = 0.24f),
                        radius = 15.dp.toPx(),
                        center = Offset(playX, cursorY),
                    )
                    drawCircle(
                        color = cursorColor,
                        radius = 5.dp.toPx(),
                        center = Offset(playX, cursorY),
                    )
                    drawCircle(
                        color = Color.White,
                        radius = 2.dp.toPx(),
                        center = Offset(playX, cursorY),
                    )
                }

                // 播放准线：发光宽晕 + 清晰细线
                val headTop = 10.dp.toPx()
                val headBottom = h - 10.dp.toPx()
                drawLine(
                    color = Color.White.copy(alpha = 0.12f),
                    start = Offset(playX, headTop),
                    end = Offset(playX, headBottom),
                    strokeWidth = 9.dp.toPx(),
                    cap = StrokeCap.Round,
                )
                drawLine(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.70f),
                            Color.White.copy(alpha = 0.70f),
                            Color.Transparent,
                        ),
                        startY = headTop,
                        endY = headBottom,
                    ),
                    start = Offset(playX, headTop),
                    end = Offset(playX, headBottom),
                    strokeWidth = 1.5.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
        }

        Row(
            modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = formatKaraokeScore(totalScore),
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
            )
            if (combo >= 3) {
                val pillShape = RoundedCornerShape(50)
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(gold.copy(alpha = 0.16f))
                        .border(1.dp, gold.copy(alpha = 0.45f), pillShape)
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = "×$combo",
                        color = gold,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }

        lastLineGrade?.trim()?.takeIf { it.isNotEmpty() }?.let { grade ->
            KaraokeGradeBadge(
                grade = grade,
                modifier = Modifier.align(Alignment.TopEnd).padding(horizontal = 14.dp, vertical = 12.dp),
            )
        }
    }
}
