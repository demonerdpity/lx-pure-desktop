package com.lxpure.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowScope
import androidx.compose.ui.window.WindowState
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPurePalette
import java.awt.Cursor
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import java.awt.Dimension
import java.awt.Frame
import java.awt.Insets
import java.awt.Toolkit
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle

internal const val DESKTOP_PREVIEW_VERSION = "0.4.7"

/**
 * A borderless AWT frame on Windows ignores Frame.MAXIMIZED_BOTH. Fit the current
 * monitor's logical work area and retain the actual floating rectangle instead.
 * Only the application's own HWND is used, for native minimize/restore.
 */
internal class DesktopWindowPlacement {
    var maximized by mutableStateOf(false)
        private set
    private var floatingBounds:Rectangle?=null
    private var fittedFrame:Frame?=null

    fun toggle(frame:Frame) {
        if(maximized) {
            floatingBounds?.let { frame.bounds=Rectangle(it) }
            floatingBounds=null
            fittedFrame=null
            maximized=false
        } else {
            floatingBounds=Rectangle(frame.bounds)
            frame.bounds=desktopMonitorWorkArea(frame)
            fittedFrame=frame
            maximized=true
        }
    }

    fun beginDrag(frame:Frame,pointer:Point):Point {
        if(!maximized) return Point(pointer.x-frame.x,pointer.y-frame.y)
        val fraction=((pointer.x-frame.x).toDouble()/frame.width.coerceAtLeast(1)).coerceIn(0.0,1.0)
        val top=(pointer.y-frame.y).coerceIn(4,42)
        toggle(frame)
        val anchor=Point((fraction*frame.width).toInt(),top)
        frame.setLocation(pointer.x-anchor.x,pointer.y-anchor.y)
        return anchor
    }

    fun reapplyOnRemount(frame:Frame) {
        if(maximized && fittedFrame!==frame) {
            frame.bounds=desktopMonitorWorkArea(frame)
            fittedFrame=frame
        }
    }

    fun release(frame:Frame) {
        if(fittedFrame===frame)fittedFrame=null
    }
}

internal fun desktopWorkArea(bounds:Rectangle,insets:Insets):Rectangle = Rectangle(
    bounds.x+insets.left,bounds.y+insets.top,
    (bounds.width-insets.left-insets.right).coerceAtLeast(1),
    (bounds.height-insets.top-insets.bottom).coerceAtLeast(1)
)

internal fun desktopMonitorWorkArea(frame:Frame):Rectangle {
    val config=frame.graphicsConfiguration
    return desktopWorkArea(config.bounds,Toolkit.getDefaultToolkit().getScreenInsets(config))
}

internal fun minimizeDesktopWindow(frame:Frame,state:WindowState,minimized:Boolean) {
    state.isMinimized=minimized
    if(Platform.isWindows() && frame.isDisplayable) {
        User32.INSTANCE.ShowWindow(HWND(Native.getWindowPointer(frame)),
            if(minimized)WinUser.SW_MINIMIZE else WinUser.SW_RESTORE)
    }
}

internal fun isDesktopWindowMinimized(frame:Frame):Boolean {
    if(Platform.isWindows() && frame.isDisplayable) {
        val placement=WinUser.WINDOWPLACEMENT()
        if(User32.INSTANCE.GetWindowPlacement(HWND(Native.getWindowPointer(frame)),placement).booleanValue())
            return placement.showCmd==WinUser.SW_SHOWMINIMIZED
    }
    return frame.extendedState and Frame.ICONIFIED != 0
}

@Composable internal fun WindowScope.DesktopTitleBar(
    state:WindowState,placement:DesktopWindowPlacement,menuVisible:Boolean,onMenu:(Boolean)->Unit,onClose:()->Unit,
    isDark:Boolean=true,onOpenSearch:(()->Unit)?=null,onToggleTheme:(()->Unit)?=null
) {
    val frame=window as Frame
    SideEffect {if(frame.isShowing)placement.reapplyOnRemount(frame)}
    LaunchedEffect(frame,isDark,placement.maximized) {
        DesktopNativeDialogs.applyWindowChrome(frame,isDark,rounded=!placement.maximized)
    }
    DesktopTitleStrip(placement.maximized,menuVisible,onMenu,{minimizeDesktopWindow(frame,state,true)},
        {placement.toggle(frame)},onClose,isDark=isDark,onOpenSearch=onOpenSearch,onToggleTheme=onToggleTheme) { modifier,content ->
        Box(modifier.titleDrag(frame,placement)) {content()}
    }
}

