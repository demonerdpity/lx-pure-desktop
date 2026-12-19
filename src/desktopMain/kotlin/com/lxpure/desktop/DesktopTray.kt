package com.lxpure.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPureTheme
import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.Toolkit
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener

private const val TRAY_MENU_WIDTH = 248
private const val TRAY_MENU_HEIGHT = 242
private const val TRAY_MENU_GAP = 8

private data class TrayAnchor(val x: Int, val y: Int)

/**
 * Modern Skia-rendered tray experience: a native AWT tray icon without any AWT PopupMenu,
 * plus a borderless floating Compose card for playback controls and clear Chinese actions.
 */
@Composable
internal fun DesktopModernTray(
    state: PlayerState,
    themeMode: ThemeMode,
    isWindowVisible: Boolean,
    onShowWindow: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onQuit: () -> Unit
) {
    var menuVisible by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf(TrayAnchor(0, 0)) }
    val currentShowWindow by rememberUpdatedState(onShowWindow)

    DisposableEffect(Unit) {
        val systemTray = runCatching {
            if (SystemTray.isSupported()) SystemTray.getSystemTray() else null
        }.getOrNull() ?: return@DisposableEffect onDispose { }
        val icon = TrayIcon(DesktopAppIcon.createAwtImage(32), "轻雪音乐")
        icon.isImageAutoSize = true
        val listener = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON1) {
                    menuVisible = false
                    currentShowWindow()
                }
            }

            override fun mouseReleased(e: MouseEvent) {
                if (e.button == MouseEvent.BUTTON3 || e.isPopupTrigger) {
                    anchor = TrayAnchor(e.xOnScreen, e.yOnScreen)
                    menuVisible = true
                }
            }
        }
        icon.addMouseListener(listener)
        val added = runCatching { systemTray.add(icon) }.isSuccess
        onDispose {
            icon.removeMouseListener(listener)
            if (added) runCatching { systemTray.remove(icon) }
        }
    }

    if (menuVisible) {
        DesktopTrayMenu(
            anchor = anchor,
            state = state,
            themeMode = themeMode,
            onDismiss = { menuVisible = false },
            onShowWindow = onShowWindow,
            onTogglePlayPause = onTogglePlayPause,
            onPrevious = onPrevious,
            onNext = onNext,
            onQuit = onQuit
        )
    }
}

@Composable
private fun DesktopTrayMenu(
    anchor: TrayAnchor,
    state: PlayerState,
    themeMode: ThemeMode,
    onDismiss: () -> Unit,
    onShowWindow: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onQuit: () -> Unit
) {
    val position = remember(anchor) { trayPopupPosition(anchor, TRAY_MENU_WIDTH, TRAY_MENU_HEIGHT) }
    val windowState = rememberWindowState(
        width = TRAY_MENU_WIDTH.dp,
        height = TRAY_MENU_HEIGHT.dp,
        position = position
    )
    val appIcon = DesktopAppIcon.rememberPainter()
    val currentDismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(position) { windowState.position = position }

    Window(
        onCloseRequest = { currentDismiss() },
        state = windowState,
        title = "轻雪音乐",
        icon = appIcon,
        undecorated = true,
        transparent = true,
        alwaysOnTop = true,
        resizable = false,
        focusable = true,
        onPreviewKeyEvent = { event ->
            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                currentDismiss()
                true
            } else false
        }
    ) {
        DisposableEffect(window) {
            var focusedOnce = false
            val focusListener = object : WindowFocusListener {
                override fun windowGainedFocus(e: WindowEvent) {
                    focusedOnce = true
                }

                override fun windowLostFocus(e: WindowEvent) {
                    if (focusedOnce) currentDismiss()
                }
            }
            window.addWindowFocusListener(focusListener)
            window.toFront()
            window.requestFocus()
            onDispose {
                window.removeWindowFocusListener(focusListener)
            }
        }
        LxPureTheme(themeMode) {
            TrayMenuCard(
                state = state,
                appIcon = appIcon,
                onDismiss = currentDismiss,
                onShowWindow = onShowWindow,
                onTogglePlayPause = onTogglePlayPause,
                onPrevious = onPrevious,
                onNext = onNext,
                onQuit = onQuit
            )
        }
    }
}

