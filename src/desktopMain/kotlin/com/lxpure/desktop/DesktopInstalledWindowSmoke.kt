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
        val state=rememberWindowState(width=900.dp,height=580.dp)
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
                    phase("resizing actual Windows frame")
                    val before=Rectangle(frame.bounds)
                    val resized=resizedDesktopBounds(before,frame.minimumSize,DesktopResizeEdge.BottomRight,67,39)
                    frame.bounds=resized
                    withTimeout(5000){while(frame.width!=resized.width || frame.height!=resized.height)delay(30)}
                    phase("maximizing into the actual Windows work area")
                    val normal=Rectangle(frame.bounds)
                    val workArea=desktopMonitorWorkArea(frame)
                    check(normal!=workArea) {"Fixture window unexpectedly covers the entire work area."}
                    placement.toggle(frame)
                    withTimeout(6500){while(!placement.maximized || frame.bounds!=workArea)delay(40)}
                    phase("restoring the exact original window rectangle")
                    placement.toggle(frame)
                    withTimeout(6500){while(placement.maximized || frame.bounds!=normal)delay(40)}
                    phase("minimizing actual Windows frame")
                    minimizeDesktopWindow(frame,state,true)
                    withTimeout(6500){while(!isDesktopWindowMinimized(frame))delay(40)}
                    phase("restoring from minimize")
                    minimizeDesktopWindow(frame,state,false)
                    withTimeout(6500){while(isDesktopWindowMinimized(frame)||!frame.isShowing)delay(40)}
                    stage.set("exiting after successful window checks")
                    Files.writeString(output,"PASS installed $DESKTOP_PREVIEW_VERSION undecorated window, resize, maximize/restore and minimize/restore")
                } catch(error:Exception) {
                    Files.writeString(output,"FAIL installed window during "+stage.get()+": "+(error.message?:error::class.simpleName))
                } finally {exitApplication()}
            }
        }
    }
}
