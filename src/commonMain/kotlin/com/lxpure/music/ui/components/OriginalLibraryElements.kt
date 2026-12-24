// Extracted from LX Pure Android 1.1.19 (Apache-2.0); only split into a shared file.
package com.lxpure.music.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.theme.LocalLxColors

val LocalDownloadedQualities = compositionLocalOf<Map<String, AudioQuality>> { emptyMap() }

class TrackSelectionState {
    var active by mutableStateOf(false)
        private set
    var selectedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    private var lastAnchorIndex: Int = -1

    fun enter(initialTrackId: String? = null, anchorIndex: Int = -1) {
        active = true
        if (initialTrackId != null) {
            selectedIds = selectedIds + initialTrackId
            if (anchorIndex >= 0) lastAnchorIndex = anchorIndex
        }
    }

    fun exit() {
        active = false
        selectedIds = emptySet()
        lastAnchorIndex = -1
    }

    fun toggle(trackId: String, index: Int = -1) {
        if (!active) active = true
        selectedIds = if (trackId in selectedIds) selectedIds - trackId else selectedIds + trackId
        if (index >= 0) lastAnchorIndex = index
    }

    fun selectRange(tracks: List<Track>, targetIndex: Int) {
        if (tracks.isEmpty() || targetIndex !in tracks.indices) return
        if (!active) active = true
        val anchor = if (lastAnchorIndex in tracks.indices) lastAnchorIndex else targetIndex
        val start = minOf(anchor, targetIndex)
        val end = maxOf(anchor, targetIndex)
        val rangeIds = (start..end)
            .map { tracks[it] }
            .filter { !it.isLocal && it.source != MusicSource.HTTPS }
            .map { it.id }
        if (rangeIds.isNotEmpty()) {
            selectedIds = selectedIds + rangeIds
        }
        lastAnchorIndex = targetIndex
    }

    fun toggleSelectAll(tracks: List<Track>) {
        val downloadableIds = tracks
            .filter { !it.isLocal && it.source != MusicSource.HTTPS }
            .map { it.id }
            .distinct()
        if (downloadableIds.isEmpty()) return
        val allSelected = downloadableIds.all { it in selectedIds }
        selectedIds = if (allSelected) {
            selectedIds - downloadableIds.toSet()
        } else {
            selectedIds + downloadableIds
        }
    }

    fun selectedTracksFrom(tracks: List<Track>): List<Track> =
        tracks.filter { it.id in selectedIds && !it.isLocal && it.source != MusicSource.HTTPS }
            .distinctBy { it.id }
}

@Composable
fun rememberTrackSelectionState(scopeKey: Any? = Unit): TrackSelectionState =
    remember(scopeKey) { TrackSelectionState() }

@Composable
fun TrackBatchSelectionBar(
    tracks: List<Track>,
    selection: TrackSelectionState,
    onDownloadSelected: (List<Track>) -> Unit,
    modifier: Modifier = Modifier
) {
    val lxColors = LocalLxColors.current
    val downloadable = remember(tracks) {
        tracks.filter { !it.isLocal && it.source != MusicSource.HTTPS }.distinctBy { it.id }
    }
    val selectedList = remember(downloadable, selection.selectedIds) {
        downloadable.filter { it.id in selection.selectedIds }
    }
    val allSelected = downloadable.isNotEmpty() && selectedList.size == downloadable.size

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp),
        color = lxColors.surfaceElevated,
        border = BorderStroke(1.dp, lxColors.accent.copy(alpha = 0.35f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Checklist,
                contentDescription = null,
                tint = lxColors.accent,
                modifier = Modifier.size(18.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "已选 ${selectedList.size} / ${downloadable.size} 首",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = lxColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "支持点击勾选、Ctrl+点击多选、Shift+点击连选、Esc 退出",
                    style = MaterialTheme.typography.labelSmall,
                    color = lxColors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            TextButton(
                onClick = { selection.toggleSelectAll(downloadable) },
                enabled = downloadable.isNotEmpty()
            ) {
                Text(if (allSelected) "取消全选" else "全选", color = lxColors.accent)
            }
            Button(
                onClick = { onDownloadSelected(selectedList) },
                enabled = selectedList.isNotEmpty(),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = lxColors.accent,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    text = if (selectedList.isEmpty()) "下载" else "下载 (${selectedList.size})",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            }
            TextButton(onClick = { selection.exit() }) {
                Text("退出", color = lxColors.textSecondary)
            }
        }
    }
}