@Composable
private fun TrayMenuCard(
    state: PlayerState,
    appIcon: Painter,
    onDismiss: () -> Unit,
    onShowWindow: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onQuit: () -> Unit
) {
    val lx = LocalLxColors.current
    val track = state.currentTrack
    val title = track?.title?.takeIf { it.isNotBlank() } ?: "轻雪音乐"
    val subtitle = track?.artist?.takeIf { it.isNotBlank() } ?: "轻雪音乐 · 暂未播放"
    val playIconTint = if (lx.isDark) Color(0xFF0B1220) else Color.White
    val cardShape = RoundedCornerShape(14.dp)

    Box(modifier = Modifier.fillMaxSize().padding(6.dp)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .shadow(14.dp, cardShape, clip = false)
                .clip(cardShape)
                .background(lx.glassSurface)
                .border(1.dp, lx.hairline, cardShape)
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(lx.textPrimary.copy(alpha = 0.045f))
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(9.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = appIcon,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = lx.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = lx.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrayIconButton(
                    icon = Icons.Rounded.SkipPrevious,
                    description = "上一首",
                    tint = lx.textPrimary,
                    hoverBackground = lx.textPrimary.copy(alpha = 0.08f)
                ) {
                    onDismiss()
                    onPrevious()
                }
                TrayIconButton(
                    icon = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    description = if (state.isPlaying) "暂停" else "播放",
                    tint = playIconTint,
                    size = 40,
                    background = lx.accent
                ) {
                    onDismiss()
                    onTogglePlayPause()
                }
                TrayIconButton(
                    icon = Icons.Rounded.SkipNext,
                    description = "下一首",
                    tint = lx.textPrimary,
                    hoverBackground = lx.textPrimary.copy(alpha = 0.08f)
                ) {
                    onDismiss()
                    onNext()
                }
            }

            Spacer(Modifier.weight(1f))

            HorizontalDivider(color = lx.hairline, thickness = 1.dp)

            Spacer(Modifier.height(8.dp))

            TrayMenuItem(
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                label = "显示轻雪音乐"
            ) {
                onDismiss()
                onShowWindow()
            }
            Spacer(Modifier.height(2.dp))
            TrayMenuItem(
                icon = Icons.Rounded.PowerSettingsNew,
                label = "退出轻雪音乐",
                danger = true
            ) {
                onDismiss()
                onQuit()
            }
        }
    }
}

@Composable
private fun TrayIconButton(
    icon: ImageVector,
    description: String,
    tint: Color,
    hoverBackground: Color = Color.Transparent,
    size: Int = 34,
    background: Color? = null,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val fill = when {
        background != null -> background.copy(alpha = if (hovered) 0.86f else 1f)
        hovered -> hoverBackground
        else -> Color.Transparent
    }
    Box(
        modifier = Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size((size * 0.56f).dp)
        )
    }
}

@Composable
private fun TrayMenuItem(
    icon: ImageVector,
    label: String,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    val lx = LocalLxColors.current
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val emphasized = hovered || danger
    val contentColor = when {
        danger && hovered -> lx.danger
        danger -> lx.textPrimary
        hovered -> lx.textPrimary
        else -> lx.textSecondary
    }
    val fill = when {
        danger && hovered -> lx.danger.copy(alpha = 0.14f)
        hovered -> lx.textPrimary.copy(alpha = 0.07f)
        else -> Color.Transparent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(fill)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(17.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (emphasized) FontWeight.Medium else FontWeight.Normal
            ),
            color = contentColor,
            maxLines = 1
        )
    }
}

/**
 * Positions the card above and to the left of the tray cursor, clamped to the visible
 * work area. Windows tray events can arrive in device pixels on scaled displays while
 * WindowPosition expects AWT user-space coordinates, so normalize via defaultTransform.
 */
private fun trayPopupPosition(anchor: TrayAnchor, widthPx: Int, heightPx: Int): WindowPosition {
    val config = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration
    val transform = config.defaultTransform
    val scaleX = transform.scaleX.takeIf { it > 0.0 } ?: 1.0
    val scaleY = transform.scaleY.takeIf { it > 0.0 } ?: 1.0
    val anchorX = (anchor.x / scaleX).toInt()
    val anchorY = (anchor.y / scaleY).toInt()
    val workArea = desktopWorkArea(config.bounds, Toolkit.getDefaultToolkit().getScreenInsets(config))

    val minX = workArea.x
    val maxX = (workArea.x + workArea.width - widthPx).coerceAtLeast(minX)
    val minY = workArea.y
    val maxY = (workArea.y + workArea.height - heightPx).coerceAtLeast(minY)
    val x = (anchorX - widthPx).coerceIn(minX, maxX)
    val above = anchorY - heightPx - TRAY_MENU_GAP
    val y = (if (above >= minY) above else anchorY + TRAY_MENU_GAP).coerceIn(minY, maxY)
    return WindowPosition(x.dp, y.dp)
}
