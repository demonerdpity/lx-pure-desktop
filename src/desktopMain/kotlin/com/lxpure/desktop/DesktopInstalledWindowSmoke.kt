package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.theme.LxPureTheme
import com.sun.jna.Platform
import java.awt.Dimension
import java.awt.Frame
import java.awt.Rectangle
import java.awt.Robot
import java.awt.event.InputEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.system.exitProcess
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Verifies an actual packaged AWT/Compose top-level window on a disposable Windows runner. */
internal fun verifyInstalledDesktopWindow(output:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    val stage=AtomicReference("loading Compose")
    Files.writeString(output,"START "+stage.get())
    // jpackage is a GUI process. Normal Compose exit is used rather than relying on
    // automatic AWT shutdown after a test window is disposed. A stalled proof still fails.
    Thread({
        Thread.sleep(44_000)
        Files.writeString(output,"FAIL installed window: watchdog during "+stage.get())
        exitProcess(71)
    },"lx-preview-window-proof-watchdog").apply {isDaemon=true;start()}
    application {
        val state=rememberWindowState(width=520.dp,height=440.dp)
        val placement=remember {DesktopWindowPlacement()}
        Window(onCloseRequest={
            Files.writeString(output,"FAIL installed window: closed unexpectedly during "+stage.get())
            exitApplication()
        },title="LX synthetic preview",state=state,undecorated=true) {
            val frame=window as Frame
            SideEffect {frame.minimumSize=Dimension(425,440)}
            LxPureTheme(ThemeMode.DARK) {
                Box(Modifier.fillMaxSize()) {
                    Column {DesktopTitleBar(state,placement,false,{},{exitApplication()})}
                    DesktopResizeOverlay(placement)
                }
            }
            LaunchedEffect(frame) {
                fun phase(next:String) {stage.set(next);Files.writeString(output,"TEST "+next)}
                try {
                    phase("awaiting visible frame")
                    withTimeout(8000){while(!frame.isShowing || frame.width<=0)delay(30)}
                    check(frame.isUndecorated && frame.isResizable) {"Windows still shows the legacy frame."}
                    frame.toFront()
                    delay(300)
                    val monitor=desktopMonitorWorkArea(frame)
                    val robot=Robot().apply { autoDelay=35 }
                    suspend fun drag(fromX:Int,fromY:Int,dx:Int,dy:Int) {
                        withContext(Dispatchers.IO) {
                            robot.mouseMove(fromX,fromY)
                            robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                            try {
                                for(i in 1..10) robot.mouseMove(fromX+dx*i/10,fromY+dy*i/10)
                            } finally {robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)}
                            robot.waitForIdle()
                        }
                    }
                    phase("moving actual Windows title by mouse without resizing")
                    val before=Rectangle(frame.bounds)
                    drag(before.x+before.width/3,before.y+25,if(before.x+before.width+65<monitor.maxX)65 else -65,38)
                    withTimeout(4500){while(frame.location==before.location)delay(30)}
                    check(frame.size==before.size) {"Dragging the title resized the window."}
                    phase("resizing actual Windows corner by mouse without moving top-left")
                    val resizedCandidate=Rectangle(frame.bounds)
                    phase("repeating short title drags without changing window size or maximizing")
                    repeat(4) { index ->
                        val starting=Rectangle(frame.bounds)
                        val direction=if(index % 2==0) -1 else 1
                        drag(starting.x+starting.width/3,starting.y+22,direction*12,0)
                        withTimeout(2500){while(frame.location==starting.location)delay(25)}
                        check(!placement.maximized && frame.size==resizedCandidate.size) {"A short drag changed window size or maximized."}
                    }
                    phase("single mouse double-click maximizes, a separate double-click restores")
                    val beforeDoubleClick=Rectangle(frame.bounds)
                    suspend fun doubleClick(bounds:Rectangle) = withContext(Dispatchers.IO) {
                        val mouse=Robot()
                        mouse.mouseMove(bounds.x+bounds.width/3,bounds.y+22)
                        repeat(2) {
                            mouse.mousePress(InputEvent.BUTTON1_DOWN_MASK)
                            Thread.sleep(35)
                            mouse.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
                            Thread.sleep(75)
                        }
                        mouse.waitForIdle()
                    }
                    doubleClick(beforeDoubleClick)
                    withTimeout(4000){while(!placement.maximized)delay(25)}
                    delay(600)
                    doubleClick(frame.bounds)
                    withTimeout(4000){while(placement.maximized || frame.bounds!=beforeDoubleClick)delay(25)}
                    phase("resizing actual Windows corner by mouse without moving top-left")
                    val beforeResize=Rectangle(frame.bounds)
                    val shrinkX=if(beforeResize.maxX+48>monitor.maxX) -44 else 44
                    val shrinkY=if(beforeResize.maxY+34>monitor.maxY) -32 else 32
                    drag(beforeResize.x+beforeResize.width-3,beforeResize.y+beforeResize.height-3,shrinkX,shrinkY)
                    withTimeout(4500){while(frame.size==beforeResize.size)delay(30)}
                    check(frame.location==beforeResize.location) {"Resizing the bottom-right corner moved the title."}
                    phase("maximizing into the actual Windows work area")
                    val normal=Rectangle(frame.bounds)
                    val workArea=desktopMonitorWorkArea(frame)
                    check(normal!=workArea) {"Fixture window unexpectedly covers the entire work area."}
                    placement.toggle(frame)
                    withTimeout(6500){while(!placement.maximized || frame.bounds!=workArea)delay(40)}
                    phase("restoring the exact original window rectangle")
                    placement.toggle(frame)
                    withTimeout(6500){while(placement.maximized || frame.bounds!=normal)delay(40)}
                    phase("ordinary drag ending at top screen edge stays distinct from a double-click")
                    val beforeTop=Rectangle(frame.bounds)
                    val captionX=beforeTop.x+beforeTop.width/3
                    val captionY=beforeTop.y+22
                    val topEdgeY=desktopMonitorWorkArea(frame).y+2
                    if(captionY-topEdgeY>8) {
                        drag(captionX,captionY,0,topEdgeY-captionY)
                        withTimeout(2500){while(frame.location==beforeTop.location)delay(25)}
                        check(!placement.maximized && frame.size==beforeTop.size) {"Top-edge drag unexpectedly maximized."}
                        drag(captionX,topEdgeY,0,captionY-topEdgeY)
                        withTimeout(2500){while(frame.location!=beforeTop.location)delay(25)}
                    }
                    phase("minimizing actual Windows frame")
                    minimizeDesktopWindow(frame,state,true)
                    withTimeout(6500){while(!isDesktopWindowMinimized(frame))delay(40)}
                    phase("restoring from minimize")
                    minimizeDesktopWindow(frame,state,false)
                    withTimeout(6500){while(isDesktopWindowMinimized(frame)||!frame.isShowing)delay(40)}
                    val scale=frame.graphicsConfiguration.defaultTransform.scaleX
                    stage.set("exiting after successful window checks")
                    Files.writeString(output,"PASS installed $DESKTOP_PREVIEW_VERSION undecorated window, continuous and short mouse caption drag, independent double-click maximize/restore, corner resize and minimize/restore; AWT scale=$scale")
                } catch(error:Exception) {
                    Files.writeString(output,"FAIL installed window during "+stage.get()+": "+(error.message?:error::class.simpleName))
                } finally {exitApplication()}
            }
        }
    }
}