@Composable internal fun DesktopTitleStrip(
    maximized:Boolean,menuVisible:Boolean,onMenu:(Boolean)->Unit,minimize:()->Unit,maximize:()->Unit,onClose:()->Unit,
    isDark:Boolean=true,onOpenSearch:(()->Unit)?=null,onToggleTheme:(()->Unit)?=null,
    dragArea:@Composable (Modifier,@Composable ()->Unit)->Unit={ modifier,content->Box(modifier){content()} }
) {
    val colors=LocalLxColors.current
    val appIcon=DesktopAppIcon.rememberPainter()
    Column(Modifier.fillMaxWidth().background(colors.surface)) {
        Row(Modifier.fillMaxWidth().height(44.dp),
            verticalAlignment=Alignment.CenterVertically) {
            dragArea(Modifier.weight(1f).fillMaxHeight()) {
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.align(Alignment.CenterStart).padding(start=14.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Image(appIcon,null,Modifier.size(22.dp))
                        Text("轻雪音乐",color=colors.textPrimary,
                            style=MaterialTheme.typography.labelLarge.copy(fontWeight=FontWeight.SemiBold))
                    }
                    if(onOpenSearch!=null) {
                        TitleSearchPill(onOpenSearch,Modifier.align(Alignment.Center).padding(horizontal=16.dp))
                    }
                }
            }
            if(onToggleTheme!=null) TitleThemeButton(isDark,onToggleTheme)
            Box {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    WindowControlButton(minimize,colors) { tint ->
                        Icon(Icons.Rounded.Remove,"最小化",Modifier.size(17.dp),tint=tint)
                    }
                    WindowControlButton(maximize,colors) { tint ->
                        Icon(if(maximized)Icons.Rounded.FilterNone else Icons.Rounded.CropSquare,
                            if(maximized)"还原窗口" else "最大化",Modifier.size(16.dp),tint=tint)
                    }
                    WindowControlButton(onClose,colors,close=true) { tint ->
                        Icon(Icons.Rounded.Close,"关闭窗口",Modifier.size(18.dp),tint=tint)
                    }
                }
                DropdownMenu(menuVisible,{onMenu(false)}) {
                    DropdownMenuItem(text={Text(if(maximized)"还原窗口" else "最大化")},onClick={onMenu(false);maximize()})
                    DropdownMenuItem(text={Text("最小化")},onClick={onMenu(false);minimize()})
                    DropdownMenuItem(text={Text("关闭窗口")},onClick={onMenu(false);onClose()})
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.hairline))
    }
}

