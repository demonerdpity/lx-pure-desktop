package com.lxpure.music.ui.components
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.VerticalAlignBottom
import androidx.compose.material.icons.rounded.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserPlaylist
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPurePalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun MiniEqualizerIndicator(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier
) {
    val animationsActive = LocalAnimationsActive.current
    val bar1: Float
    val bar2: Float
    val bar3: Float
    if (isPlaying && animationsActive) {
        val transition = rememberInfiniteTransition(label = "eq")
        bar1 = transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b1"
        ).value
        bar2 = transition.animateFloat(
            initialValue = 0.9f,
            targetValue = 0.3f,
            animationSpec = infiniteRepeatable(tween(540, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b2"
        ).value
        bar3 = transition.animateFloat(
            initialValue = 0.4f,
            targetValue = 0.85f,
            animationSpec = infiniteRepeatable(tween(360, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "b3"
        ).value
    } else {
        bar1 = 0.35f
        bar2 = 0.55f
        bar3 = 0.35f
    }

    Row(
        modifier = modifier.height(14.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(bar1, bar2, bar3).forEach { fraction ->
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .fillMaxHeight(fraction)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )
        }
    }
}

@Composable
fun FloatingMiniPlayer(
    state: PlayerState,
    progressFlow: StateFlow<PlaybackProgress>,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenQueue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val track = state.currentTrack ?: return
    val lxColors = LocalLxColors.current
    val density = LocalDensity.current
    val swipeTriggerPx = remember(density) { with(density) { 54.dp.toPx() } }
    val swipeClampPx = remember(density) { with(density) { 52.dp.toPx() } }
    val liveProgress by progressFlow.collectAsState()
    var rawDragPx by remember { mutableFloatStateOf(0f) }
    var visualDragOffset by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(track.id) {
        rawDragPx = 0f
        visualDragOffset = 0f
    }
    val currentOnNext by rememberUpdatedState(onNext)
    val currentOnPrevious by rememberUpdatedState(onPrevious)
    val animatedOffset by animateFloatAsState(
        targetValue = visualDragOffset,
        animationSpec = spring(stiffness = 500f, dampingRatio = 0.8f),
        label = "miniSwipe"
    )

    val effectiveDuration = liveProgress.durationMs.takeIf { it > 0L } ?: state.durationMs
    val progress = if (effectiveDuration > 0L && !(state.isBuffering && liveProgress.positionMs == 0L)) {
        (liveProgress.positionMs.toFloat() / effectiveDuration.toFloat()).coerceIn(0f, 1f)
    } else 0f

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (maxWidth >= 720.dp) {
            DesktopPlaybackDock(
                track = track,
                state = state,
                liveProgress = liveProgress,
                effectiveDuration = effectiveDuration,
                progress = progress,
                lxColors = lxColors,
                onExpand = onExpand,
                onTogglePlayPause = onTogglePlayPause,
                onNext = onNext,
                onPrevious = onPrevious,
                onOpenQueue = onOpenQueue
            )
        } else {
        Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .pointerInput(swipeTriggerPx, swipeClampPx) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        when {
                            rawDragPx < -swipeTriggerPx -> currentOnNext()
                            rawDragPx > swipeTriggerPx -> currentOnPrevious()
                        }
                        rawDragPx = 0f
                        visualDragOffset = 0f
                    },
                    onDragCancel = {
                        rawDragPx = 0f
                        visualDragOffset = 0f
                    },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        rawDragPx += delta
                        visualDragOffset = (rawDragPx * 0.45f).coerceIn(-swipeClampPx, swipeClampPx)
                    }
                )
            }
            .graphicsLayer { translationX = animatedOffset },
        shape = RoundedCornerShape(20.dp),
        color = if (lxColors.isDark) Color(0xF2151924) else Color(0xFAFFFFFF),
        border = BorderStroke(0.9.dp, lxColors.hairline),
        shadowElevation = if (lxColors.isDark) 12.dp else 6.dp
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Dedicated tap zone for expanding the full-screen player (prevents gap fall-through near transport buttons)
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(onClickLabel = "展开播放器", onClick = onExpand)
                        .padding(end = 6.dp, top = 2.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AlbumArtwork(
                        url = track.coverUrl,
                        contentDescription = null,
                        size = 40.dp,
                        cornerRadius = 10.dp
                    )

                    Spacer(Modifier.width(9.dp))

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = track.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(1.dp))
                        val activeIdx = remember(state.lyrics, liveProgress.positionMs) {
                            state.lyrics.activeIndexAt(liveProgress.positionMs)
                        }
                        val activeLine = state.lyrics.lines.getOrNull(activeIdx)?.text
                        Text(
                            text = if (state.isPlaying && !activeLine.isNullOrBlank()) activeLine else track.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = lxColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val boundaryTint = lxColors.textPrimary.copy(alpha = if (lxColors.isDark) 0.36f else 0.45f)
                val playButtonBg = if (lxColors.isDark) {
                    Color.White.copy(alpha = 0.11f)
                } else {
                    lxColors.accentSoft
                }
                val playButtonBorder = if (lxColors.isDark) {
                    lxColors.hairline
                } else {
                    lxColors.accent.copy(alpha = 0.22f)
                }
                val dividerColor = if (lxColors.isDark) {
                    lxColors.hairline
                } else {
                    lxColors.textPrimary.copy(alpha = 0.14f)
                }
                val nextA11yLabel = if (state.canSkipNext) "下一首" else "下一首（重新播放当前曲目）"

                // Previous Track
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics {
                            contentDescription = if (state.canSkipPrevious) "上一首" else "上一首（重新播放当前曲目）"
                        }
                        .clickable(role = Role.Button, onClick = onPrevious),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = null,
                        tint = if (state.canSkipPrevious) lxColors.textPrimary else boundaryTint,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Spacer(Modifier.width(2.dp))

                // Play / Pause focal circular control (44dp vertical hit area wrapping 36dp visual circle)
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .semantics {
                            contentDescription = when {
                                state.isBuffering -> "正在缓冲，点击暂停"
                                state.isPlaying -> "暂停"
                                else -> "播放"
                            }
                        }
                        .clickable(role = Role.Button, onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(playButtonBg)
                            .border(0.6.dp, playButtonBorder, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        if (state.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = lxColors.accent
                            )
                        } else {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = if (lxColors.isDark) lxColors.textPrimary else lxColors.accent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.width(2.dp))

                // Next Track
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics { contentDescription = nextA11yLabel }
                        .clickable(role = Role.Button, onClick = onNext),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = null,
                        tint = if (state.canSkipNext) lxColors.textPrimary else boundaryTint,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Spacer(Modifier.width(3.dp))

                // Subtle divider separating transport controls from queue list
                Box(
                    modifier = Modifier
                        .width(0.8.dp)
                        .height(16.dp)
                        .background(dividerColor)
                )

                Spacer(Modifier.width(2.dp))

                // Playback Queue
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics { contentDescription = "播放队列" }
                        .clickable(role = Role.Button, onClick = onOpenQueue),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                        contentDescription = null,
                        tint = lxColors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Ultra-thin progress ribbon at the bottom of the capsule
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(lxColors.hairline)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(lxColors.accent)
                )
            }
        }
        }
    }
    }
}

