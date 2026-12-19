package com.lxpure.music.ui.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.ArtistRowLayoutPlanner
import com.lxpure.music.domain.model.AudioQuality
import kotlin.math.abs
import kotlin.math.ceil
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.LyricLine
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiSource
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.components.LocalAnimationsActive
import com.lxpure.music.ui.components.MiniEqualizerIndicator
import com.lxpure.music.ui.components.SyncDialogSystemBars
import com.lxpure.music.ui.theme.FluidAmbientBackground
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPurePalette

private enum class WidePlayerMode(val label: String) {
    SPLIT("双栏"),
    COVER("封面"),
    ALBUM_ARTIST("专辑/作者")
}

@Immutable
private data class ArtistPickerData(
    val trackTitle: String,
    val album: String,
    val artists: List<String>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerScreen(
    state: PlayerState,
    progressFlow: StateFlow<PlaybackProgress>,
    isFavorite: Boolean,
    downloadRecord: DownloadRecord?,
    preferredQuality: AudioQuality,
    fluidAmbientEnabled: Boolean,
    showTranslationDefault: Boolean,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onSeek: (Long) -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: (Track) -> Unit,
    onAddToPlaylist: (Track) -> Unit,
    onDownload: (Track) -> Unit,
    onOpenQueue: () -> Unit,
    onSelectQuality: (AudioQuality) -> Unit,
    onSetSleepTimer: (Int?) -> Unit,
    readySources: List<UserApiSource> = emptyList(),
    onSelectSource: (String) -> Unit = {},
    onSwitchAlternateSource: () -> Unit = {},
    isExpanded: Boolean = true,
    onArtistClick: (String) -> Unit = {},
    onAlbumClick: (Track) -> Unit = {},
    onOpenKaraoke: (() -> Unit)? = null
) {
    val track = state.currentTrack ?: return
    val liveProgress by progressFlow.collectAsState()
    val effectiveDurationMs = liveProgress.durationMs.takeIf { it > 0L } ?: state.durationMs
    val activeLyricIndex = remember(state.lyrics, liveProgress.positionMs) {
        state.lyrics.activeIndexAt(liveProgress.positionMs)
    }
    var showLyrics by remember { mutableStateOf(false) }
    var wideMode by remember { mutableStateOf(WidePlayerMode.SPLIT) }
    var lastNonCoverMode by remember { mutableStateOf(WidePlayerMode.SPLIT) }
    var showTranslation by remember(showTranslationDefault) { mutableStateOf(showTranslationDefault) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showSleepSheet by remember { mutableStateOf(false) }
    var artistPickerData by remember { mutableStateOf<ArtistPickerData?>(null) }
    val openArtistPicker: (List<String>) -> Unit = remember(track.title, track.album, isExpanded) {
        { parsedArtists ->
            if (isExpanded) {
                artistPickerData = ArtistPickerData(
                    trackTitle = track.title,
                    album = track.album.replace(Regex("[\\r\\n]+"), " ").trim(),
                    artists = parsedArtists
                )
            }
        }
    }

    LaunchedEffect(isExpanded) {
        if (!isExpanded) {
            artistPickerData = null
            showQualitySheet = false
            showSleepSheet = false
        }
    }

    var isDraggingSlider by remember { mutableStateOf(false) }
    var sliderDragMs by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(track.id) {
        isDraggingSlider = false
        sliderDragMs = 0f
    }

    val currentOnCollapse by rememberUpdatedState(onCollapse)
    val animationsActive = LocalAnimationsActive.current

    val artworkScale by animateFloatAsState(
        targetValue = if (state.isPlaying || !animationsActive) 1.0f else 0.94f,
        animationSpec = if (animationsActive) spring(dampingRatio = 0.72f, stiffness = 300f) else snap(),
        label = "artworkScale"
    )

    // Non-clickable Surface + pointerInput blocks all unhandled taps/drags (e.g. on song title,
    // artist/album lines, or margins) from passing through to underlying track lists behind the overlay.
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {},
        color = Color(0xFF090B10)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val widePlayer = maxWidth >= 780.dp
            FluidAmbientBackground(
                palette = state.ambientPalette,
                enabled = fluidAmbientEnabled,
                immersive = true
            )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Drag-to-collapse top header
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(Unit) {
                        var totalDrag = 0f
                        detectVerticalDragGestures(
                            onDragEnd = {
                                if (totalDrag > 90f) currentOnCollapse()
                                totalDrag = 0f
                            },
                            onDragCancel = {
                                totalDrag = 0f
                            },
                            onVerticalDrag = { _, delta ->
                                totalDrag = (totalDrag + delta).coerceAtLeast(0f)
                            }
                        )
                    }
                    .padding(top = 8.dp, bottom = 6.dp)
            ) {
                if (!widePlayer) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .width(38.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.28f))
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (widePlayer) 34.dp else 12.dp)
                        .heightIn(min = 48.dp)
                ) {
                    IconButton(
                        onClick = onCollapse,
                        modifier = Modifier.align(Alignment.CenterStart)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "收起播放页",
                            tint = Color.White.copy(alpha = 0.85f),
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    if (widePlayer) {
                        WideModeSwitcher(
                            selected = wideMode,
                            onSelect = { next ->
                                if (next != WidePlayerMode.COVER) lastNonCoverMode = next
                                wideMode = next
                            },
                            modifier = Modifier.align(Alignment.Center)
                        )
                    } else {
                        // Minimalist source & quality badge pill
                        PlayerSourceBadge(
                            state = state,
                            track = track,
                            onClick = { if (!track.isLocal) showQualitySheet = true },
                            modifier = Modifier.align(Alignment.Center)
                        )
                    }

                    Row(
                        modifier = Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (widePlayer) {
                            PlayerSourceBadge(
                                state = state,
                                track = track,
                                onClick = { if (!track.isLocal) showQualitySheet = true }
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        if (onOpenKaraoke != null) {
                            Surface(
                                onClick = onOpenKaraoke,
                                shape = RoundedCornerShape(50),
                                color = Color.White.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Mic,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "K歌",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White
                                    )
                                }
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        IconButton(onClick = { showSleepSheet = true }) {
                            Icon(
                                imageVector = Icons.Rounded.Bedtime,
                                contentDescription = "睡眠定时",
                                tint = if (liveProgress.sleepTimerRemainingMs != null) {
                                    Color(0xFF38BDF8)
                                } else {
                                    Color.White.copy(alpha = 0.72f)
                                },
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            // The original artwork, lyrics, metadata and transport rearrange horizontally only
            // for wide windows. The visual treatment, gestures and controls below are unchanged.
            val stage: @Composable (Modifier) -> Unit = { slot ->
            // Center Stage: Seamless toggle between Floating Cover & Immersive Lyrics
            Box(
                modifier = slot,
                contentAlignment = Alignment.Center
            ) {
                AnimatedContent(
                    targetState = showLyrics,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "coverLyricSwitch"
                ) { lyricsVisible ->
                    if (!lyricsVisible) {
                        BoxWithConstraints(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            val artSize = minOf(
                                maxWidth * 0.84f,
                                (maxHeight - 54.dp).coerceAtLeast(110.dp)
                            )
                            val teaserGap = if (maxHeight < 280.dp) 12.dp else 24.dp
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(artSize)
                                        .scale(artworkScale)
                                        .shadow(
                                            elevation = 32.dp,
                                            shape = RoundedCornerShape(26.dp),
                                            ambientColor = Color.Black.copy(alpha = 0.65f),
                                            spotColor = Color.Black.copy(alpha = 0.65f)
                                        )
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null
                                        ) { showLyrics = true }
                                ) {
                                    AlbumArtwork(
                                        url = track.coverUrl,
                                        contentDescription = track.title,
                                        size = 340.dp,
                                        cornerRadius = 26.dp,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                Spacer(Modifier.height(teaserGap))

                                // Live single-line lyric teaser right under the cover
                                val currentLine = state.lyrics.lines.getOrNull(activeLyricIndex)?.text
                                Text(
                                    text = currentLine ?: if (state.isLoadingLyrics) "正在匹配歌词…" else "轻点封面查看沉浸歌词",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = if (currentLine != null) 0.84f else 0.50f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showLyrics = true }
                                        .padding(horizontal = 8.dp)
                                )
                            }
                        }
                    } else {
                        ImmersiveLyricsView(
                            state = state,
                            activeIdx = activeLyricIndex,
                            showTranslation = showTranslation,
                            onSeekTo = onSeek,
                            onTapEmpty = { showLyrics = false },
                            modifier = Modifier.fillMaxSize(),
                            positionMs = liveProgress.positionMs
                        )
                    }
                }
            }

            }
            // Minimalist Capsule Progress Scrubber (replaces heavy default M3 Slider)
            val progressSection: @Composable () -> Unit = {
                val duration = effectiveDurationMs.coerceAtLeast(1L)
                val displayPos = if (isDraggingSlider) sliderDragMs.toLong() else liveProgress.positionMs
                val progressFraction = (displayPos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

                MinimalCapsuleProgressBar(
                    trackKey = track.id,
                    progress = progressFraction,
                    isDragging = isDraggingSlider,
                    onScrubStart = { fraction ->
                        isDraggingSlider = true
                        sliderDragMs = (fraction * duration).coerceIn(0f, duration.toFloat())
                    },
                    onScrub = { fraction ->
                        isDraggingSlider = true
                        sliderDragMs = (fraction * duration).coerceIn(0f, duration.toFloat())
                    },
                    onScrubEnd = { fraction ->
                        val target = (fraction * duration).toLong().coerceIn(0L, duration)
                        isDraggingSlider = false
                        if (effectiveDurationMs > 0L) {
                            onSeek(target)
                        }
                    },
                    onScrubCancel = {
                        isDraggingSlider = false
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatTime(displayPos),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                    liveProgress.sleepTimerRemainingMs?.let { remaining ->
                        Text(
                            text = "定时 ${formatTime(remaining)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color(0xFF38BDF8)
                        )
                    }
                    Text(
                        text = formatTime(effectiveDurationMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
            }

            // Core Transport Controls
            val coreControls: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val nextA11yLabel = if (state.canSkipNext) "下一首" else "下一首（重新播放当前曲目）"

                    IconButton(onClick = onCycleRepeat) {
                        val modeIcon = when (state.repeatMode) {
                            RepeatMode.LIST_LOOP -> Icons.Rounded.Repeat
                            RepeatMode.SEQUENTIAL -> Icons.AutoMirrored.Rounded.PlaylistPlay
                            RepeatMode.SHUFFLE -> Icons.Rounded.Shuffle
                            RepeatMode.SINGLE_LOOP -> Icons.Rounded.RepeatOne
                        }
                        Icon(
                            imageVector = modeIcon,
                            contentDescription = state.repeatMode.label,
                            tint = Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    IconButton(onClick = onPrevious, modifier = Modifier.size(50.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = if (state.canSkipPrevious) "上一首" else "上一首（重新播放当前曲目）",
                            tint = if (state.canSkipPrevious) Color.White else Color.White.copy(alpha = 0.44f),
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    Surface(
                        onClick = onTogglePlayPause,
                        shape = CircleShape,
                        color = Color.White,
                        contentColor = Color(0xFF0A0B0F),
                        modifier = Modifier
                            .size(66.dp)
                            .semantics {
                                contentDescription = when {
                                    state.isBuffering -> "正在缓冲，点击暂停"
                                    state.isPlaying -> "暂停"
                                    else -> "播放"
                                }
                            },
                        shadowElevation = 10.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.isBuffering) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.6.dp,
                                    color = Color(0xFF0A0B0F)
                                )
                            } else {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(36.dp)
                                )
                            }
                        }
                    }

                    IconButton(onClick = onNext, modifier = Modifier.size(50.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = nextA11yLabel,
                            tint = if (state.canSkipNext) Color.White else Color.White.copy(alpha = 0.44f),
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    IconButton(onClick = onOpenQueue) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                            contentDescription = "播放队列",
                            tint = Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.size(25.dp)
                        )
                    }
                }
            }

            val transport: @Composable () -> Unit = {
            // Track Meta + Favorite Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    PlayerArtistAlbumRow(
                        rawArtist = track.artist,
                        structuredArtists = track.artistNames,
                        album = track.album,
                        onArtistClick = onArtistClick,
                        onOpenArtistPicker = openArtistPicker,
                        onAlbumClick = { onAlbumClick(track) }
                    )
                }

                IconButton(onClick = { onToggleFavorite(track) }) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "喜欢",
                        tint = if (isFavorite) Color(0xFFFB7185) else Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.size(26.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            progressSection()

            Spacer(Modifier.height(14.dp))

            coreControls()

            Spacer(Modifier.height(14.dp))

            // Minimalist Bottom Utility Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val lyricsModeActive = if (widePlayer) wideMode == WidePlayerMode.SPLIT else showLyrics
                IconButton(onClick = {
                    if (widePlayer) {
                        val nextMode = if (wideMode == WidePlayerMode.SPLIT) WidePlayerMode.COVER else WidePlayerMode.SPLIT
                        if (nextMode != WidePlayerMode.COVER) lastNonCoverMode = nextMode
                        wideMode = nextMode
                    } else {
                        showLyrics = !showLyrics
                    }
                }) {
                    Icon(
                        imageVector = Icons.Rounded.Lyrics,
                        contentDescription = "歌词",
                        tint = if (lyricsModeActive) Color.White else Color.White.copy(alpha = 0.55f),
                        modifier = Modifier.size(22.dp)
                    )
                }
                if (state.lyrics.hasTranslation) {
                    IconButton(onClick = { showTranslation = !showTranslation }) {
                        Icon(
                            imageVector = Icons.Rounded.Translate,
                            contentDescription = "翻译歌词",
                            tint = if (showTranslation) Color.White else Color.White.copy(alpha = 0.45f),
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
                IconButton(onClick = { onAddToPlaylist(track) }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                        contentDescription = "添加到歌单",
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(24.dp)
                    )
                }
                if (!track.isLocal) {
                    IconButton(onClick = { showQualitySheet = true }) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = "音质切换",
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    IconButton(onClick = { onDownload(track) }) {
                        when (downloadRecord?.status) {
                            DownloadStatus.QUEUED -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White.copy(alpha = 0.85f)
                                )
                            }
                            DownloadStatus.DOWNLOADING -> {
                                if (downloadRecord.progress > 0.02f) {
                                    CircularProgressIndicator(
                                        progress = { downloadRecord.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.2.dp,
                                        color = Color(0xFF34D399),
                                        trackColor = Color.White.copy(alpha = 0.22f)
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        strokeWidth = 2.dp,
                                        color = Color.White.copy(alpha = 0.85f)
                                    )
                                }
                            }
                            DownloadStatus.COMPLETED -> {
                                Icon(
                                    imageVector = Icons.Rounded.DownloadDone,
                                    contentDescription = "已离线下载",
                                    tint = Color(0xFF34D399),
                                    modifier = Modifier.size(23.dp)
                                )
                            }
                            else -> {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "离线下载",
                                    tint = Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
            }
            if (widePlayer) {
                AnimatedContent(
                    targetState = wideMode,
                    transitionSpec = {
                        (fadeIn(animationSpec = tween(260)) + scaleIn(
                            initialScale = 0.97f,
                            animationSpec = tween(260)
                        )) togetherWith (fadeOut(animationSpec = tween(260)) + scaleOut(
                            targetScale = 0.97f,
                            animationSpec = tween(260)
                        ))
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    label = "widePlayerMode"
                ) { mode ->
                    when (mode) {
                        WidePlayerMode.SPLIT -> Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(0.95f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    modifier = Modifier
                                        .widthIn(max = 460.dp)
                                        .fillMaxSize(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    BoxWithConstraints(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val artSize = minOf(
                                            maxWidth * 0.88f,
                                            (maxHeight - 16.dp).coerceAtLeast(160.dp),
                                            410.dp
                                        )
                                        WideArtworkHero(
                                            track = track,
                                            palette = state.ambientPalette,
                                            isPlaying = state.isPlaying,
                                            size = artSize,
                                            cornerRadius = 20.dp,
                                            onClick = { wideMode = WidePlayerMode.COVER }
                                        )
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    transport()
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1.05f)
                                    .fillMaxHeight(),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                ImmersiveLyricsView(
                                    state = state,
                                    activeIdx = activeLyricIndex,
                                    showTranslation = showTranslation,
                                    onSeekTo = onSeek,
                                    onTapEmpty = {},
                                    compact = true,
                                    modifier = Modifier
                                        .widthIn(max = 680.dp)
                                        .fillMaxSize(),
                                    positionMs = liveProgress.positionMs
                                )
                            }
                        }

                        WidePlayerMode.COVER -> Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            BoxWithConstraints(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                val artSize = minOf(
                                    maxWidth * 0.52f,
                                    (maxHeight - 16.dp).coerceAtLeast(140.dp),
                                    392.dp
                                )
                                WideArtworkHero(
                                    track = track,
                                    palette = state.ambientPalette,
                                    isPlaying = state.isPlaying,
                                    size = artSize,
                                    cornerRadius = 22.dp,
                                    onClick = { wideMode = lastNonCoverMode }
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 560.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = track.title,
                                    style = MaterialTheme.typography.headlineMedium.copy(fontSize = 22.sp),
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(Modifier.height(4.dp))
                                PlayerArtistAlbumRow(
                                    rawArtist = track.artist,
                                    structuredArtists = track.artistNames,
                                    album = track.album,
                                    onArtistClick = onArtistClick,
                                    onOpenArtistPicker = openArtistPicker,
                                    onAlbumClick = { onAlbumClick(track) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(14.dp))
                                progressSection()
                                Spacer(Modifier.height(10.dp))
                                coreControls()
                            }
                        }

                        WidePlayerMode.ALBUM_ARTIST -> Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            val artists = remember(track.id, track.artist, track.artistNames) {
                                ArtistParser.extractArtists(track)
                            }
                            val credits = remember(state.lyrics.lines) {
                                extractLyricCredits(state.lyrics.lines)
                            }
                            val providerName = state.activeProviderName?.takeIf { it.isNotBlank() }
                                ?: track.source.displayName
                            val qualityLabel = state.activeQualityBadge?.takeIf { it.isNotBlank() }
                                ?: preferredQuality.badge
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                LazyColumn(
                                    modifier = Modifier
                                        .widthIn(max = 880.dp)
                                        .fillMaxSize(),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp)
                                ) {
                                    item(key = "album") {
                                        AlbumArtistAlbumCard(
                                            track = track,
                                            providerName = providerName,
                                            onAlbumClick = { onAlbumClick(track) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                    item(key = "details") {
                                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                            val sideBySide = maxWidth >= 680.dp
                                            if (sideBySide) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                                                ) {
                                                    AlbumArtistPeopleCard(
                                                        artists = artists,
                                                        fallbackName = ArtistParser.fallbackDisplayName(track.artist),
                                                        onArtistClick = onArtistClick,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                    AlbumArtistCreditsCard(
                                                        credits = credits,
                                                        track = track,
                                                        providerName = providerName,
                                                        qualityLabel = qualityLabel,
                                                        durationMs = effectiveDurationMs,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                            } else {
                                                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                                    AlbumArtistPeopleCard(
                                                        artists = artists,
                                                        fallbackName = ArtistParser.fallbackDisplayName(track.artist),
                                                        onArtistClick = onArtistClick,
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                    AlbumArtistCreditsCard(
                                                        credits = credits,
                                                        track = track,
                                                        providerName = providerName,
                                                        qualityLabel = qualityLabel,
                                                        durationMs = effectiveDurationMs,
                                                        modifier = Modifier.fillMaxWidth()
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Column(
                                modifier = Modifier
                                    .widthIn(max = 620.dp)
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp)
                            ) {
                                progressSection()
                                Spacer(Modifier.height(8.dp))
                                coreControls()
                            }
                        }
                    }
                }
            } else {
                stage(Modifier.weight(1f).fillMaxWidth())
                transport()
            }
        }
    }
    }

    if (showQualitySheet) {
        val lxColors = LocalLxColors.current
        ModalBottomSheet(
            onDismissRequest = { showQualitySheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = lxColors.surfaceElevated
        ) {
            SyncDialogSystemBars(
                useLightStatusBars = false,
                useLightNavigationBars = !lxColors.isDark
            )
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 10.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("切换音质", style = MaterialTheme.typography.titleLarge, color = lxColors.textPrimary)
                Spacer(Modifier.height(6.dp))
                AudioQuality.entries.reversed().forEach { q ->
                    val normalizedBadge = state.activeQualityBadge?.substringBefore(" · ")?.trim()
                    val isCurrent = when {
                        normalizedBadge != null && AudioQuality.entries.any { it.badge.equals(normalizedBadge, ignoreCase = true) } ->
                            q.badge.equals(normalizedBadge, ignoreCase = true)
                        else -> q == preferredQuality
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isCurrent) lxColors.accentSoft else Color.Transparent)
                            .clickable {
                                onSelectQuality(q)
                                showQualitySheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = q.label,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isCurrent) lxColors.accent else lxColors.textPrimary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = q.badge,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (isCurrent) lxColors.accent else lxColors.textSecondary
                            )
                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "当前音质",
                                    tint = lxColors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                if (!track.isLocal && readySources.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = lxColors.hairline)
                    Spacer(Modifier.height(10.dp))
                    Text("切换音源", style = MaterialTheme.typography.titleMedium, color = lxColors.textPrimary)
                    Spacer(Modifier.height(4.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(lxColors.hairline.copy(alpha = 0.45f))
                            .clickable {
                                onSwitchAlternateSource()
                                showQualitySheet = false
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = null,
                                tint = lxColors.accent,
                                modifier = Modifier.size(19.dp)
                            )
                            Text(
                                text = "自动换源重试（切换其他音源/平台）",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                color = lxColors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = lxColors.textTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(Modifier.height(4.dp))

                    readySources.forEach { src ->
                        val isActiveSource = state.activeStreamSourceId == src.id ||
                            (state.activeStreamSourceId == null && state.activeProviderName == src.name)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActiveSource) lxColors.accentSoft else Color.Transparent)
                                .clickable {
                                    onSelectSource(src.id)
                                    showQualitySheet = false
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = src.name,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (isActiveSource) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (isActiveSource) lxColors.accent else lxColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                src.latencyMs?.let { ms ->
                                    Text(
                                        text = "${ms}ms",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isActiveSource) lxColors.accent else lxColors.textTertiary
                                    )
                                }
                                if (isActiveSource) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "当前音源",
                                        tint = lxColors.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSleepSheet) {
        val lxColors = LocalLxColors.current
        val sleepRemaining = liveProgress.sleepTimerRemainingMs
        val isSleepActive = sleepRemaining != null
        ModalBottomSheet(
            onDismissRequest = { showSleepSheet = false },
            containerColor = lxColors.surfaceElevated
        ) {
            SyncDialogSystemBars(
                useLightStatusBars = false,
                useLightNavigationBars = !lxColors.isDark
            )
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("睡眠定时", style = MaterialTheme.typography.titleLarge, color = lxColors.textPrimary)
                    if (sleepRemaining != null) {
                        Text(
                            text = "剩余 ${formatTime(sleepRemaining)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = lxColors.accent
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                listOf(null to "关闭定时", 15 to "15 分钟后暂停", 30 to "30 分钟后暂停", 45 to "45 分钟后暂停", 60 to "60 分钟后暂停")
                    .forEach { (mins, label) ->
                        val isSelected = mins == null && !isSleepActive
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isSelected) lxColors.accentSoft else Color.Transparent)
                                .clickable {
                                    onSetSleepTimer(mins)
                                    showSleepSheet = false
                                }
                                .padding(horizontal = 12.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (isSelected) lxColors.accent else lxColors.textPrimary
                            )
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = lxColors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
            }
        }
    }

    artistPickerData?.let { picker ->
        ArtistPickerBottomSheet(
            data = picker,
            onDismiss = { artistPickerData = null },
            onSelectArtist = { selectedArtist ->
                artistPickerData = null
                onArtistClick(selectedArtist)
            }
        )
    }
}

@Composable
private fun PlayerArtistAlbumRow(
    rawArtist: String,
    structuredArtists: List<String>,
    album: String,
    onArtistClick: (String) -> Unit,
    onOpenArtistPicker: (List<String>) -> Unit,
    onAlbumClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val artists = remember(rawArtist, structuredArtists) {
        ArtistParser.extractArtists(rawArtist = rawArtist, structuredArtists = structuredArtists)
    }
    val trimmedAlbum = remember(album) {
        album.replace(Regex("[\\r\\n]+"), " ").trim()
    }
    val albumClickable = remember(trimmedAlbum) { isValidAlbumName(trimmedAlbum) }

    if (artists.isEmpty()) {
        val fallbackArtist = remember(rawArtist) { ArtistParser.fallbackDisplayName(rawArtist) }
        Box(
            modifier = modifier
                .fillMaxWidth()
                .heightIn(min = 30.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text(
                text = if (trimmedAlbum.isNotEmpty()) "$fallbackArtist · $trimmedAlbum" else fallbackArtist,
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.62f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        return
    }

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val artistStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium)
    val chipTextStyle = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Medium
    )
    val albumStyle = MaterialTheme.typography.bodyLarge
    val badgeStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 30.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        val maxWidthPx = constraints.maxWidth.toFloat()
        val singleChevronPx = with(density) { (16.dp + 4.dp).toPx() } + 2f
        val chipChromePx = with(density) { 16.dp.toPx() } + 2f
        val minChipPx = with(density) { 34.dp.toPx() }
        val chipGapPx = with(density) { 6.dp.toPx() }
        val badgeChromePx = with(density) { (6.dp + 10.dp + 14.dp + 6.dp).toPx() } + 4f

        val albumFullWidthPx = remember(trimmedAlbum, albumStyle, textMeasurer, density.density, density.fontScale) {
            if (trimmedAlbum.isEmpty()) {
                0f
            } else {
                ceil(
                    textMeasurer.measure(
                        text = " · $trimmedAlbum",
                        style = albumStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width.toFloat()
                ) + 2f
            }
        }
        val minAlbumDisplayPx = remember(albumStyle, textMeasurer, density.density, density.fontScale) {
            maxOf(
                ceil(
                    textMeasurer.measure(
                        text = " · 专辑…",
                        style = albumStyle,
                        maxLines = 1,
                        softWrap = false
                    ).size.width.toFloat()
                ) + 2f,
                with(density) { 56.dp.toPx() }
            )
        }
        val minTruncatedArtistPx = remember(artists.size, artistStyle, chipTextStyle, textMeasurer, density.density, density.fontScale) {
            if (artists.size == 1) {
                maxOf(
                    ceil(
                        textMeasurer.measure(
                            text = "歌手…",
                            style = artistStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    ) + 2f,
                    with(density) { 56.dp.toPx() }
                )
            } else {
                maxOf(
                    ceil(
                        textMeasurer.measure(
                            text = "歌手…",
                            style = chipTextStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    ) + chipChromePx,
                    with(density) { 64.dp.toPx() }
                )
            }
        }

        val plan = remember(
            artists,
            albumFullWidthPx,
            minAlbumDisplayPx,
            minTruncatedArtistPx,
            maxWidthPx,
            textMeasurer,
            density.density,
            density.fontScale,
            artistStyle,
            chipTextStyle,
            badgeStyle
        ) {
            ArtistRowLayoutPlanner.plan(
                artistCount = artists.size,
                maxWidth = maxWidthPx,
                artistWidthAt = { index ->
                    val name = artists[index]
                    if (artists.size == 1) {
                        ceil(
                            textMeasurer.measure(
                                text = name,
                                style = artistStyle,
                                maxLines = 1,
                                softWrap = false
                            ).size.width.toFloat()
                        ) + 2f
                    } else {
                        val textW = ceil(
                            textMeasurer.measure(
                                text = name,
                                style = chipTextStyle,
                                maxLines = 1,
                                softWrap = false
                            ).size.width.toFloat()
                        )
                        maxOf(textW + chipChromePx, minChipPx)
                    }
                },
                separatorWidth = chipGapPx,
                singleArtistChevronWidth = singleChevronPx,
                overflowBadgeWidthForHidden = { hidden ->
                    val badgeW = ceil(
                        textMeasurer.measure(
                            text = "+$hidden",
                            style = badgeStyle,
                            maxLines = 1,
                            softWrap = false
                        ).size.width.toFloat()
                    )
                    badgeW + badgeChromePx
                },
                albumFullWidth = albumFullWidthPx,
                minAlbumDisplayWidth = minAlbumDisplayPx,
                minTruncatedArtistWidth = minTruncatedArtistPx
            )
        }

        if (plan.visibleCount == 0 && !plan.showCompactSummaryOnly) {
            return@BoxWithConstraints
        }

        if (artists.size == 1) {
            val singleArtist = artists[0]
            val artistMaxWidthModifier = plan.singleArtistMaxWidth?.let { capPx ->
                Modifier.widthIn(max = with(density) { capPx.toDp() })
            } ?: Modifier.widthIn(max = maxWidth)

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = artistMaxWidthModifier
                        .defaultMinSize(minWidth = 36.dp, minHeight = 30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clearAndSetSemantics {
                            contentDescription = "搜索歌手 $singleArtist"
                            role = Role.Button
                        }
                        .clickable(role = Role.Button) { onArtistClick(singleArtist) }
                        .padding(end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = singleArtist,
                        style = artistStyle,
                        color = Color.White.copy(alpha = 0.88f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.58f),
                        modifier = Modifier.size(16.dp)
                    )
                }

                if (plan.showAlbum && trimmedAlbum.isNotEmpty()) {
                    PlayerAlbumLabel(
                        text = " · $trimmedAlbum",
                        clickable = albumClickable,
                        onClick = onAlbumClick,
                        style = albumStyle,
                        color = Color.White.copy(alpha = 0.52f),
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        } else if (plan.showCompactSummaryOnly) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color.White.copy(alpha = 0.16f),
                modifier = Modifier
                    .heightIn(min = 28.dp)
                    .clip(RoundedCornerShape(50))
                    .clearAndSetSemantics {
                        contentDescription = "查看全部 ${artists.size} 位歌手"
                        role = Role.Button
                    }
                    .clickable(role = Role.Button) { onOpenArtistPicker(artists) }
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "共 ${artists.size} 位歌手",
                        style = badgeStyle,
                        color = Color.White.copy(alpha = 0.92f),
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val visibleArtists = artists.take(plan.visibleCount)
                visibleArtists.forEachIndexed { idx, artistName ->
                    if (idx > 0) Spacer(Modifier.width(6.dp))
                    val chipWeightMod = if (plan.truncateSingleVisibleArtist && idx == 0) {
                        Modifier.weight(1f, fill = false)
                    } else {
                        Modifier
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.White.copy(alpha = 0.10f),
                        modifier = chipWeightMod
                            .defaultMinSize(minWidth = 34.dp, minHeight = 28.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clearAndSetSemantics {
                                contentDescription = "搜索歌手 $artistName"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { onArtistClick(artistName) }
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = artistName,
                                style = chipTextStyle,
                                color = Color.White.copy(alpha = 0.90f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (plan.hiddenCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = Color.White.copy(alpha = 0.17f),
                        modifier = Modifier
                            .heightIn(min = 28.dp)
                            .clip(RoundedCornerShape(50))
                            .clearAndSetSemantics {
                                contentDescription = "展开查看全部 ${artists.size} 位歌手"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { onOpenArtistPicker(artists) }
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "+${plan.hiddenCount}",
                                style = badgeStyle,
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = 1,
                                softWrap = false
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                } else if (plan.showAlbum && trimmedAlbum.isNotEmpty()) {
                    PlayerAlbumLabel(
                        text = " · $trimmedAlbum",
                        clickable = albumClickable,
                        onClick = onAlbumClick,
                        style = albumStyle,
                        color = Color.White.copy(alpha = 0.52f),
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistPickerBottomSheet(
    data: ArtistPickerData,
    onDismiss: () -> Unit,
    onSelectArtist: (String) -> Unit
) {
    val lxColors = LocalLxColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = lxColors.surfaceElevated,
        contentColor = lxColors.textPrimary
    ) {
        SyncDialogSystemBars(
            useLightStatusBars = false,
            useLightNavigationBars = !lxColors.isDark
        )
        Column(modifier = Modifier.padding(bottom = 28.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "选择歌手搜索",
                        style = MaterialTheme.typography.titleLarge,
                        color = lxColors.textPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = buildString {
                            append("《${data.trackTitle}》")
                            if (data.album.isNotEmpty()) append(" · ${data.album}")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(10.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = lxColors.accentSoft
                ) {
                    Text(
                        text = "共 ${data.artists.size} 位",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = lxColors.accent,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(top = 6.dp),
                color = lxColors.hairline
            )

            LazyColumn(
                modifier = Modifier.heightIn(max = 420.dp)
            ) {
                itemsIndexed(
                    items = data.artists,
                    key = { idx, artist -> "${idx}_$artist" }
                ) { _, artistName ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .clearAndSetSemantics {
                                contentDescription = "搜索歌手 $artistName"
                                role = Role.Button
                            }
                            .clickable(role = Role.Button) { onSelectArtist(artistName) }
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(lxColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Person,
                                contentDescription = null,
                                tint = lxColors.accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Spacer(Modifier.width(13.dp))
                        Text(
                            text = artistName,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                            color = lxColors.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(10.dp))
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = null,
                            tint = lxColors.textTertiary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Apple Music-inspired minimalist capsule scrubber:
 * 4dp hair-thin track at rest, smoothly expands to 8dp when scrubbed, zero bulky thumb bar.
 */
@Composable
private fun MinimalCapsuleProgressBar(
    trackKey: String,
    progress: Float,
    isDragging: Boolean,
    onScrubStart: (Float) -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    onScrubCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var lastFraction by remember(trackKey) { mutableFloatStateOf(progress) }
    val currentOnScrubStart by rememberUpdatedState(onScrubStart)
    val currentOnScrub by rememberUpdatedState(onScrub)
    val currentOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val currentOnScrubCancel by rememberUpdatedState(onScrubCancel)

    val trackHeight by animateDpAsState(
        targetValue = if (isDragging) 8.dp else 4.dp,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = 420f),
        label = "capsuleTrackHeight"
    )

    Box(
        modifier = modifier
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(trackKey) {
                detectTapGestures { offset ->
                    val f = (offset.x / widthPx).coerceIn(0f, 1f)
                    lastFraction = f
                    currentOnScrubEnd(f)
                }
            }
            .pointerInput(trackKey) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val f = (offset.x / widthPx).coerceIn(0f, 1f)
                        lastFraction = f
                        currentOnScrubStart(f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / widthPx).coerceIn(0f, 1f)
                        lastFraction = f
                        currentOnScrub(f)
                    },
                    onDragEnd = { currentOnScrubEnd(lastFraction) },
                    onDragCancel = { currentOnScrubCancel() }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = if (isDragging) 0.28f else 0.20f))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = if (isDragging) 1.0f else 0.92f))
            )
        }
    }
}

@Composable
private fun WideModeSwitcher(
    selected: WidePlayerMode,
    onSelect: (WidePlayerMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(3.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            WidePlayerMode.entries.forEach { mode ->
                val isSelected = mode == selected
                val selectedBg by animateColorAsState(
                    targetValue = if (isSelected) Color.White.copy(alpha = 0.22f) else Color.Transparent,
                    animationSpec = tween(180),
                    label = "modePill"
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(selectedBg)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(mode) }
                        .semantics { contentDescription = "切换到${mode.label}视图" }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (isSelected) Color.White else Color.White.copy(alpha = 0.62f),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerSourceBadge(
    state: PlayerState,
    track: Track,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color.White.copy(alpha = 0.12f),
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = buildString {
                    append(state.activeProviderName ?: track.source.displayName)
                    state.activeQualityBadge?.let { append(" · $it") }
                },
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.9f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun WideArtworkHero(
    track: Track,
    palette: AmbientPalette,
    isPlaying: Boolean,
    size: Dp,
    cornerRadius: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animationsActive = LocalAnimationsActive.current
    val scale by animateFloatAsState(
        targetValue = if (isPlaying || !animationsActive) 1f else 0.94f,
        animationSpec = if (animationsActive) spring(dampingRatio = 0.72f, stiffness = 300f) else snap(),
        label = "heroArtworkScale"
    )
    val coverShape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier.size(size + 96.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.radialGradient(
                    0f to palette.primary.copy(alpha = 0.62f),
                    0.5f to palette.accent.copy(alpha = 0.24f),
                    1f to Color.Transparent,
                    center = center,
                    radius = this.size.minDimension * 0.5f
                )
            )
        }
        Box(
            modifier = Modifier
                .size(size)
                .scale(scale)
                .shadow(
                    elevation = 34.dp,
                    shape = coverShape,
                    ambientColor = Color.Black.copy(alpha = 0.72f),
                    spotColor = Color.Black.copy(alpha = 0.78f)
                )
                .clip(coverShape)
                .border(1.dp, Color.White.copy(alpha = 0.14f), coverShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick
                )
        ) {
            AlbumArtwork(
                url = track.coverUrl,
                contentDescription = track.title,
                size = size,
                cornerRadius = cornerRadius,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun ImmersiveLyricsView(
    state: PlayerState,
    activeIdx: Int,
    showTranslation: Boolean,
    onSeekTo: (Long) -> Unit,
    onTapEmpty: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    centered: Boolean = false,
    positionMs: Long = 0L
) {
    val lines = state.lyrics.lines
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val animationsActive = LocalAnimationsActive.current
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var userScrollCooldown by remember { mutableStateOf(false) }
    var scrollInteractionSeq by remember { mutableIntStateOf(0) }
    var lastScrollMark by remember { mutableStateOf<kotlin.time.TimeMark?>(null) }
    var isProgrammaticScroll by remember { mutableStateOf(false) }
    val currentOnSeekTo by rememberUpdatedState(onSeekTo)

    LaunchedEffect(state.currentTrack?.id) {
        userScrollCooldown = false
        lastScrollMark = null
        isProgrammaticScroll = true
        try {
            listState.scrollToItem(0)
        } finally {
            isProgrammaticScroll = false
        }
    }

    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && !isProgrammaticScroll) {
            lastScrollMark = kotlin.time.TimeSource.Monotonic.markNow()
            userScrollCooldown = true
            scrollInteractionSeq++
        }
    }

    LaunchedEffect(isDragged, scrollInteractionSeq) {
        if (isDragged) {
            lastScrollMark = kotlin.time.TimeSource.Monotonic.markNow()
            userScrollCooldown = true
        } else if (userScrollCooldown) {
            delay(3_500L)
            userScrollCooldown = false
        }
    }

    if (lines.isEmpty()) {
        Box(
            modifier = modifier.clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTapEmpty
            ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (state.isLoadingLyrics) {
                    "正在加载歌词…"
                } else if (compact) {
                    "暂无歌词"
                } else {
                    "暂无歌词\n轻点返回封面"
                },
                style = MaterialTheme.typography.titleMedium,
                color = Color.White.copy(alpha = 0.62f),
                textAlign = TextAlign.Center
            )
        }
        return
    }

    BoxWithConstraints(modifier = modifier) {
        val viewportHeightPx = with(density) { maxHeight.toPx() }
        val anchorOffsetPx = -(viewportHeightPx * 0.36f).toInt()

        LaunchedEffect(activeIdx, anchorOffsetPx, isDragged, userScrollCooldown, animationsActive) {
            if (isDragged || userScrollCooldown) return@LaunchedEffect
            isProgrammaticScroll = true
            try {
                if (activeIdx in lines.indices) {
                    if (animationsActive) {
                        listState.animateScrollToItem(
                            index = activeIdx,
                            scrollOffset = anchorOffsetPx
                        )
                    } else {
                        listState.scrollToItem(
                            index = activeIdx,
                            scrollOffset = anchorOffsetPx
                        )
                    }
                } else if (activeIdx < 0 && lines.isNotEmpty()) {
                    if (animationsActive) {
                        listState.animateScrollToItem(index = 0)
                    } else {
                        listState.scrollToItem(index = 0)
                    }
                }
            } finally {
                isProgrammaticScroll = false
            }
        }

        val isBrowsingLyrics = isDragged || userScrollCooldown

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(
                top = if (compact) 110.dp else 140.dp,
                bottom = if (compact) 160.dp else 210.dp
            ),
            verticalArrangement = Arrangement.spacedBy(if (centered) 24.dp else 20.dp),
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Scroll) {
                                lastScrollMark = kotlin.time.TimeSource.Monotonic.markNow()
                                userScrollCooldown = true
                                scrollInteractionSeq++
                            }
                        }
                    }
                }
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    drawRect(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.18f to Color.Black,
                            0.82f to Color.Black,
                            1f to Color.Transparent
                        ),
                        blendMode = BlendMode.DstIn
                    )
                }
        ) {
            itemsIndexed(lines) { index, line ->
                val isActive = index == activeIdx
                val distance = if (activeIdx >= 0) abs(index - activeIdx) else index
                val interactionSource = remember { MutableInteractionSource() }
                val hovered by interactionSource.collectIsHoveredAsState()
                val targetScale = when {
                    isActive -> 1.0f
                    distance == 1 -> 0.94f
                    distance == 2 -> 0.90f
                    else -> 0.87f
                }
                val scale by animateFloatAsState(
                    targetValue = targetScale,
                    animationSpec = if (animationsActive) spring(stiffness = 320f, dampingRatio = 0.82f) else snap(),
                    label = "lrcScale"
                )
                val targetAlpha = when {
                    isActive -> 1.0f
                    hovered || isBrowsingLyrics -> 0.78f
                    distance == 1 -> 0.56f
                    distance == 2 -> 0.36f
                    else -> 0.22f
                }
                val lineAlpha by animateFloatAsState(
                    targetValue = targetAlpha,
                    animationSpec = if (animationsActive) tween(durationMillis = 360) else snap(),
                    label = "lrcAlpha"
                )
                val mainSize = when {
                    isActive -> if (centered) 36.sp else 31.sp
                    distance == 1 -> if (centered) 25.sp else 23.sp
                    else -> if (centered) 24.sp else 22.sp
                }
                val mainLineHeight = when {
                    isActive -> if (centered) 48.sp else 42.sp
                    else -> if (centered) 35.sp else 32.sp
                }
                val activeGlow = if (isActive) {
                    Shadow(
                        color = Color.White.copy(alpha = 0.28f),
                        offset = Offset.Zero,
                        blurRadius = 20f
                    )
                } else null
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (hovered) Color.White.copy(alpha = if (isActive) 0.10f else 0.08f)
                            else Color.Transparent
                        )
                        .hoverable(interactionSource = interactionSource)
                        .pointerInput(line.timeMs) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) {
                                    return@awaitEachGesture
                                }
                                val startPos = down.position
                                val startScrollSeq = scrollInteractionSeq
                                val slop = viewConfiguration.touchSlop
                                var dragged = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (change.isConsumed || (change.position - startPos).getDistance() > slop) {
                                        dragged = true
                                    }
                                    if (!change.pressed) {
                                        val recentlyScrolled = lastScrollMark?.let {
                                            it.elapsedNow().inWholeMilliseconds < 220L
                                        } == true
                                        if (!dragged &&
                                            !listState.isScrollInProgress &&
                                            !isDragged &&
                                            scrollInteractionSeq == startScrollSeq &&
                                            !recentlyScrolled
                                        ) {
                                            userScrollCooldown = false
                                            currentOnSeekTo(line.timeMs)
                                        }
                                        break
                                    }
                                }
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            transformOrigin = TransformOrigin(if (centered) 0.5f else 0f, 0.5f)
                        },
                    horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start
                ) {
                    val displayText = if (isActive && line.words.isNotEmpty()) {
                        buildWordProgressText(line, positionMs, lineAlpha)
                    } else {
                        AnnotatedString(line.text)
                    }
                    Text(
                        text = displayText,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = mainSize,
                            lineHeight = mainLineHeight,
                            fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Bold,
                            letterSpacing = (-0.3).sp,
                            shadow = activeGlow
                        ),
                        color = Color.White.copy(alpha = lineAlpha),
                        textAlign = if (centered) TextAlign.Center else TextAlign.Start
                    )
                    if (showTranslation && !line.translation.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = line.translation,
                            fontSize = if (isActive) 17.sp else 15.sp,
                            lineHeight = 24.sp,
                            fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                            color = Color.White.copy(
                                alpha = when {
                                    isActive -> 0.80f
                                    hovered -> 0.72f
                                    else -> (lineAlpha * 0.75f).coerceAtLeast(0.16f)
                                }
                            ),
                            textAlign = if (centered) TextAlign.Center else TextAlign.Start
                        )
                    }
                }
            }
        }
    }
}

private const val UNSUNG_LYRIC_WORD_ALPHA = 0.48f

private fun buildWordProgressText(line: LyricLine, positionMs: Long, lineAlpha: Float): AnnotatedString {
    val words = line.words
    if (words.isEmpty() || words.joinToString("") { it.text } != line.text) {
        return AnnotatedString(line.text)
    }
    return buildAnnotatedString {
        words.forEach { word ->
            val duration = word.durationMs.coerceAtLeast(0L)
            val elapsed = positionMs - word.startMs
            val progress = when {
                elapsed <= 0L -> 0f
                duration <= 0L || elapsed >= duration -> 1f
                else -> (elapsed.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            }
            val wordAlpha = UNSUNG_LYRIC_WORD_ALPHA + (1f - UNSUNG_LYRIC_WORD_ALPHA) * progress
            withStyle(SpanStyle(color = Color.White.copy(alpha = wordAlpha * lineAlpha))) {
                append(word.text)
            }
        }
    }
}

@Composable
private fun QueueTitleRow(
    state: PlayerState,
    lxColors: LxPurePalette,
    queueSource: PlaybackQueueSource?,
    canJumpToSource: Boolean,
    onDismiss: () -> Unit,
    onOpenQueueSource: ((PlaybackQueueSource) -> Unit)?,
    onClearQueue: () -> Unit,
    title: String,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (canJumpToSource) {
                val targetSource = queueSource!!
                TextButton(onClick = {
                    onDismiss()
                    onOpenQueueSource?.invoke(targetSource)
                }) {
                    Text("原歌单", color = lxColors.accent)
                }
            }
            if (state.queue.isNotEmpty()) {
                TextButton(onClick = {
                    onClearQueue()
                    onDismiss()
                }) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("清空")
                }
            }
        }
    }
}

@Composable
private fun QueueModeRow(
    state: PlayerState,
    lxColors: LxPurePalette,
    queueSource: PlaybackQueueSource?,
    onCycleRepeat: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val modeIcon = when (state.repeatMode) {
            RepeatMode.LIST_LOOP -> Icons.Rounded.Repeat
            RepeatMode.SEQUENTIAL -> Icons.AutoMirrored.Rounded.PlaylistPlay
            RepeatMode.SHUFFLE -> Icons.Rounded.Shuffle
            RepeatMode.SINGLE_LOOP -> Icons.Rounded.RepeatOne
        }
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = lxColors.accentSoft,
            modifier = Modifier
                .heightIn(min = 34.dp)
                .clip(RoundedCornerShape(999.dp))
                .semantics {
                    contentDescription = "播放模式：${state.repeatMode.label}，共 ${state.queue.size} 首，点击切换"
                }
                .then(
                    if (onCycleRepeat != null) {
                        Modifier.clickable(role = Role.Button, onClick = onCycleRepeat)
                    } else {
                        Modifier
                    }
                )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = modeIcon,
                    contentDescription = null,
                    tint = lxColors.accent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${state.repeatMode.label} (${state.queue.size})",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = lxColors.textPrimary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        if (!queueSource?.title.isNullOrBlank()) {
            Text(
                text = "来自「${queueSource!!.title}」",
                style = MaterialTheme.typography.bodySmall,
                color = lxColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun QueueTrackList(
    state: PlayerState,
    lxColors: LxPurePalette,
    listState: LazyListState,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enableHover: Boolean = false,
    edgePadding: Dp = 20.dp
) {
    if (state.queue.isEmpty()) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(40.dp),
            contentAlignment = Alignment.Center
        ) {
            Text("队列空空如也", color = lxColors.textSecondary)
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = modifier
    ) {
        itemsIndexed(state.queue, key = { idx, t -> "${t.id}_$idx" }) { index, track ->
            val isCurrent = index == state.currentIndex
            val interactionSource = remember { MutableInteractionSource() }
            val hovered by interactionSource.collectIsHoveredAsState()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (enableHover && hovered) lxColors.accentSoft else Color.Transparent)
                    .then(
                        if (enableHover) {
                            Modifier.clickable(
                                interactionSource = interactionSource,
                                indication = null
                            ) { onSelectIndex(index) }
                        } else {
                            Modifier.clickable { onSelectIndex(index) }
                        }
                    )
                    .padding(horizontal = edgePadding, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isCurrent) {
                    MiniEqualizerIndicator(isPlaying = state.isPlaying, color = lxColors.accent)
                    Spacer(Modifier.width(10.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (isCurrent) lxColors.accent else lxColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = track.artist,
                        style = MaterialTheme.typography.bodyMedium,
                        color = lxColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { onRemoveIndex(index) }) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "移出队列",
                        tint = lxColors.textTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueBottomSheet(
    state: PlayerState,
    forceDarkStatusBar: Boolean = false,
    onDismiss: () -> Unit,
    onSelectIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onCycleRepeat: (() -> Unit)? = null,
    onOpenQueueSource: ((PlaybackQueueSource) -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    val queueSource = state.queueSource
    val canJumpToSource = onOpenQueueSource != null &&
        queueSource != null &&
        queueSource.type != QueueSourceType.UNKNOWN &&
        queueSource.type != QueueSourceType.SEARCH
    val listState = rememberLazyListState()

    // Auto-center only on initial open so removing rows never snaps the user away from their scroll position
    LaunchedEffect(Unit) {
        if (state.currentIndex in state.queue.indices) {
            listState.scrollToItem((state.currentIndex - 2).coerceAtLeast(0))
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (maxWidth >= 720.dp) {
            val drawerShape = RoundedCornerShape(topStart = 18.dp, bottomStart = 18.dp)
            val visibleState = remember {
                MutableTransitionState(false).apply { targetState = true }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.46f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onDismiss
                        )
                )
                AnimatedVisibility(
                    visibleState = visibleState,
                    enter = slideInHorizontally(
                        animationSpec = tween(durationMillis = 280, easing = FastOutSlowInEasing)
                    ) { width -> width } + fadeIn(tween(durationMillis = 200)),
                    exit = slideOutHorizontally(
                        animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing)
                    ) { width -> width } + fadeOut(tween(durationMillis = 180)),
                    modifier = Modifier.align(Alignment.CenterEnd)
                ) {
                    Column(
                        modifier = Modifier
                            .width(380.dp)
                            .fillMaxHeight()
                            .clip(drawerShape)
                            .background(lxColors.glassSurface)
                            .border(1.dp, lxColors.hairline, drawerShape)
                            .pointerInput(Unit) {}
                            .padding(top = 12.dp)
                    ) {
                        QueueTitleRow(
                            state = state,
                            lxColors = lxColors,
                            queueSource = queueSource,
                            canJumpToSource = canJumpToSource,
                            onDismiss = onDismiss,
                            onOpenQueueSource = onOpenQueueSource,
                            onClearQueue = onClearQueue,
                            title = "播放队列 (${state.queue.size})"
                        )
                        QueueModeRow(
                            state = state,
                            lxColors = lxColors,
                            queueSource = queueSource,
                            onCycleRepeat = onCycleRepeat,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        HorizontalDivider(color = lxColors.hairline)
                        QueueTrackList(
                            state = state,
                            lxColors = lxColors,
                            listState = listState,
                            onSelectIndex = onSelectIndex,
                            onRemoveIndex = onRemoveIndex,
                            enableHover = true,
                            edgePadding = 16.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        )
                    }
                }
            }
        } else {
            ModalBottomSheet(
                onDismissRequest = onDismiss,
                containerColor = lxColors.surfaceElevated,
                contentColor = lxColors.textPrimary
            ) {
                SyncDialogSystemBars(
                    useLightStatusBars = !lxColors.isDark && !forceDarkStatusBar,
                    useLightNavigationBars = !lxColors.isDark
                )
                Column(modifier = Modifier.padding(bottom = 24.dp)) {
                    QueueTitleRow(
                        state = state,
                        lxColors = lxColors,
                        queueSource = queueSource,
                        canJumpToSource = canJumpToSource,
                        onDismiss = onDismiss,
                        onOpenQueueSource = onOpenQueueSource,
                        onClearQueue = onClearQueue,
                        title = "当前播放队列"
                    )
                    QueueModeRow(
                        state = state,
                        lxColors = lxColors,
                        queueSource = queueSource,
                        onCycleRepeat = onCycleRepeat
                    )
                    HorizontalDivider(color = lxColors.hairline)
                    QueueTrackList(
                        state = state,
                        lxColors = lxColors,
                        listState = listState,
                        onSelectIndex = onSelectIndex,
                        onRemoveIndex = onRemoveIndex,
                        enableHover = false,
                        modifier = Modifier.height(380.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerAlbumLabel(
    text: String,
    clickable: Boolean,
    onClick: () -> Unit,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Text(
        text = text,
        style = style,
        color = if (clickable && hovered) color.copy(alpha = 0.85f) else color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.then(
            if (clickable) {
                Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .hoverable(interaction)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            } else {
                Modifier
            }
        )
    )
}

@Composable
private fun PlayerGlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(22.dp)
    val base = modifier
        .clip(shape)
        .background(Color.White.copy(alpha = if (onClick != null && hovered) 0.16f else 0.10f))
        .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
    val interactive = if (onClick != null) {
        base
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    } else {
        base
    }
    Column(
        modifier = interactive.padding(18.dp),
        content = content
    )
}

@Composable
private fun AlbumArtistAlbumCard(
    track: Track,
    providerName: String,
    onAlbumClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val albumName = remember(track.album) {
        track.album.replace(Regex("[\\r\\n]+"), " ").trim()
    }
    val clickable = remember(albumName) { isValidAlbumName(albumName) }
    val artistsLabel = remember(track.artist, track.artistNames) {
        ArtistParser.extractArtists(track).joinToString(" / ").ifBlank { track.artist }
    }
    PlayerGlassCard(
        modifier = modifier,
        onClick = if (clickable) onAlbumClick else null
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(16.dp))
            ) {
                AlbumArtwork(
                    url = track.coverUrl,
                    contentDescription = albumName.ifBlank { track.title },
                    size = 96.dp,
                    cornerRadius = 16.dp,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Spacer(Modifier.width(18.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "所属专辑",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.55f)
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = albumName.ifBlank { "未知专辑" },
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = listOf(artistsLabel, providerName).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.66f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (clickable) {
                Spacer(Modifier.width(12.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = Color.White.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "查看专辑 ›",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Color.White.copy(alpha = 0.90f),
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerArtistRow(
    name: String,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = if (hovered) 0.10f else 0f))
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = name.trim().firstOrNull()?.toString() ?: "♪",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "点击搜索该歌手的全部歌曲",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.50f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = "搜索歌手 $name",
            tint = Color.White.copy(alpha = 0.62f),
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun AlbumArtistPeopleCard(
    artists: List<String>,
    fallbackName: String,
    onArtistClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    PlayerGlassCard(modifier = modifier) {
        Text(
            text = "歌手 / 作者",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White
        )
        Spacer(Modifier.height(10.dp))
        if (artists.isEmpty()) {
            Text(
                text = fallbackName.ifBlank { "未知歌手" },
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                artists.forEach { artistName ->
                    PlayerArtistRow(name = artistName, onClick = { onArtistClick(artistName) })
                }
            }
        }
    }
}

@Composable
private fun PlayerInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.52f),
            modifier = Modifier.width(52.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.90f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AlbumArtistCreditsCard(
    credits: List<Pair<String, String>>,
    track: Track,
    providerName: String,
    qualityLabel: String,
    durationMs: Long,
    modifier: Modifier = Modifier
) {
    PlayerGlassCard(modifier = modifier) {
        if (credits.isNotEmpty()) {
            Text(
                text = "创作与制作",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = Color.White
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                credits.forEach { (role, value) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = role,
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.52f),
                            modifier = Modifier.width(56.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = value,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.90f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
            Spacer(Modifier.height(14.dp))
        }
        Text(
            text = "曲目信息",
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White
        )
        Spacer(Modifier.height(10.dp))
        val durationText = when {
            durationMs > 0L -> formatTime(durationMs)
            track.formattedDuration.isNotBlank() -> track.formattedDuration
            else -> "—"
        }
        PlayerInfoRow(label = "曲名", value = track.title)
        PlayerInfoRow(label = "时长", value = durationText)
        PlayerInfoRow(label = "平台", value = providerName.ifBlank { track.source.displayName })
        PlayerInfoRow(label = "音质", value = qualityLabel.ifBlank { "—" })
    }
}

private val creditLineRegex = Regex("^(作词|词|作曲|曲|编曲|制作人|混音|录音|母带)\\s*[:：]\\s*(.+)$")

private fun extractLyricCredits(lines: List<LyricLine>): List<Pair<String, String>> {
    val seen = HashSet<String>()
    val result = ArrayList<Pair<String, String>>()
    for (line in lines.take(14)) {
        val match = creditLineRegex.matchEntire(line.text.trim()) ?: continue
        val role = match.groupValues[1]
        val value = match.groupValues[2].trim()
        if (value.isEmpty()) continue
        if (seen.add("$role:$value")) result.add(role to value)
    }
    return result
}

private fun isValidAlbumName(album: String): Boolean {
    val trimmed = album.trim()
    if (trimmed.isEmpty()) return false
    if (ArtistParser.isUnknownPlaceholder(trimmed)) return false
    return trimmed.lowercase() !in setOf("未知专辑", "未知专辑名", "unknown album")
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return "00:00"
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return "%02d:%02d".format(m, s)
}
