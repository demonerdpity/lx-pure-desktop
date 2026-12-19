package com.lxpure.music.ui.karaoke

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.karaoke.KaraokePlaylistItem
import com.lxpure.music.core.karaoke.KaraokeQueueItemStatus
import com.lxpure.music.core.karaoke.KaraokeQueueProgress
import com.lxpure.music.core.karaoke.karaokeStemKey
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.SmallActionPill
import com.lxpure.music.ui.theme.LocalLxColors
import kotlin.math.roundToInt

/** Desktop「卡拉OK歌单」: songs queued in the background for stem preparation, click to sing instantly. */
@Composable
internal fun DesktopKaraokePlaylistPane(
    items: List<KaraokePlaylistItem>,
    statuses: Map<String, KaraokeQueueProgress>,
    onBack: () -> Unit,
    onSing: (KaraokePlaylistItem) -> Unit,
    onRemove: (KaraokePlaylistItem) -> Unit,
    onSyncOrRetry: () -> Unit,
) {
    val lxColors = LocalLxColors.current
    val readyCount = items.count { item ->
        val status = statuses[karaokeStemKey(item.songKey, item.durationMs)]?.status
        status == KaraokeQueueItemStatus.READY_LOCAL ||
            status == KaraokeQueueItemStatus.READY_CLOUD ||
            (status == null && item.stemReady)
    }
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 18.dp)
        ) {
            val wide = maxWidth >= 620.dp
            val titleBlock: @Composable () -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .shadow(10.dp, RoundedCornerShape(16.dp), clip = false)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(lxColors.accent.copy(alpha = 0.45f), lxColors.surfaceElevated)
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = lxColors.accent,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    Spacer(Modifier.width(16.dp))
                    Column {
                        Text(
                            text = "卡拉OK歌单",
                            style = MaterialTheme.typography.headlineMedium,
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "加入即自动后台排队解析 · 共 ${items.size} 首 · $readyCount 首已就绪",
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            val actions: @Composable () -> Unit = {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmallActionPill(Icons.AutoMirrored.Rounded.ArrowBack, "返回", onBack)
                    SmallActionPill(Icons.Rounded.Refresh, "同步/解析未就绪", onSyncOrRetry)
                }
            }
            if (wide) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { titleBlock() }
                    Spacer(Modifier.width(12.dp))
                    actions()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    titleBlock()
                    actions()
                }
            }
        }
        HorizontalDivider(color = lxColors.hairline)
        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(lxColors.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = lxColors.accent,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = "卡拉OK歌单还是空的",
                        style = MaterialTheme.typography.titleMedium,
                        color = lxColors.textPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "在任意歌曲的 ⋯ 菜单中点击『加入卡拉OK歌单』，就会自动后台排队解析伴奏",
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 10.dp)
            ) {
                items(items, key = { it.songKey }) { item ->
                    val stemKey = karaokeStemKey(item.songKey, item.durationMs)
                    KaraokePlaylistRow(
                        item = item,
                        status = statuses[stemKey],
                        onSing = { onSing(item) },
                        onRemove = { onRemove(item) },
                        onRetry = onSyncOrRetry
                    )
                }
            }
        }
    }
}

@Composable
private fun KaraokePlaylistRow(
    item: KaraokePlaylistItem,
    status: KaraokeQueueProgress?,
    onSing: () -> Unit,
    onRemove: () -> Unit,
    onRetry: () -> Unit,
) {
    val lxColors = LocalLxColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (hovered) lxColors.textPrimary.copy(alpha = 0.05f) else Color.Transparent)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onSing)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AlbumArtwork(
            url = item.coverUrl.takeIf { it.isNotBlank() },
            contentDescription = item.title,
            size = 48.dp,
            cornerRadius = 11.dp
        )
        Spacer(Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = lxColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            val subtitle = buildString {
                append(item.artist)
                if (item.album.isNotBlank()) {
                    append(" · ")
                    append(item.album)
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = lxColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            KaraokePlaylistStatus(item = item, status = status, onRetry = onRetry)
        }
        Spacer(Modifier.width(10.dp))
        Button(
            onClick = onSing,
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = lxColors.accent,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            modifier = Modifier.height(34.dp)
        ) {
            Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(15.dp))
            Spacer(Modifier.width(5.dp))
            Text(
                text = "开唱",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
            )
        }
        Spacer(Modifier.width(2.dp))
        IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "移出卡拉OK歌单",
                tint = lxColors.textSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun KaraokePlaylistStatus(
    item: KaraokePlaylistItem,
    status: KaraokeQueueProgress?,
    onRetry: () -> Unit,
) {
    val lxColors = LocalLxColors.current
    val effective = status ?: KaraokeQueueProgress(
        status = if (item.stemReady) KaraokeQueueItemStatus.READY_CLOUD else KaraokeQueueItemStatus.PENDING,
        progress = 0f,
        detail = ""
    )
    when (effective.status) {
        KaraokeQueueItemStatus.READY_LOCAL -> KaraokeStatusChip("✅ 本机已就绪", lxColors.success)
        KaraokeQueueItemStatus.READY_CLOUD -> KaraokeStatusChip("☁️ 云端已就绪（秒开）", lxColors.accent)
        KaraokeQueueItemStatus.QUEUED, KaraokeQueueItemStatus.PENDING ->
            KaraokeStatusChip("排队中", lxColors.textSecondary)
        KaraokeQueueItemStatus.PREPARING -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val fraction = effective.progress.coerceIn(0f, 1f)
            KaraokeStatusChip("解析中 ${(fraction * 100).roundToInt()}%", lxColors.accent)
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier
                    .width(84.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50)),
                color = lxColors.accent,
                trackColor = lxColors.accent.copy(alpha = 0.18f)
            )
            if (effective.detail.isNotBlank()) {
                Text(
                    text = effective.detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = lxColors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }
        KaraokeQueueItemStatus.FAILED ->
            KaraokeStatusChip("失败·重试", lxColors.danger, onClick = onRetry)
    }
}

@Composable
private fun KaraokeStatusChip(
    text: String,
    color: Color,
    onClick: (() -> Unit)? = null,
) {
    val content: @Composable () -> Unit = {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
            maxLines = 1,
            softWrap = false
        )
    }
    if (onClick != null) {
        Surface(onClick = onClick, shape = RoundedCornerShape(50), color = color.copy(alpha = 0.14f)) {
            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) { content() }
        }
    } else {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(color.copy(alpha = 0.14f))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        ) { content() }
    }
}