@Composable
fun DownloadQualityDialog(
    title: String,
    defaultQuality: AudioQuality,
    onDismiss: () -> Unit,
    onConfirm: (AudioQuality) -> Unit
) {
    val lxColors = LocalLxColors.current
    var selected by remember(defaultQuality) { mutableStateOf(defaultQuality) }
    val options = remember {
        listOf(
            AudioQuality.FLAC24 to "24bit 母带级无损音质",
            AudioQuality.FLAC to "CD 级无损 FLAC 音质",
            AudioQuality.Q320K to "高码率 320kbps 清晰音质",
            AudioQuality.Q128K to "标准 128kbps 节省空间"
        )
    }

    DesktopActionDialog(onDismiss = onDismiss) {
        Column(modifier = Modifier.padding(bottom = 14.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 16.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = lxColors.textPrimary
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "若音源暂无所选音质，将自动向下匹配可用音质",
                    style = MaterialTheme.typography.bodySmall,
                    color = lxColors.textSecondary
                )
            }
            HorizontalDivider(color = lxColors.hairline)
            Spacer(Modifier.height(6.dp))
            options.forEach { (quality, desc) ->
                val active = quality == selected
                val rowInteraction = remember { MutableInteractionSource() }
                val rowHovered by rowInteraction.collectIsHoveredAsState()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            when {
                                active -> lxColors.accentSoft.copy(alpha = 0.55f)
                                rowHovered -> lxColors.textPrimary.copy(alpha = 0.05f)
                                else -> Color.Transparent
                            }
                        )
                        .clickable(interactionSource = rowInteraction, indication = null) { selected = quality }
                        .padding(horizontal = 20.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = quality.label,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                                ),
                                color = if (active) lxColors.accent else lxColors.textPrimary
                            )
                            SmallPillBadge(
                                text = quality.downloadedLabel,
                                background = if (active) lxColors.accent.copy(alpha = 0.2f) else lxColors.hairline,
                                contentColor = if (active) lxColors.accent else lxColors.textSecondary
                            )
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = lxColors.textSecondary
                        )
                    }
                    if (active) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = "已选择",
                            tint = lxColors.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = lxColors.textSecondary)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { onConfirm(selected) },
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = lxColors.accent,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("开始下载", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold))
                }
            }
        }
    }
}
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val lxColors = LocalLxColors.current
    val shape = RoundedCornerShape(cornerRadius)
    Surface(
        modifier = modifier
            .clip(shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        shape = shape,
        color = lxColors.glassSurface,
        border = BorderStroke(0.8.dp, lxColors.hairline),
        tonalElevation = 0.dp
    ) {
        content()
    }
}
@Composable
fun TrackListItem(
    track: Track,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onMoreClick: () -> Unit,
    indexLabel: Int? = null,
    showSourceBadge: Boolean = false,
    modifier: Modifier = Modifier,
    showAlbumColumn: Boolean = false,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onCtrlClick: (() -> Unit)? = null,
    onShiftClick: (() -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    val downloadedQuality = LocalDownloadedQualities.current[track.id]
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val currentOnMoreClick by rememberUpdatedState(onMoreClick)
    val currentOnCtrlClick by rememberUpdatedState(onCtrlClick)
    val currentOnShiftClick by rememberUpdatedState(onShiftClick)
    val canSelect = !track.isLocal && track.source != MusicSource.HTTPS

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(
                when {
                    selectionMode && isSelected -> lxColors.accentSoft.copy(alpha = 0.55f)
                    hovered -> lxColors.textPrimary.copy(alpha = 0.05f)
                    else -> Color.Transparent
                }
            )
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press) {
                            when {
                                event.buttons.isSecondaryPressed -> {
                                    event.changes.forEach { it.consume() }
                                    currentOnMoreClick()
                                }
                                event.buttons.isPrimaryPressed &&
                                    (event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed) &&
                                    currentOnCtrlClick != null -> {
                                    event.changes.forEach { it.consume() }
                                    currentOnCtrlClick?.invoke()
                                }
                                event.buttons.isPrimaryPressed &&
                                    event.keyboardModifiers.isShiftPressed &&
                                    currentOnShiftClick != null -> {
                                    event.changes.forEach { it.consume() }
                                    currentOnShiftClick?.invoke()
                                }
                            }
                        }
                    }
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            Box(
                modifier = Modifier.width(30.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (canSelect) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "已选中" else "未选中",
                        tint = if (isSelected) lxColors.accent else lxColors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        } else if (indexLabel != null) {
            Box(
                modifier = Modifier.width(28.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (isCurrent) {
                    MiniEqualizerIndicator(isPlaying = isPlaying, color = lxColors.accent)
                } else {
                    Text(
                        text = indexLabel.toString(),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = if (indexLabel <= 3) lxColors.accent else lxColors.textTertiary
                    )
                }
            }
        }

        Box(contentAlignment = Alignment.Center) {
            AlbumArtwork(
                url = track.coverUrl,
                contentDescription = track.title,
                size = 48.dp,
                cornerRadius = 11.dp
            )
            if (hovered || (isCurrent && indexLabel == null)) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(Color.Black.copy(alpha = 0.48f)),
                    contentAlignment = Alignment.Center
                ) {
                    if (isCurrent) {
                        MiniEqualizerIndicator(isPlaying = isPlaying, color = lxColors.accent)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.width(13.dp))

        Column(modifier = Modifier.weight(if (showAlbumColumn) 1.35f else 1f)) {
            Text(
                text = track.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (isCurrent) lxColors.accent else lxColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                track.bestQualityBadge?.let { badge ->
                    SmallPillBadge(
                        text = badge,
                        background = lxColors.accentSoft,
                        contentColor = lxColors.accent
                    )
                }
                if (showSourceBadge) {
                    SmallPillBadge(
                        text = track.source.shortLabel,
                        background = lxColors.hairline,
                        contentColor = lxColors.textSecondary
                    )
                    if (track.alternates.isNotEmpty()) {
                        SmallPillBadge(
                            text = "+${track.alternates.size}源",
                            background = lxColors.hairline,
                            contentColor = lxColors.textTertiary
                        )
                    }
                }
                val subtitle = buildString {
                    append(track.artist)
                    if (track.album.isNotBlank() && !showAlbumColumn) {
                        append(" · ")
                        append(track.album)
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = lxColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (showAlbumColumn) {
            Spacer(Modifier.width(14.dp))
            Text(
                text = track.album.ifBlank { track.source.displayName },
                style = MaterialTheme.typography.bodyMedium,
                color = lxColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.85f)
            )
        }

        if (downloadedQuality != null) {
            Spacer(Modifier.width(10.dp))
            SmallPillBadge(
                text = downloadedQuality.downloadedLabel,
                background = lxColors.accentSoft,
                contentColor = lxColors.accent
            )
        }

        Box(
            modifier = Modifier.width(52.dp),
            contentAlignment = Alignment.CenterEnd
        ) {
            Text(
                text = track.formattedDuration,
                style = MaterialTheme.typography.bodyMedium,
                color = lxColors.textTertiary,
                maxLines = 1,
                textAlign = TextAlign.End
            )
        }

        if (!selectionMode) {
            IconButton(
                onClick = onMoreClick,
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(50))
                    .background(if (hovered) lxColors.accentSoft else Color.Transparent)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作",
                    tint = if (hovered) lxColors.accent else lxColors.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun SmallPillBadge(
    text: String,
    background: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(background)
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            maxLines = 1,
            softWrap = false
        )
    }
}
@Composable
private fun DesktopActionDialog(
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    val lxColors = LocalLxColors.current
    val shape = RoundedCornerShape(18.dp)
    Dialog(onDismissRequest = onDismiss) {
        Box(modifier = Modifier.padding(14.dp)) {
            Surface(
                modifier = Modifier
                    .widthIn(min = 320.dp, max = 420.dp)
                    .fillMaxWidth()
                    .shadow(20.dp, shape, clip = false),
                shape = shape,
                color = lxColors.glassSurface,
                contentColor = lxColors.textPrimary,
                border = BorderStroke(1.dp, lxColors.hairline),
                tonalElevation = 0.dp
            ) {
                content()
            }
        }
    }
}

@Composable
fun TrackActionSheet(
    track: Track,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownload: () -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    onMoveWithinPlaylist: ((Int) -> Unit)? = null,
    onPrepareKaraoke: (() -> Unit)? = null,
    isInKaraokePlaylist: Boolean = false,
    onToggleKaraokePlaylist: (() -> Unit)? = null,
    onStartBatchSelect: (() -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    DesktopActionDialog(onDismiss = onDismiss) {
        Column(modifier = Modifier.padding(bottom = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AlbumArtwork(url = track.coverUrl, contentDescription = null, size = 48.dp, cornerRadius = 11.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${track.artist} · ${track.source.displayName}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            HorizontalDivider(color = lxColors.hairline)
            Spacer(Modifier.height(4.dp))
            SheetActionRow(Icons.AutoMirrored.Rounded.PlaylistPlay, "下一首播放") {
                onPlayNext(); onDismiss()
            }
            if (onAddToQueue != null) {
                SheetActionRow(Icons.AutoMirrored.Rounded.QueueMusic, "加入播放队列") {
                    onAddToQueue(); onDismiss()
                }
            }
            if (onPrepareKaraoke != null) {
                SheetActionRow(Icons.Rounded.Mic, "提前准备 K 歌伴奏") {
                    onPrepareKaraoke(); onDismiss()
                }
            }
            if (onToggleKaraokePlaylist != null) {
                SheetActionRow(
                    icon = Icons.Rounded.Mic,
                    label = if (isInKaraokePlaylist) "移出卡拉OK歌单" else "加入卡拉OK歌单（排队解析）",
                    iconTint = if (isInKaraokePlaylist) lxColors.danger else lxColors.textPrimary
                ) {
                    onToggleKaraokePlaylist(); onDismiss()
                }
            }
            SheetActionRow(
                icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                label = if (isFavorite) "取消喜欢" else "添加到我喜欢",
                iconTint = if (isFavorite) lxColors.danger else lxColors.textPrimary
            ) {
                onToggleFavorite(); onDismiss()
            }
            SheetActionRow(Icons.AutoMirrored.Rounded.PlaylistAdd, "添加到歌单") {
                onDismiss(); onAddToPlaylist()
            }
            if (!track.isLocal) {
                SheetActionRow(Icons.Rounded.Download, "离线下载") {
                    onDownload(); onDismiss()
                }
            }
            if (onStartBatchSelect != null && !track.isLocal && track.source != MusicSource.HTTPS) {
                SheetActionRow(Icons.Rounded.Checklist, "多选批量下载") {
                    onStartBatchSelect(); onDismiss()
                }
            }
            if (onMoveWithinPlaylist != null) {
                SheetActionRow(Icons.Rounded.KeyboardArrowUp, "在歌单中上移") { onMoveWithinPlaylist(-1); onDismiss() }
                SheetActionRow(Icons.Rounded.KeyboardArrowDown, "在歌单中下移") { onMoveWithinPlaylist(1); onDismiss() }
            }
            if (onRemoveFromPlaylist != null) {
                SheetActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = "从当前歌单移除",
                    iconTint = lxColors.danger
                ) {
                    onRemoveFromPlaylist(); onDismiss()
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    iconTint: Color = LocalLxColors.current.textPrimary,
    onClick: () -> Unit
) {
    val lxColors = LocalLxColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) lxColors.textPrimary.copy(alpha = 0.05f) else Color.Transparent)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(text = label, style = MaterialTheme.typography.bodyLarge)
    }
}
@Composable
fun BentoCollectionCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lxColors = LocalLxColors.current
    GlassCard(
        modifier = modifier,
        cornerRadius = 18.dp,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(accentColor.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = lxColors.textPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = lxColors.textSecondary
            )
        }
    }
}

@Composable
fun SmallActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val lxColors = LocalLxColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = lxColors.surfaceElevated
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = null, tint = lxColors.accent, modifier = Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = lxColors.textPrimary)
        }
    }
}

/** Android library playlist row, with data passed without the Android storage ViewModel. */
@Composable
fun PlaylistLibraryRow(title:String,count:Int,coverUrl:String?,external:Boolean,onClick:()->Unit) {
    val lxColors = LocalLxColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(if (hovered) lxColors.textPrimary.copy(alpha = 0.05f) else Color.Transparent)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal=20.dp,vertical=6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlbumArtwork(coverUrl,title,56.dp,14.dp,isThumbnail=true)
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title,style=MaterialTheme.typography.titleMedium,color=lxColors.textPrimary,maxLines=1,
                overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text("$count 首歌曲"+if(external)" · 外部导入" else "",style=MaterialTheme.typography.bodyMedium,
                color=lxColors.textSecondary)
        }
        Icon(Icons.Rounded.ChevronRight,null,tint=lxColors.textTertiary)
    }
}


