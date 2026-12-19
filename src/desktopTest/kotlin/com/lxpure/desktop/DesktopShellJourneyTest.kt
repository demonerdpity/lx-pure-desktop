package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lxpure.music.core.userapi.DesktopSourceLibrary
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.theme.LxPureTheme
import java.awt.Dimension
import java.awt.Insets
import java.awt.Rectangle
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import kotlin.test.*

class DesktopShellJourneyTest {
    @Test fun realShellKeepsEveryPageReachableWithoutStoppingLocalPlayback() {
        val directory=Files.createTempDirectory("lx-shell-visit")
        val proof=Files.createDirectories(Path.of("build/desktop-shell-journey"))
        try {
            val store=DesktopPlaybackStore(directory.resolve("profile"))
            val library=DesktopSourceLibrary(directory.resolve("sources"))
            DesktopSession(silent=true,store=store).use { session ->
                var seen:DesktopDestination?=null
                val scene=ImageComposeScene(1100,710,Density(1f)) {
                    LxPureTheme(ThemeMode.DARK) {
                        Column(Modifier.fillMaxSize()) {
                            DesktopTitleStrip(false,false,{},{},{},{})
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                DesktopApp(session,null,null,null,library,null,proofOnDestination={seen=it})
                            }
                        }
                    }
                }
                try {
                    var stamp=0L
                    fun draw() {repeat(4){stamp+=25_000_000L;scene.render(stamp).close()}}
                    fun tap(x:Float,y:Float) {
                        val at=Offset(x,y)
                        scene.sendPointerEvent(PointerEventType.Move,at)
                        scene.sendPointerEvent(PointerEventType.Press,at,button=PointerButton.Primary)
                        scene.sendPointerEvent(PointerEventType.Release,at,button=PointerButton.Primary)
                        draw()
                    }
                    fun proofFrame(page:DesktopDestination) {
                        stamp+=25_000_000L
                        scene.render(stamp).use {img ->
                            requireNotNull(img.encodeToData(EncodedImageFormat.PNG)).use {
                                check(it.bytes.size>10_000)
                                Files.write(proof.resolve(page.name+".png"),it.bytes)
                            }
                        }
                    }
                    draw()
                    assertEquals(DesktopDestination.Library,seen)
                    runBlocking {
                        session.open(listOf(Path.of("build/native/24-bit-fixture.flac")))
                        assertTrue(session.state.value.isPlaying,session.notice.value)
                        withTimeout(4500){while(session.progress.value.positionMs<320)delay(35)}
                    }
                    proofFrame(DesktopDestination.Library)
                    listOf(
                        144f to DesktopDestination.Discover,187f to DesktopDestination.Search,
                        637f to DesktopDestination.Sources,680f to DesktopDestination.Settings,
                        101f to DesktopDestination.Library
                    ).forEach { (y,expected) ->
                        tap(110f,y)
                        assertEquals(expected,seen)
                        assertTrue(session.state.value.isPlaying)
                        proofFrame(expected)
                    }
                } finally {scene.close()}
            }
        } finally {directory.toFile().deleteRecursively()}
    }

    @Test fun maximizedWorkAreaRespectsTaskbarAndNegativeMonitorCoordinates() {
        val monitor=Rectangle(-1920,40,1920,1040)
        assertEquals(Rectangle(-1920,40,1920,996),desktopWorkArea(monitor,Insets(0,0,44,0)))
        assertEquals(Rectangle(-1850,50,1846,1010),desktopWorkArea(monitor,Insets(10,70,20,4)))
    }

    @Test fun resizingKeepsTheOppositeEdgeAndMinimumDimensions() {
        val initial=Rectangle(150,80,980,660)
        val minimum=Dimension(425,440)
        assertEquals(Rectangle(705,300,425,440),resizedDesktopBounds(initial,minimum,DesktopResizeEdge.TopLeft,900,900))
        assertEquals(Rectangle(150,80,1040,700),resizedDesktopBounds(initial,minimum,DesktopResizeEdge.BottomRight,60,40))
        assertEquals(Rectangle(50,80,1080,660),resizedDesktopBounds(initial,minimum,DesktopResizeEdge.Left,-100,20))
    }
}
