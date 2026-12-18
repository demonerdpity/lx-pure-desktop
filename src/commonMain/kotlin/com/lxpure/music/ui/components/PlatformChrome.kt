package com.lxpure.music.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** True while the UI window is visible and not minimized; false when hidden to tray or minimized. */
val LocalAnimationsActive = compositionLocalOf { true }

@Composable expect fun SyncDialogSystemBars(
    useLightSystemBars: Boolean = false,
    useLightStatusBars: Boolean = useLightSystemBars,
    useLightNavigationBars: Boolean = useLightSystemBars
)

@Composable expect fun AlbumArtwork(
    url: String?,
    contentDescription: String?,
    size: Dp,
    cornerRadius: Dp = 12.dp,
    modifier: Modifier = Modifier,
    isThumbnail: Boolean = false
)
