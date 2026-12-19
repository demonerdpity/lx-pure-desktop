package com.lxpure.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.BasicStroke
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.Line2D
import java.awt.geom.Point2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.Color as AwtColor

/**
 * Single source of truth for the app icon: AWT tray icon and Compose window / title bar painter.
 * Symmetric 3D-folded geometric capsule M on matte obsidian squircle with a crisp blue accent leg.
 */
internal object DesktopAppIcon {
    private const val SIZE = 1024f
    private const val CORNER_ARC = 491.52f // squircle, corner radius 24%
    private const val STROKE_W = 148f

    private fun capsule(x1: Float, y1: Float, x2: Float, y2: Float): Shape =
        BasicStroke(STROKE_W, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            .createStrokedShape(Line2D.Float(x1, y1, x2, y2))

    fun createAwtImage(size: Int = 64): BufferedImage {
        val side = size.coerceAtLeast(16)
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.scale(side / SIZE.toDouble(), side / SIZE.toDouble())

            val rounded = RoundRectangle2D.Float(0f, 0f, SIZE, SIZE, CORNER_ARC, CORNER_ARC)

            // 1. Clean matte obsidian-black squircle backdrop.
            g.paint = LinearGradientPaint(
                Point2D.Float(0f, 0f),
                Point2D.Float(0f, SIZE),
                floatArrayOf(0f, 1f),
                arrayOf(AwtColor(0x1C, 0x1E, 0x24), AwtColor(0x0D, 0x0E, 0x12))
            )
            g.fill(rounded)

            // 2. Symmetric 4-segment folded geometric capsule M.
            val ax = 216f; val ay = 696f // bottom-left
            val bx = 324f; val by = 332f // top-left peak
            val cx = 512f; val cy = 656f // center valley
            val dx = 700f; val dy = 332f // top-right peak
            val ex = 808f; val ey = 696f // bottom-right

            val seg1 = capsule(ax, ay, bx, by)
            val seg2 = capsule(bx, by, cx, cy)
            val seg3 = capsule(cx, cy, dx, dy)
            val seg4 = capsule(dx, dy, ex, ey)

            // Inner-left shaded fold (B -> C).
            g.paint = LinearGradientPaint(
                Point2D.Float(bx, by),
                Point2D.Float(cx, cy),
                floatArrayOf(0f, 0.35f, 0.78f, 1f),
                arrayOf(
                    AwtColor(0x8E, 0x97, 0xA8),
                    AwtColor(0xB8, 0xC1, 0xD1),
                    AwtColor(0xE6, 0xEB, 0xF2),
                    AwtColor(0xF6, 0xF8, 0xFC)
                )
            )
            g.fill(seg2)

            // Subtle crease shadow cast by seg1 onto seg2 at peak B.
            val s1 = g.create() as Graphics2D
            try {
                s1.clip(seg2)
                s1.paint = RadialGradientPaint(
                    Point2D.Float(bx + 18f, by + 26f),
                    135f,
                    floatArrayOf(0f, 1f),
                    arrayOf(AwtColor(0x0B, 0x0D, 0x12, 115), AwtColor(0x0B, 0x0D, 0x12, 0))
                )
                s1.fill(seg2)
            } finally {
                s1.dispose()
            }

            // Left outer crisp white leg (A -> B).
            g.paint = LinearGradientPaint(
                Point2D.Float(ax, ay),
                Point2D.Float(bx, by),
                floatArrayOf(0f, 1f),
                arrayOf(AwtColor(0xEC, 0xF0, 0xF6), AwtColor.WHITE)
            )
            g.fill(seg1)

            // Inner-right leg (C -> D).
            g.paint = LinearGradientPaint(
                Point2D.Float(cx, cy),
                Point2D.Float(dx, dy),
                floatArrayOf(0f, 0.32f, 1f),
                arrayOf(AwtColor(0xD8, 0xDF, 0xEB), AwtColor(0xF3, 0xF6, 0xFA), AwtColor.WHITE)
            )
            g.fill(seg3)

            // Subtle fold shadow cast by seg4 onto seg3 near right peak D.
            val s3 = g.create() as Graphics2D
            try {
                s3.clip(seg3)
                s3.paint = RadialGradientPaint(
                    Point2D.Float(dx - 8f, dy + 22f),
                    140f,
                    floatArrayOf(0f, 1f),
                    arrayOf(AwtColor(0x0B, 0x12, 0x26, 100), AwtColor(0x0B, 0x12, 0x26, 0))
                )
                s3.fill(seg3)
            } finally {
                s3.dispose()
            }

            // Right outer vivid sky-cobalt blue accent leg (D -> E).
            g.paint = LinearGradientPaint(
                Point2D.Float(dx, dy),
                Point2D.Float(ex, ey),
                floatArrayOf(0f, 0.55f, 1f),
                arrayOf(AwtColor(0x60, 0xA5, 0xFA), AwtColor(0x3B, 0x82, 0xF6), AwtColor(0x25, 0x63, 0xEB))
            )
            g.fill(seg4)

            // Hairline highlight along the edge (1 physical pixel at every icon size).
            val unit = SIZE / side
            g.stroke = BasicStroke(unit)
            g.color = AwtColor(255, 255, 255, 34)
            g.draw(
                RoundRectangle2D.Float(
                    unit / 2f,
                    unit / 2f,
                    SIZE - unit,
                    SIZE - unit,
                    CORNER_ARC - unit,
                    CORNER_ARC - unit
                )
            )
        } finally {
            g.dispose()
        }
        return image
    }

    @Composable
    fun rememberPainter(): Painter = remember {
        BitmapPainter(createAwtImage(64).toComposeImageBitmap())
    }
}