@Composable
private fun DesktopPlaybackDock(
    track: Track,
    state: PlayerState,
    liveProgress: PlaybackProgress,
    effectiveDuration: Long,
    progress: Float,
    lxColors: LxPurePalette,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onOpenQueue: () -> Unit
) {
    Column(Modifier.fillMaxWidth().background(lxColors.surface)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(lxColors.hairline))
        Box(Modifier.fillMaxWidth().height(2.5.dp).background(lxColors.hairline)) {
            Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(lxColors.accent))
        }
        Row(
            modifier = Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val infoInteraction = remember { MutableInteractionSource() }
            val infoHovered by infoInteraction.collectIsHoveredAsState()
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (infoHovered) lxColors.hairline else Color.Transparent)
                    .clickable(interactionSource = infoInteraction, indication = null,
                        onClickLabel = "展开播放器", onClick = onExpand)
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AlbumArtwork(
                    url = track.coverUrl,
                    contentDescription = null,
                    size = 46.dp,
                    cornerRadius = 8.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = lxColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            val boundaryTint = lxColors.textPrimary.copy(alpha = if (lxColors.isDark) 0.36f else 0.45f)
            val playIconTint = if (lxColors.isDark) Color(0xFF0B1220) else Color.White
            val nextA11yLabel = if (state.canSkipNext) "下一首" else "下一首（重新播放当前曲目）"

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                DockIconButton(
                    icon = Icons.Rounded.SkipPrevious,
                    contentDescription = if (state.canSkipPrevious) "上一首" else "上一首（重新播放当前曲目）",
                    tint = if (state.canSkipPrevious) lxColors.textPrimary else boundaryTint,
                    lxColors = lxColors,
                    onClick = onPrevious
                )

                val playInteraction = remember { MutableInteractionSource() }
                val playHovered by playInteraction.collectIsHoveredAsState()
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .clickable(interactionSource = playInteraction, indication = null,
                            role = Role.Button, onClick = onTogglePlayPause)
                        .semantics {
                            contentDescription = when {
                                state.isBuffering -> "正在缓冲，点击暂停"
                                state.isPlaying -> "暂停"
                                else -> "播放"
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(lxColors.accent.copy(alpha = if (playHovered) 0.86f else 1f)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (state.isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = playIconTint
                            )
                        } else {
                            Icon(
                                imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = playIconTint,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }

                DockIconButton(
                    icon = Icons.Rounded.SkipNext,
                    contentDescription = nextA11yLabel,
                    tint = if (state.canSkipNext) lxColors.textPrimary else boundaryTint,
                    lxColors = lxColors,
                    onClick = onNext
                )

                Spacer(Modifier.width(6.dp))
                Text(
                    text = formatDuration(liveProgress.positionMs) + " / " + formatDuration(effectiveDuration),
                    style = MaterialTheme.typography.labelSmall,
                    color = lxColors.textTertiary,
                    maxLines = 1
                )
            }

            Row(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                DockIconButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "播放队列",
                    tint = lxColors.textSecondary,
                    lxColors = lxColors,
                    onClick = onOpenQueue
                )
                Spacer(Modifier.width(2.dp))
                DockIconButton(
                    icon = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "展开播放器",
                    tint = lxColors.textSecondary,
                    lxColors = lxColors,
                    onClick = onExpand
                )
            }
        }
    }
}

@Composable
private fun DockIconButton(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    lxColors: LxPurePalette,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (hovered) lxColors.hairline else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp)
        )
    }
}

private fun formatDuration(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000
    return "%02d:%02d".format(totalSec / 60, totalSec % 60)
}
