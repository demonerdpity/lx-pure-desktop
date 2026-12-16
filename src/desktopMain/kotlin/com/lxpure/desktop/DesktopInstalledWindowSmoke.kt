package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Verifies an actual packaged AWT/Compose top-level window on a disposable Windows runner. */
internal fun verifyInstalledDesktopWindow(output:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    var verified=false
    application(exitProcessOnExit=false) {
        val state=rememberWindowState(width=900.dp,height=580.dp)
        Window(onCloseRequest={exitApplication()},title="LX synthetic preview",state=state,undecorated=true) {
            val frame=window as Frame
            SideEffect {frame.minimumSize=Dimension(425,440)}
            LxPureTheme(ThemeMode.DARK) {
                Box(Modifier.fillMaxSize()) {
                    Column {
                        DesktopTitleBar(state,false,{},{exitApplication()})
                    }
                    DesktopResizeOverlay(state)
                }
            }
            LaunchedEffect(frame) {
                try {
                    withTimeout(8000){while(!frame.isShowing || frame.width<=0)delay(30)}
                    check(frame.isUndecorated && frame.isResizable) {"Windows still shows the legacy frame."}
                    val before=Rectangle(frame.bounds)
                    val resized=resizedDesktopBounds(before,frame.minimumSize,DesktopResizeEdge.BottomRight,67,39)
                    frame.bounds=resized
                    withTimeout(5000){while(frame.width!=resized.width || frame.height!=resized.height)delay(30)}
                    state.placement=WindowPlacement.Maximized
                    withTimeout(6500){while((frame.extendedState and Frame.MAXIMIZED_BOTH) != Frame.MAXIMIZED_BOTH)delay(40)}
                    state.placement=WindowPlacement.Floating
                    withTimeout(6500){while((frame.extendedState and Frame.MAXIMIZED_BOTH) != 0)delay(40)}
                    state.isMinimized=true
                    withTimeout(6500){while((frame.extendedState and Frame.ICONIFIED) == 0)delay(40)}
                    state.isMinimized=false
                    withTimeout(6500){while((frame.extendedState and Frame.ICONIFIED) != 0)delay(40)}
                    verified=true
                    Files.writeString(output,"PASS installed 0.3.8 undecorated window, resize, maximize/restore and minimize/restore")
                } catch(error:Exception) {
                    Files.writeString(output,"FAIL installed window: "+(error.message?:error::class.simpleName))
                } finally {exitApplication()}
            }
        }
    }
    check(verified) {"The installed 0.3.8 windows chrome did not complete."}
}
