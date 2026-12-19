package com.lxpure.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.BasicStroke
import java.awt.GradientPaint
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.Shape
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.awt.Color as AwtColor

/**
 * Single source of truth for the app icon: AWT tray icon and Compose window / title bar painter.
 * Drawn with Java2D in a 64×64 design space so every size stays crisp.
 */
internal object DesktopAppIcon {
    fun createAwtImage(size: Int = 64): BufferedImage {
        val side = size.coerceAtLeast(16)
        val image = BufferedImage(side, side, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.scale(side / 64.0, side / 64.0)

            val rounded = RoundRectangle2D.Float(0f, 0f, 64f, 64f, 30f, 30f)
            g.paint = GradientPaint(0f, 0f, AwtColor(0x38, 0xBD, 0xF8), 64f, 64f, AwtColor(0x02, 0x84, 0xC7))
            g.fill(rounded)

            // Soft top gloss.
            g.paint = GradientPaint(0f, 0f, AwtColor(255, 255, 255, 40), 0f, 32f, AwtColor(255, 255, 255, 0))
            g.fill(rounded)

            // Delicate inner highlight stroke.
            g.stroke = BasicStroke(1.4f)
            g.color = AwtColor(255, 255, 255, 72)
            g.draw(RoundRectangle2D.Float(1.1f, 1.1f, 61.8f, 61.8f, 27.8f, 27.8f))

            // Crisp white modern beamed note with a faint drop shadow.
            val shadow = g.create() as Graphics2D
            try {
                shadow.translate(0.0, 0.9)
                shadow.color = AwtColor(0, 0, 0, 42)
                drawNote(shadow)
            } finally {
                shadow.dispose()
            }
            g.color = AwtColor.WHITE
            drawNote(g)
        } finally {
            g.dispose()
        }
        return image
    }

    @Composable
    fun rememberPainter(): Painter = remember {
        BitmapPainter(createAwtImage(64).toComposeImageBitmap())
    }

    private fun drawNote(g: Graphics2D) {
        val beam = Path2D.Float().apply {
            moveTo(27.4f, 20.8f)
            lineTo(46.8f, 17.0f)
            lineTo(46.8f, 23.2f)
            lineTo(27.4f, 27.0f)
            closePath()
        }
        g.fill(beam)
        g.fill(RoundRectangle2D.Float(27.0f, 22.6f, 3.6f, 20.8f, 2.4f, 2.4f))
        g.fill(RoundRectangle2D.Float(42.4f, 18.8f, 3.6f, 20.8f, 2.4f, 2.4f))
        g.fill(rotatedEllipse(23.8f, 43.2f, 6.2f, 4.5f, -20f))
        g.fill(rotatedEllipse(39.2f, 39.2f, 6.2f, 4.5f, -20f))
    }

    private fun rotatedEllipse(cx: Float, cy: Float, rx: Float, ry: Float, degrees: Float): Shape {
        val ellipse = Ellipse2D.Float(cx - rx, cy - ry, rx * 2f, ry * 2f)
        return AffineTransform.getRotateInstance(
            Math.toRadians(degrees.toDouble()),
            cx.toDouble(),
            cy.toDouble()
        ).createTransformedShape(ellipse)
    }
}