@Composable private fun TitleSearchPill(onClick:()->Unit,modifier:Modifier=Modifier) {
    val colors=LocalLxColors.current
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape=RoundedCornerShape(14.dp)
    Row(
        modifier.widthIn(max=320.dp).fillMaxWidth().height(28.dp)
            .clip(shape)
            .background(if(hovered) colors.accentSoft else colors.surfaceElevated)
            .border(1.dp,if(hovered) colors.accent.copy(alpha=.45f) else colors.hairline,shape)
            .clickable(interactionSource=interaction,indication=null,role=Role.Button,onClick=onClick)
            .padding(horizontal=10.dp),
        verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(6.dp)
    ) {
        Icon(Icons.Rounded.Search,null,Modifier.size(15.dp),
            tint=if(hovered) colors.textPrimary else colors.textTertiary)
        Text("搜索歌曲、歌手、专辑...",style=MaterialTheme.typography.bodyMedium,color=colors.textTertiary,
            maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
        Box(Modifier.clip(RoundedCornerShape(5.dp)).background(colors.hairline)
            .padding(horizontal=5.dp,vertical=1.dp)) {
            Text("Ctrl+K",style=MaterialTheme.typography.labelSmall,color=colors.textTertiary,maxLines=1)
        }
    }
}

@Composable private fun TitleThemeButton(isDark:Boolean,onClick:()->Unit) {
    val colors=LocalLxColors.current
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint=if(hovered) colors.textPrimary else colors.textSecondary
    val background=when {
        hovered->if(colors.isDark) Color.White.copy(alpha=.08f) else colors.textPrimary.copy(alpha=.06f)
        else->Color.Transparent
    }
    Box(Modifier.padding(end=4.dp).size(32.dp).clip(RoundedCornerShape(8.dp)).background(background)
        .clickable(interactionSource=interaction,indication=null,role=Role.Button,onClick=onClick)
        .semantics { contentDescription=if(isDark) "切换到浅色模式" else "切换到深色模式" },
        contentAlignment=Alignment.Center) {
        Icon(if(isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,null,Modifier.size(17.dp),tint=tint)
    }
}

@Composable private fun WindowControlButton(
    onClick:()->Unit,colors:LxPurePalette,close:Boolean=false,
    content:@Composable (Color)->Unit
) {
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val tint=if(close && hovered) Color.White else colors.textSecondary
    val background=when {
        close && hovered->colors.danger
        hovered->if(colors.isDark) Color.White.copy(alpha=.08f) else colors.textPrimary.copy(alpha=.06f)
        else->Color.Transparent
    }
    Box(Modifier.size(width=44.dp,height=44.dp).background(background)
        .clickable(interactionSource=interaction,indication=null,role=Role.Button,onClick=onClick),
        contentAlignment=Alignment.Center) { content(tint) }
}

/** One gesture owns the caption: no nested tap detector can consume the drag.
 * Store the screen coordinates because the Compose local origin moves during a drag. */
private fun Modifier.titleDrag(frame:Frame,placement:DesktopWindowPlacement):Modifier=pointerInput(frame,placement) {
    var lastClick=0L
    var lastPoint:Point?=null
    awaitEachGesture {
        val down=awaitFirstDown(requireUnconsumed=true)
        if(down.type==PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed)return@awaitEachGesture
        val origin=MouseInfo.getPointerInfo()?.location?:return@awaitEachGesture
        val pressBounds=frame.bounds
        var anchor:Point?=null
        var moved=false
        while(true) {
            val event=awaitPointerEvent()
            val change=event.changes.firstOrNull { it.id==down.id }?:break
            if(change.isConsumed)break
            if(!change.pressed) {
                val releasedAt=MouseInfo.getPointerInfo()?.location
                if(!moved && releasedAt!=null && releasedAt.distance(origin)<=2) {
                    val last=lastPoint
                    if(last!=null && change.uptimeMillis-lastClick in 40L..viewConfiguration.doubleTapTimeoutMillis &&
                        last.distance(origin)<=viewConfiguration.touchSlop*2) {
                        placement.toggle(frame);lastPoint=null;lastClick=0
                    } else {lastPoint=origin;lastClick=change.uptimeMillis}
                } else {lastPoint=null;lastClick=0}
                change.consume()
                break
            }
            val now=MouseInfo.getPointerInfo()?.location?:continue
            if(!moved && now.distance(origin)>4) {
                moved=true
                lastPoint=null
                anchor=if(placement.maximized) placement.beginDrag(frame,now)
                    else Point(origin.x-pressBounds.x,origin.y-pressBounds.y)
            }
            if(moved) {
                val offset=anchor?:continue
                frame.setLocation(now.x-offset.x,now.y-offset.y)
                change.consume()
            }
        }
    }
}

internal enum class DesktopResizeEdge(val horizontal:Int,val vertical:Int,val cursor:Int) {
    Left(-1,0,Cursor.W_RESIZE_CURSOR),Right(1,0,Cursor.E_RESIZE_CURSOR),Top(0,-1,Cursor.N_RESIZE_CURSOR),
    Bottom(0,1,Cursor.S_RESIZE_CURSOR),TopLeft(-1,-1,Cursor.NW_RESIZE_CURSOR),TopRight(1,-1,Cursor.NE_RESIZE_CURSOR),
    BottomLeft(-1,1,Cursor.SW_RESIZE_CURSOR),BottomRight(1,1,Cursor.SE_RESIZE_CURSOR)
}
internal fun resizedDesktopBounds(start:Rectangle,minimum:Dimension,edge:DesktopResizeEdge,dx:Int,dy:Int):Rectangle {
    val wide=(start.width+edge.horizontal*dx).coerceAtLeast(minimum.width)
    val high=(start.height+edge.vertical*dy).coerceAtLeast(minimum.height)
    return Rectangle(start.x+if(edge.horizontal==-1)start.width-wide else 0,
        start.y+if(edge.vertical==-1)start.height-high else 0,wide,high)
}

/** Eight narrow invisible grips for the app's own undecorated window. No polling or global mouse hook. */
@Composable internal fun WindowScope.DesktopResizeOverlay(placement:DesktopWindowPlacement) {
    val frame=window as? java.awt.Frame ?:return
    if(placement.maximized || !frame.isResizable)return
    Box(Modifier.fillMaxSize()) {
        @Composable fun grip(edge:DesktopResizeEdge,shape:Modifier) {
            Box(shape.pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(edge.cursor)))
                .pointerInput(edge,frame) {
                    var origin:Point?=null
                    var initial:Rectangle?=null
                    detectDragGestures(onDragStart={
                        origin=MouseInfo.getPointerInfo()?.location
                        initial=frame.bounds
                    },onDragEnd={origin=null;initial=null},onDragCancel={origin=null;initial=null}) { change,_ ->
                        val from=origin
                        val rect=initial
                        val now=MouseInfo.getPointerInfo()?.location
                        if(from!=null && rect!=null && now!=null) {
                            change.consume()
                            frame.bounds=resizedDesktopBounds(rect,frame.minimumSize,edge,now.x-from.x,now.y-from.y)
                        }
                    }
                })
        }
        val edge=4.dp
        grip(DesktopResizeEdge.Left,Modifier.align(Alignment.CenterStart).fillMaxHeight().width(edge))
        grip(DesktopResizeEdge.Right,Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(edge))
        grip(DesktopResizeEdge.Top,Modifier.align(Alignment.TopCenter).fillMaxWidth().height(edge))
        grip(DesktopResizeEdge.Bottom,Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(edge))
        grip(DesktopResizeEdge.TopLeft,Modifier.align(Alignment.TopStart).size(8.dp))
        grip(DesktopResizeEdge.TopRight,Modifier.align(Alignment.TopEnd).size(11.dp))
        grip(DesktopResizeEdge.BottomLeft,Modifier.align(Alignment.BottomStart).size(11.dp))
        grip(DesktopResizeEdge.BottomRight,Modifier.align(Alignment.BottomEnd).size(11.dp))
    }
}
