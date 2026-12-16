package com.lxpure.desktop

import com.lxpure.music.ui.components.DesktopArtworkCache
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*

class DesktopArtworkTest {
    @Test fun decodesAndDownsamplesOnlySmallImagesInMemory() {
        val fixture=BufferedImage(1000,640,BufferedImage.TYPE_INT_RGB)
        fixture.createGraphics().let { canvas ->
            try {canvas.color=Color(0x38bdf8);canvas.fillRect(0,0,1000,640)}
            finally {canvas.dispose()}
        }
        val bytes=ByteArrayOutputStream().also {ImageIO.write(fixture,"png",it)}.toByteArray()
        val decoded=assertNotNull(DesktopArtworkCache.decodeThumbnail(bytes,144))
        assertTrue(decoded.width<=144 && decoded.height<=144)
        assertNull(DesktopArtworkCache.decodeThumbnail(ByteArray(2_000_001),144))
        assertNull(DesktopArtworkCache.decodeThumbnail("not-an-encoded-cloud-art-image".toByteArray(),144))
    }
}
