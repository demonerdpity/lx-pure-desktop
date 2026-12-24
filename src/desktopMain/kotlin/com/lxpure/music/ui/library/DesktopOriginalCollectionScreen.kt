package com.lxpure.music.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.musicsdk.FormatUtils
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.SmallActionPill
import com.lxpure.music.ui.components.TrackBatchSelectionBar
import com.lxpure.music.ui.components.TrackListFastScroller
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.components.rememberTrackSelectionState
import com.lxpure.music.ui.theme.LocalLxColors

@Composable
fun CollectionDetailScreen(
    title: String,
    subtitle: String,
    tracks: List<Track>,
    currentTrackId: String?,
    isPlaying: Boolean,
    bottomPadding: Dp,
    isLoading: Boolean = false,
    showScanAction: Boolean = false,
    showClearAction: Boolean = false,
    showDeletePlaylistAction: Boolean = false,
    enableTrackSearch: Boolean = false,
    searchScopeKey: String = "",
    allowBackToExitSearch: Boolean = true,
    emptyHint: String = "暂无歌曲",
    onBack: () -> Unit,
    onPlayAll: () -> Unit,
    onPlayTrackAt: (Int) -> Unit,
    onTrackMore: (Track) -> Unit,
    onScanLocal: (() -> Unit)? = null,
    onClearAction: (() -> Unit)? = null,
    onDeletePlaylist: (() -> Unit)? = null,
    onEditPlaylist: (() -> Unit)? = null,
    onOpenLocalFiles:(()->Unit)?=null,
    onBatchDownload: ((List<Track>) -> Unit)? = null,
    batchSelectSeedTrackId: String? = null,
    onConsumeBatchSelectSeed: (() -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { FocusRequester() }

    var isSearchActive by remember(searchScopeKey) { mutableStateOf(false) }
    var searchQuery by remember(searchScopeKey) { mutableStateOf("") }
    val selection = rememberTrackSelectionState(searchScopeKey)
    val hasDownloadableTracks = remember(tracks, onBatchDownload) {
        onBatchDownload != null && tracks.any { !it.isLocal && it.source != MusicSource.HTTPS }
    }

    LaunchedEffect(batchSelectSeedTrackId) {
        val seedId = batchSelectSeedTrackId ?: return@LaunchedEffect
        if (hasDownloadableTracks) {
            val idx = tracks.indexOfFirst { it.id == seedId }
            selection.enter(seedId, idx)
        }
        onConsumeBatchSelectSeed?.invoke()
    }

    val normalizedQuery = remember(searchQuery) {
        PlaylistTrackSearchHelper.normalizeQuery(searchQuery)
    }
    val displayedTracks = remember(tracks, enableTrackSearch, normalizedQuery) {
        if (enableTrackSearch) {
            PlaylistTrackSearchHelper.filterTracks(tracks, normalizedQuery)
        } else {
            tracks.mapIndexed { idx, track -> IndexedPlaylistTrack(originalIndex = idx, track = track) }
        }
    }

    fun exitSearch() {
        searchQuery = ""
        isSearchActive = false
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    LaunchedEffect(tracks.isEmpty()) {
        if (tracks.isEmpty()) {
            selection.exit()
            isSearchActive = false
            searchQuery = ""
            if (enableTrackSearch) {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            }
        }
    }

    var showDeleteConfirm by remember { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent {event->
                if(event.type==KeyEventType.KeyDown && event.key==Key.Escape) {
                    when {
                        selection.active -> {
                            selection.exit()
                            true
                        }
                        enableTrackSearch && isSearchActive && allowBackToExitSearch -> {
                            exitSearch()
                            true
                        }
                        else -> false
                    }
                } else false
            }
    ) {
        DesktopCollectionHero(
            title = title,
            subtitle = subtitle.ifBlank {
                if (tracks.isEmpty()) emptyHint else "共 ${tracks.size} 首歌曲"
            },
            coverUrl = tracks.firstOrNull()?.coverUrl,
            showCover = tracks.isNotEmpty(),
            playEnabled = tracks.isNotEmpty(),
            playLabel = if (tracks.isEmpty()) "播放全部" else "播放全部 (${tracks.size})",
            onPlayAll = onPlayAll
        ) {
            SmallActionPill(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack)
            if (enableTrackSearch && tracks.isNotEmpty()) {
                SmallActionPill(
                    Icons.Rounded.Search,
                    if (isSearchActive) "退出搜索" else "搜索"
                ) {
                    if (isSearchActive) exitSearch() else isSearchActive = true
                }
            }
            if (hasDownloadableTracks) {
                SmallActionPill(
                    Icons.Rounded.Checklist,
                    if (selection.active) "退出多选" else "多选"
                ) {
                    if (selection.active) selection.exit() else selection.enter()
                }
            }
            if (onEditPlaylist != null) {
                SmallActionPill(Icons.Rounded.Edit, "编辑", onEditPlaylist)
            }
            if (onOpenLocalFiles != null) {
                SmallActionPill(Icons.Rounded.FolderOpen, "导入本地", onOpenLocalFiles)
            }
            if (showScanAction && onScanLocal != null) {
                SmallActionPill(
                    Icons.Rounded.Refresh,
                    if (isLoading) "扫描中…" else "扫描本地"
                ) {
                    if (!isLoading) onScanLocal()
                }
            }
            if (showClearAction && onClearAction != null && tracks.isNotEmpty()) {
                SmallActionPill(Icons.Rounded.DeleteOutline, "清空", onClearAction)
            }
            if (showDeletePlaylistAction && onDeletePlaylist != null) {
                HeroDangerPill(Icons.Rounded.DeleteOutline, "删除歌单") {
                    if (!isDeleting) showDeleteConfirm = true
                }
            }
        }

        if (enableTrackSearch && isSearchActive && tracks.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = lxColors.surfaceElevated,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = lxColors.textTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    text = "搜索歌单内歌曲、歌手或专辑",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = lxColors.textTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge.copy(color = lxColors.textPrimary),
                                cursorBrush = SolidColor(lxColors.accent),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(
                                    onSearch = {
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester)
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            Spacer(Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清除",
                                tint = lxColors.textTertiary,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable { searchQuery = "" }
                            )
                        }
                    }
                }
                TextButton(
                    onClick = { exitSearch() },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.bodyLarge,
                        color = lxColors.accent
                    )
                }
            }
            LaunchedEffect(Unit) {
                searchFocusRequester.requestFocus()
                keyboardController?.show()
            }
        }

        if (selection.active && hasDownloadableTracks && onBatchDownload != null) {
            TrackBatchSelectionBar(
                tracks = displayedTracks.map { it.track },
                selection = selection,
                onDownloadSelected = { chosen ->
                    onBatchDownload(chosen)
                    selection.exit()
                }
            )
        }

        if (tracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(emptyHint, style = MaterialTheme.typography.bodyLarge, color = lxColors.textSecondary)
                    if (showScanAction && onScanLocal != null) {
                        Spacer(Modifier.height(16.dp))
                        Button(
                            onClick = onScanLocal,
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = lxColors.accent,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            )
                        ) {
                            Text("扫描设备本地音乐")
                        }
                    }
                }
            }
        } else {
            val listState = rememberLazyListState()
            LaunchedEffect(normalizedQuery) {
                listState.scrollToItem(0)
            }
            val displayedCurrentTrackIndex = remember(displayedTracks, currentTrackId) {
                currentTrackId?.let { id -> displayedTracks.indexOfFirst { it.track.id == id } } ?: -1
            }
            val extraDockClearance = when {
                displayedTracks.size < 15 -> 0.dp
                displayedCurrentTrackIndex >= 0 -> 114.dp
                else -> 74.dp
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (enableTrackSearch && isSearchActive) Modifier else Modifier)
            ) {
                if (displayedTracks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "未找到匹配的歌曲",
                                style = MaterialTheme.typography.titleMedium,
                                color = lxColors.textPrimary
                            )
                            Text(
                                text = "可尝试更换歌名、歌手或专辑关键词",
                                style = MaterialTheme.typography.bodyMedium,
                                color = lxColors.textSecondary
                            )
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = { searchQuery = "" },
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = lxColors.accent,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                            ) {
                                Text("清空搜索")
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomPadding + extraDockClearance)
                    ) {
                        if (normalizedQuery.isNotEmpty()) {
                            item {
                                Text(
                                    text = "找到 ${displayedTracks.size} 首匹配歌曲 · 点击播放将保留完整歌单队列",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lxColors.textSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 18.dp, vertical = 8.dp)
                                )
                            }
                        }
                        item {
                            DesktopTrackTableHeader()
                        }

                        val visibleTrackList = displayedTracks.map { it.track }
                        itemsIndexed(displayedTracks, key = { _, it -> "${it.track.id}_${it.originalIndex}" }) { visibleIndex, item ->
                            val canSelect = hasDownloadableTracks && !item.track.isLocal && item.track.source != MusicSource.HTTPS
                            TrackListItem(
                                track = item.track,
                                isCurrent = item.track.id == currentTrackId,
                                isPlaying = isPlaying && item.track.id == currentTrackId,
                                indexLabel = item.originalIndex + 1,
                                showAlbumColumn = true,
                                selectionMode = selection.active,
                                isSelected = item.track.id in selection.selectedIds,
                                onCtrlClick = if (canSelect) ({ selection.toggle(item.track.id, visibleIndex) }) else null,
                                onShiftClick = if (canSelect) ({ selection.selectRange(visibleTrackList, visibleIndex) }) else null,
                                onClick = {
                                    if (selection.active) {
                                        if (canSelect) selection.toggle(item.track.id, visibleIndex)
                                    } else {
                                        if (isSearchActive) {
                                            focusManager.clearFocus(force = true)
                                            keyboardController?.hide()
                                        }
                                        onPlayTrackAt(item.originalIndex)
                                    }
                                },
                                onMoreClick = { onTrackMore(item.track) }
                            )
                        }
                    }

                    TrackListFastScroller(
                        listState = listState,
                        trackCount = displayedTracks.size,
                        headerItemCount = if (normalizedQuery.isEmpty()) 1 else 2,
                        currentTrackIndex = displayedCurrentTrackIndex,
                        bottomPadding = bottomPadding,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    if (showDeleteConfirm && onDeletePlaylist != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除歌单", style = MaterialTheme.typography.titleLarge) },
            text = { Text("确定要删除歌单「$title」吗？此操作不可撤销。", style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!isDeleting) {
                            isDeleting = true
                            showDeleteConfirm = false
                            onDeletePlaylist()
                        }
                    }
                ) {
                    Text("删除", color = lxColors.danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("取消") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DownloadsDetailScreen(
    records: List<DownloadRecord>,
    currentTrackId: String?,
    isPlaying: Boolean,
    bottomPadding: Dp,
    onBack: () -> Unit,
    onPlayTrack: (Track) -> Unit,
    onPlayAllCompleted: ((List<Track>) -> Unit)? = null,
    onRetryDownload: ((Track) -> Unit)? = null,
    onDeleteDownload: (String) -> Unit
) {
    val lxColors = LocalLxColors.current
    val completedTracks = remember(records) {
        records.filter { it.status == DownloadStatus.COMPLETED }.map { it.track }
    }

    val heroCover = completedTracks.firstOrNull()?.coverUrl
        ?: records.firstOrNull()?.track?.coverUrl

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        DesktopCollectionHero(
            title = "离线下载",
            subtitle = "已完成 ${completedTracks.size} 首 · 离线播放零流量",
            coverUrl = heroCover,
            showCover = records.isNotEmpty(),
            playEnabled = completedTracks.isNotEmpty() && onPlayAllCompleted != null,
            playLabel = if (completedTracks.isEmpty()) "播放全部" else "播放全部 (${completedTracks.size})",
            onPlayAll = { if (completedTracks.isNotEmpty()) onPlayAllCompleted?.invoke(completedTracks) }
        ) {
            SmallActionPill(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack)
        }

        if (records.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                Text("暂无离线下载曲目", color = lxColors.textSecondary)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = bottomPadding)
            ) {
                item {
                    DesktopTrackTableHeader()
                }
                itemsIndexed(records, key = { _, r -> r.trackId }) { index, record ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = record.status == DownloadStatus.COMPLETED || (record.status == DownloadStatus.FAILED && onRetryDownload != null)) {
                                if (record.status == DownloadStatus.COMPLETED) {
                                    onPlayTrack(record.track)
                                } else if (record.status == DownloadStatus.FAILED) {
                                    onRetryDownload?.invoke(record.track)
                                }
                            }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.width(28.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            Text(
                                text = (index + 1).toString(),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = if (index < 3) lxColors.accent else lxColors.textTertiary
                            )
                        }
                        AlbumArtwork(url = record.track.coverUrl, contentDescription = null, size = 48.dp, cornerRadius = 11.dp)
                        Spacer(Modifier.width(13.dp))
                        Column(modifier = Modifier.weight(1.35f)) {
                            Text(
                                text = record.track.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (record.trackId == currentTrackId) lxColors.accent else lxColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            val statusText = when (record.status) {
                                DownloadStatus.QUEUED -> "等待中…"
                                DownloadStatus.DOWNLOADING -> if(record.totalBytes>0)
                                    "下载中 ${(record.progress * 100).toInt()}%"
                                else if(record.transferredBytes>0) "下载中 · 已接收 "+FormatUtils.formatSize(record.transferredBytes)
                                else "正在下载…"
                                DownloadStatus.COMPLETED -> "${record.track.artist} · ${record.quality.badge} · ${FormatUtils.formatSize(record.totalBytes)}"
                                DownloadStatus.FAILED -> "失败：${record.errorMessage ?: "点击重试"}"
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (record.status == DownloadStatus.FAILED) lxColors.danger else lxColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (record.status == DownloadStatus.DOWNLOADING) {
                                Spacer(Modifier.height(6.dp))
                                if(record.totalBytes<=0) LinearProgressIndicator(
                                    modifier=Modifier.fillMaxWidth().padding(top=6.dp).height(3.dp).clip(RoundedCornerShape(50)),
                                    color=lxColors.accent,trackColor=lxColors.hairline
                                ) else LinearProgressIndicator(
                                    progress = { record.progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(50)),
                                    color = lxColors.accent,
                                    trackColor = lxColors.hairline
                                )
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Text(
                            text = record.track.album.ifBlank { record.track.source.displayName },
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(0.85f)
                        )
                        Box(
                            modifier = Modifier.width(52.dp),
                            contentAlignment = Alignment.CenterEnd
                        ) {
                            Text(
                                text = record.track.formattedDuration,
                                style = MaterialTheme.typography.bodyMedium,
                                color = lxColors.textTertiary,
                                maxLines = 1,
                                textAlign = TextAlign.End
                            )
                        }
                        if (record.status == DownloadStatus.FAILED && onRetryDownload != null) {
                            IconButton(
                                onClick = { onRetryDownload(record.track) },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "重试下载", tint = lxColors.accent, modifier = Modifier.size(20.dp))
                            }
                        }
                        IconButton(
                            onClick = { onDeleteDownload(record.trackId) },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除下载", tint = lxColors.textTertiary, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DesktopCollectionHero(
    title: String,
    subtitle: String,
    coverUrl: String?,
    showCover: Boolean,
    playEnabled: Boolean,
    playLabel: String,
    onPlayAll: () -> Unit,
    actions: @Composable () -> Unit
) {
    val lxColors = LocalLxColors.current
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 18.dp)
    ) {
        val wide = maxWidth >= 540.dp
        val cover: @Composable () -> Unit = {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .shadow(14.dp, RoundedCornerShape(16.dp), clip = false)
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                lxColors.accent.copy(alpha = 0.45f),
                                lxColors.surfaceElevated
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (showCover) {
                    AlbumArtwork(
                        url = coverUrl,
                        contentDescription = title,
                        size = 132.dp,
                        cornerRadius = 16.dp
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.LibraryMusic,
                        contentDescription = null,
                        tint = lxColors.accent,
                        modifier = Modifier.size(48.dp)
                    )
                }
            }
        }
        val info: @Composable () -> Unit = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = lxColors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = lxColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(14.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onPlayAll,
                        enabled = playEnabled,
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = lxColors.accent,
                            contentColor = onPrimaryColor
                        ),
                        contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = playLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }
                    actions()
                }
            }
        }
        if (wide) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                cover()
                Spacer(Modifier.width(24.dp))
                Box(modifier = Modifier.weight(1f)) { info() }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                cover()
                info()
            }
        }
    }
}

@Composable
private fun HeroDangerPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val lxColors = LocalLxColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = lxColors.danger.copy(alpha = 0.14f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = null, tint = lxColors.danger, modifier = Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = lxColors.danger)
        }
    }
}

@Composable
private fun DesktopTrackTableHeader() {
    val lxColors = LocalLxColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "#",
                style = MaterialTheme.typography.labelSmall,
                color = lxColors.textTertiary,
                modifier = Modifier.width(28.dp)
            )
            Spacer(Modifier.width(61.dp))
            Text(
                text = "歌曲",
                style = MaterialTheme.typography.labelSmall,
                color = lxColors.textTertiary,
                modifier = Modifier.weight(1.35f)
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = "专辑 / 来源",
                style = MaterialTheme.typography.labelSmall,
                color = lxColors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.85f)
            )
            Text(
                text = "时长",
                style = MaterialTheme.typography.labelSmall,
                color = lxColors.textTertiary,
                textAlign = TextAlign.End,
                modifier = Modifier.width(52.dp)
            )
            Spacer(Modifier.width(34.dp))
        }
        HorizontalDivider(color = lxColors.hairline)
    }
}