// Ported from Android LX Pure 1.1.19 CommonComponents.kt. Core sheet/actions are unchanged;
// stable LX playlist IDs are strings on the desktop and Android's window bars are platform shims.
data class PlaylistSheetEntry(val id:String,val name:String,val coverUrl:String?,val sourceUrl:String?,
    val trackCount:Int,val privateOnly:Boolean=false)

@Composable
fun AddToPlaylistSheet(
    track: Track,
    playlists: List<PlaylistSheetEntry>,
    containedPlaylistIds: Set<String>,
    forceDarkStatusBar: Boolean = false,
    onDismiss: () -> Unit,
    onSelectPlaylist: (PlaylistSheetEntry) -> Unit,
    onCreateNewPlaylist: (String) -> Unit
) {
    val lxColors = LocalLxColors.current
    var showCreateDialog by remember { mutableStateOf(false) }

    DesktopActionDialog(onDismiss = onDismiss) {
        Column(modifier = Modifier.padding(bottom = 8.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("添加到歌单", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "《${track.title}》 · ${track.artist}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                TextButton(
                    onClick = { showCreateDialog = true }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = lxColors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = "新建",
                        color = lxColors.accent
                    )
                }
            }
            HorizontalDivider(color = lxColors.hairline)
            if (playlists.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "还没有歌单，点击右上角「新建」创建并加入",
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp)
                ) {
                    items(playlists, key = { it.id }) { playlist ->
                        val alreadyIn = playlist.id in containedPlaylistIds
                        val isExternal = !playlist.sourceUrl.isNullOrBlank()
                        val interactionSource = remember { MutableInteractionSource() }
                        val hovered by interactionSource.collectIsHoveredAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (hovered) lxColors.textPrimary.copy(alpha = 0.05f) else Color.Transparent)
                                .clickable(interactionSource = interactionSource, indication = null) {
                                    onSelectPlaylist(playlist)
                                    onDismiss()
                                }
                                .padding(horizontal = 20.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AlbumArtwork(
                                url = playlist.coverUrl,
                                contentDescription = null,
                                size = 46.dp,
                                cornerRadius = 11.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = playlist.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (isExternal || playlist.privateOnly) {
                                        SmallPillBadge(
                                            text = if (playlist.privateOnly) "仅本机" else "外部导入",
                                            background = lxColors.hairline,
                                            contentColor = lxColors.textSecondary
                                        )
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "${playlist.trackCount} 首歌曲",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textSecondary
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            if (alreadyIn) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = lxColors.success,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "已加入",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = lxColors.success
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = "加入此歌单",
                                    tint = lxColors.accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        SimpleTextInputDialog(
            title = "新建歌单",
            placeholder = "输入歌单名称",
            confirmLabel = "创建并加入",
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                onCreateNewPlaylist(name)
                showCreateDialog = false
                onDismiss()
            }
        )
    }
}
