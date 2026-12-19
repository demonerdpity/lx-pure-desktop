package com.lxpure.music.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import com.lxpure.music.core.player.AmbientPalette
import kotlin.math.abs
import kotlin.math.max

private const val HUE_BUCKETS = 12
private const val HUE_BUCKET_WIDTH = 360f / HUE_BUCKETS
private const val SAMPLE_GRID = 24

private data class Hsl(val hue: Float, val saturation: Float, val lightness: Float)

private class HueAccumulator {
    var weight = 0f
    var red = 0f
    var green = 0f
    var blue = 0f

    fun add(r: Float, g: Float, b: Float, w: Float) {
        weight += w
        red += r * w
        green += g * w
        blue += b * w
    }

    fun averageHsl(): Hsl {
        if (weight <= 0f) return Hsl(0f, 0f, 0f)
        return rgbToHsl(red / weight, green / weight, blue / weight)
    }
}

/**
 * Builds a deep, coherent album palette from pixels sampled on a ≤24×24 grid.
 * Vibrant mid-bright pixels dominate; near-black, near-white and monochrome art
 * gracefully falls back to a soft slate-blue palette.
 */
internal fun extractAmbientPalette(bitmap: ImageBitmap): AmbientPalette {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return fallbackAmbientPalette()
    val pixels = IntArray(width * height)
    runCatching { bitmap.readPixels(pixels) }.getOrElse { return fallbackAmbientPalette() }

    val buckets = Array(HUE_BUCKETS) { HueAccumulator() }
    val accentBuckets = Array(HUE_BUCKETS) { HueAccumulator() }
    var sampledPixels = 0
    var coloredPixels = 0
    val stepX = max(1, width / SAMPLE_GRID)
    val stepY = max(1, height / SAMPLE_GRID)

    for (y in 0 until height step stepY) {
        val row = y * width
        for (x in 0 until width step stepX) {
            val argb = pixels[row + x]
            if ((argb ushr 24) < 16) continue
            sampledPixels++
            val r = ((argb shr 16) and 0xFF) / 255f
            val g = ((argb shr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            val hsl = rgbToHsl(r, g, b)
            if (hsl.lightness < 0.08f || hsl.lightness > 0.92f || hsl.saturation < 0.14f) continue
            coloredPixels++

            val index = ((hsl.hue / HUE_BUCKET_WIDTH).toInt()).coerceIn(0, HUE_BUCKETS - 1)
            val midBrightness = (1f - abs(hsl.lightness - 0.48f) * 1.8f).coerceIn(0.2f, 1f)
            buckets[index].add(r, g, b, hsl.saturation * midBrightness)

            if (hsl.lightness in 0.32f..0.86f) {
                accentBuckets[index].add(r, g, b, hsl.saturation * (0.35f + hsl.lightness))
            }
        }
    }

    if (sampledPixels == 0) return fallbackAmbientPalette()
    if (coloredPixels < max(3, sampledPixels / 30)) return fallbackAmbientPalette()

    val primaryIndex = buckets.indices.maxByOrNull { buckets[it].weight } ?: return fallbackAmbientPalette()
    val primaryBucket = buckets[primaryIndex]
    if (primaryBucket.weight <= 1e-5f) return fallbackAmbientPalette()
    val primaryHsl = primaryBucket.averageHsl()
    val primary = hslToColor(
        hue = primaryHsl.hue,
        saturation = primaryHsl.saturation.coerceIn(0.38f, 0.72f),
        lightness = primaryHsl.lightness.coerceIn(0.24f, 0.42f)
    )

    val secondaryIndex = buckets.indices
        .filter { it != primaryIndex && buckets[it].weight > 1e-5f }
        .filter { hueDistance(buckets[it].averageHsl().hue, primaryHsl.hue) >= 35f }
        .maxByOrNull { buckets[it].weight }
    val secondary = if (secondaryIndex != null) {
        val hsl = buckets[secondaryIndex].averageHsl()
        hslToColor(
            hue = hsl.hue,
            saturation = hsl.saturation.coerceIn(0.30f, 0.64f),
            lightness = hsl.lightness.coerceIn(0.20f, 0.36f)
        )
    } else {
        hslToColor(
            hue = (primaryHsl.hue + 35f) % 360f,
            saturation = (primaryHsl.saturation * 0.9f).coerceIn(0.30f, 0.64f),
            lightness = (primaryHsl.lightness - 0.05f).coerceIn(0.20f, 0.36f)
        )
    }

    val accentIndex = accentBuckets.indices
        .filter { accentBuckets[it].weight > 1e-5f }
        .maxByOrNull { accentBuckets[it].weight }
    val accent = if (accentIndex != null) {
        val hsl = accentBuckets[accentIndex].averageHsl()
        hslToColor(
            hue = hsl.hue,
            saturation = hsl.saturation.coerceIn(0.55f, 0.85f),
            lightness = hsl.lightness.coerceIn(0.50f, 0.68f)
        )
    } else {
        hslToColor(
            hue = (primaryHsl.hue + 155f) % 360f,
            saturation = primaryHsl.saturation.coerceIn(0.55f, 0.85f),
            lightness = 0.58f
        )
    }

    return AmbientPalette(primary = primary, secondary = secondary, accent = accent)
}

private fun fallbackAmbientPalette(): AmbientPalette = AmbientPalette(
    primary = hslToColor(214f, 0.30f, 0.28f),
    secondary = hslToColor(198f, 0.24f, 0.22f),
    accent = hslToColor(202f, 0.52f, 0.58f)
)

private fun hueDistance(a: Float, b: Float): Float {
    val diff = abs(a - b) % 360f
    return if (diff > 180f) 360f - diff else diff
}

private fun rgbToHsl(r: Float, g: Float, b: Float): Hsl {
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    val lightness = (max + min) / 2f
    val delta = max - min
    if (delta <= 1e-5f) return Hsl(0f, 0f, lightness)
    val saturation = if (lightness > 0.5f) delta / (2f - max - min) else delta / (max + min)
    val hue = when (max) {
        r -> 60f * (((g - b) / delta) % 6f)
        g -> 60f * (((b - r) / delta) + 2f)
        else -> 60f * (((r - g) / delta) + 4f)
    }
    return Hsl((hue + 360f) % 360f, saturation.coerceIn(0f, 1f), lightness.coerceIn(0f, 1f))
}

private fun hslToColor(hue: Float, saturation: Float, lightness: Float): Color {
    val chroma = (1f - abs(2f * lightness - 1f)) * saturation
    val sector = ((hue % 360f) + 360f) % 360f / 60f
    val x = chroma * (1f - abs(sector % 2f - 1f))
    val (r, g, b) = when (sector.toInt()) {
        0 -> Triple(chroma, x, 0f)
        1 -> Triple(x, chroma, 0f)
        2 -> Triple(0f, chroma, x)
        3 -> Triple(0f, x, chroma)
        4 -> Triple(x, 0f, chroma)
        else -> Triple(chroma, 0f, x)
    }
    val match = lightness - chroma / 2f
    return Color(
        red = (r + match).coerceIn(0f, 1f),
        green = (g + match).coerceIn(0f, 1f),
        blue = (b + match).coerceIn(0f, 1f),
        alpha = 1f
    )
}
