package com.lxpure.music.ui.karaoke

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lxpure.desktop.DesktopNativeDialogs
import com.lxpure.desktop.KaraokeAudioDevice
import com.lxpure.desktop.NativeKaraokeEngine
import com.lxpure.desktop.NativeKaraokeReviewSession
import com.lxpure.desktop.NativeKaraokeSession
import com.lxpure.music.core.karaoke.DesktopKaraokePrepState
import com.lxpure.music.core.karaoke.KaraokeLocalStore
import com.lxpure.music.core.karaoke.KaraokeMixSettings
import com.lxpure.music.core.karaoke.KaraokePrepManager
import com.lxpure.music.core.karaoke.KaraokePymssModel
import com.lxpure.music.core.karaoke.KaraokePymssRunner
import com.lxpure.music.core.karaoke.KaraokeRecord
import com.lxpure.music.core.karaoke.KaraokeScoreSummary
import com.lxpure.music.core.karaoke.KaraokeScorer
import com.lxpure.music.core.karaoke.KaraokeServerClient
import com.lxpure.music.core.karaoke.KaraokeServerConfig
import com.lxpure.music.core.karaoke.KaraokeStemOrigin
import com.lxpure.music.core.karaoke.LatencyProfile
import com.lxpure.music.core.karaoke.PitchTrack
import com.lxpure.music.core.karaoke.PitchVerdict
import com.lxpure.music.core.karaoke.ReverbPreset
import com.lxpure.music.core.karaoke.YinPitchDetector
import com.lxpure.music.core.karaoke.extractLocalPitchTrack
import com.lxpure.music.core.karaoke.karaokeSongKey
import com.lxpure.music.core.karaoke.karaokeStemKey
import com.lxpure.music.core.karaoke.mixKaraokeToWav
import com.lxpure.music.core.karaoke.separateMidSidePcmFiles
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.domain.model.LyricLine
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.AlbumArtwork
import com.lxpure.music.ui.theme.FluidAmbientBackground
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import javax.sound.sampled.LineEvent
import javax.swing.SwingUtilities
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

private enum class KaraokeStage { PREPARE, SINGING, REVIEW }
private enum class DesktopKaraokeMode { LOCAL_FAST, AI_FULL }

private data class PreparedKaraokeStems(
    val accPcm: Path,
    val vocPcm: Path,
    val pitchTrack: PitchTrack,
    val tempDir: Path?,
    val notice: String?,
)

private fun preparedStemsFromState(state: DesktopKaraokePrepState): PreparedKaraokeStems? {
    if (!state.isReady) return null
    val acc = state.accPcm ?: return null
    val voc = state.vocPcm ?: return null
    val pitch = state.pitchTrack ?: return null
    return PreparedKaraokeStems(
        accPcm = acc,
        vocPcm = voc,
        pitchTrack = pitch,
        tempDir = state.tempDir,
        notice = state.notice,
    )
}

private val KaraokeJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private const val OFFLINE_STEM_NOTICE = "离线实时伴奏模式（配置自建 K 歌服务可解锁 AI 纯净伴奏）"
private const val OFFLINE_MODE_HINT =
    "当前为本地离线伴奏，人声分离有限；在「设置 → K 歌服务」填入云端地址与 Token 后即可启用 AI 精准人声分离与人声音符"
private const val BLUETOOTH_MONITOR_HINT = "蓝牙设备延迟较高，耳返仅建议有线/USB 耳机使用"
private val KaraokeInk = Color(0xFF0E1015)

internal fun isBluetoothOutput(name: String): Boolean {
    val lower = name.lowercase()
    return listOf(
        "bluetooth", "airpods", "buds", "tws",
        "hands-free", "a2dp", "wh-1000", "wf-1000", "蓝牙",
    ).any { it in lower }
}

// Give each of 0–200%, 200–800% and 800–2400% a third of the track.
internal fun monitorSliderPosition(gain: Float): Float = when {
    gain <= 2f -> gain
    gain <= 8f -> 2f + (gain - 2f) / 3f
    else -> 4f + (gain - 8f) / 8f
}

internal fun monitorSliderGain(position: Float): Float = when {
    position <= 2f -> position
    position <= 4f -> 2f + (position - 2f) * 3f
    else -> 8f + (position - 4f) * 8f
}

private fun applyMonitorPreset(session: NativeKaraokeSession?, enabled: Boolean, gain: Float, preset: Int) {
    session?.setMonitorPreset(if (enabled) gain else 0f, preset)
}

private suspend fun configureMonitor(
    session: NativeKaraokeSession,
    enabled: Boolean,
    gain: Float,
    preset: Int,
): Pair<Boolean, Int> = withContext(Dispatchers.IO) {
    if (enabled) {
        session.setExclusive(true)
        session.setMonitorPreset(gain, preset)
    } else {
        session.setMonitorPreset(0f, preset)
        session.setExclusive(false)
    }
    session.isExclusive() to session.monitorLatencyMs()
}

@Composable
private fun whiteSliderColors() = SliderDefaults.colors(
    thumbColor = Color.White,
    activeTrackColor = Color.White,
    inactiveTrackColor = Color.White.copy(alpha = 0.18f),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopKaraokeScreen(
    track: Track,
    lyrics: ParsedLyrics,
    ambientPalette: AmbientPalette,
    fluidAmbientEnabled: Boolean,
    sourceAudioPathProvider: suspend () -> Path?,
    store: KaraokeLocalStore,
    serverClient: KaraokeServerClient = remember { KaraokeServerClient() },
    lyricsProvider: (suspend () -> ParsedLyrics)? = null,
    prepManager: KaraokePrepManager? = null,
    coverUrlFallback: String? = null,
    onOpenSettings: () -> Unit = {},
    onExit: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val guard = remember { KaraokeResourceGuard() }
    val preview = remember { KaraokeWavPreview() }

    val songKey = remember(track.title, track.artist) { karaokeSongKey(track.title, track.artist) }
    val stemKey = remember(songKey, track.durationMs) { karaokeStemKey(songKey, track.durationMs) }
    val initialDeviceName = remember {
        runCatching { NativeKaraokeEngine.defaultOutputDeviceName() }
            .getOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: "默认输出设备"
    }
    var defaultDeviceName by remember { mutableStateOf(initialDeviceName) }
    var playbackDevices by remember { mutableStateOf<List<KaraokeAudioDevice>>(emptyList()) }
    var captureDevices by remember { mutableStateOf<List<KaraokeAudioDevice>>(emptyList()) }
    var selectedPlaybackIndex by remember { mutableIntStateOf(-1) }
    var selectedCaptureIndex by remember { mutableIntStateOf(-1) }
    var showDeviceMenu by remember { mutableStateOf(false) }
    val initialMonitorConfig = remember {
        runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
    }
    var monitorEnabled by remember { mutableStateOf(initialMonitorConfig.monitorEnabled) }
    var monitorGain by remember {
        mutableFloatStateOf(initialMonitorConfig.monitorGain.takeIf { it.isFinite() }?.coerceIn(0f, 24f) ?: 0.75f)
    }
    var monitorPreset by remember {
        mutableIntStateOf(initialMonitorConfig.monitorPreset.coerceIn(0, 3))
    }
    var singingAccVol by remember {
        mutableFloatStateOf(initialMonitorConfig.singingAccGain.coerceIn(0.1f, 1.0f))
    }
    var monitorHint by remember { mutableStateOf<String?>(null) }
    var monitorExclusiveActive by remember { mutableStateOf(false) }
    var monitorLatencyMs by remember { mutableIntStateOf(0) }
    val applyMonitorMode: (NativeKaraokeSession?, Boolean, Float, Int) -> Unit = { session, enabled, gain, preset ->
        if (session == null) {
            monitorExclusiveActive = false
            monitorLatencyMs = 0
        } else {
            scope.launch {
                val (exclusive, latency) = configureMonitor(session, enabled, gain, preset)
                monitorExclusiveActive = enabled && exclusive
                monitorLatencyMs = latency
            }
        }
    }
    val persistMonitorConfig: (Boolean, Float, Int) -> Unit = { enabled, gain, preset ->
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val latest = store.loadConfig()
                    store.saveConfig(
                        latest.copy(
                            monitorEnabled = enabled,
                            monitorGain = gain,
                            monitorPreset = preset,
                        )
                    )
                }
            }
        }
    }
    val persistSingingAccGain: (Float) -> Unit = { accGain ->
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val latest = store.loadConfig()
                    store.saveConfig(latest.copy(singingAccGain = accGain))
                }
            }
        }
    }
    val deviceName = playbackDevices
        .firstOrNull { selectedPlaybackIndex >= 0 && it.index == selectedPlaybackIndex }
        ?.name?.trim()?.takeIf { it.isNotEmpty() }
        ?: defaultDeviceName
    val latencyProfileKey = remember(deviceName) { karaokeLatencyProfileKey(deviceName) }
    val coverUrl = track.coverUrl?.takeIf { it.isNotBlank() }
        ?: track.alternates.firstNotNullOfOrNull { it.coverUrl?.takeIf(String::isNotBlank) }
        ?: coverUrlFallback

    var stage by remember { mutableStateOf(KaraokeStage.PREPARE) }
    val autoEnterAi = remember(track.id, stemKey, prepManager) {
        if (prepManager == null) {
            false
        } else {
            val active = prepManager.activeJob.value
            val activeMatches = active != null && active.stemKey == stemKey && active.error == null
            activeMatches || prepManager.hasValidLocalAiCache(stemKey)
        }
    }
    var selectedMode by remember(track.id, stemKey) {
        mutableStateOf(
            if (autoEnterAi || runCatching { store.loadConfig().isKaraokeReady }.getOrDefault(false)) {
                DesktopKaraokeMode.AI_FULL
            } else {
                DesktopKaraokeMode.LOCAL_FAST
            }
        )
    }
    var useLocalAiForPrep by remember {
        mutableStateOf(runCatching { store.loadConfig().useLocalAiCompute }.getOrDefault(false))
    }
    var autoUploadForPrep by remember {
        mutableStateOf(runCatching { store.loadConfig().autoUploadLocalStems }.getOrDefault(false))
    }
    var selectedPymssModelForPrep by remember {
        mutableStateOf(runCatching { store.loadConfig().resolvedPymssModel }.getOrDefault(KaraokePymssModel.BS_ROFORMER_HYPERACE_V2))
    }
    var pymssModelMenuExpanded by remember { mutableStateOf(false) }
    val pymssAddonInstalled = remember(store) {
        runCatching { KaraokePymssRunner.isInstalled(store.pymssAddonDir()) }.getOrDefault(false)
    }
    var hasStartedPrep by remember(track.id, stemKey) { mutableStateOf(autoEnterAi) }
    var showConfigDialog by remember { mutableStateOf(false) }
    var fastStems by remember(track.id, stemKey) { mutableStateOf<PreparedKaraokeStems?>(null) }
    var fastReady by remember(track.id, stemKey) { mutableStateOf(false) }
    var fastPreparing by remember(track.id, stemKey) { mutableStateOf(false) }
    var fastProgress by remember(track.id, stemKey) { mutableFloatStateOf(0f) }
    var fastStep by remember(track.id, stemKey) { mutableStateOf("准备中…") }
    var fastError by remember(track.id, stemKey) { mutableStateOf<String?>(null) }
    var serverConfig by remember { mutableStateOf(KaraokeServerConfig()) }
    var latencyProfileMs by remember { mutableStateOf<Int?>(null) }
    var resolvedLyrics by remember(track.id) { mutableStateOf(lyrics) }
    LaunchedEffect(lyrics) {
        if (lyrics.lines.isNotEmpty()) resolvedLyrics = lyrics
    }

    // Stage 1 · 准备与历史
    val initialPrep = remember(track.id, stemKey, prepManager) {
        prepManager?.activeJob?.value?.takeIf { it.stemKey == stemKey }
    }
    val prepFlow = remember(prepManager) {
        prepManager?.activeJob ?: MutableStateFlow<DesktopKaraokePrepState?>(null)
    }
    val prepState by prepFlow.collectAsState()
    var prepared by remember { mutableStateOf(initialPrep?.let(::preparedStemsFromState)) }
    var prepStep by remember { mutableStateOf(initialPrep?.step ?: "准备中…") }
    var prepProgress by remember { mutableFloatStateOf(initialPrep?.progress ?: 0f) }
    var prepError by remember { mutableStateOf(initialPrep?.error) }
    var prepOrigin by remember { mutableStateOf(initialPrep?.origin) }
    var cloudUploaded by remember { mutableStateOf(initialPrep?.cloudUploaded ?: false) }
    var cloudUploadState by remember { mutableStateOf(initialPrep?.cloudUploadState) }
    var records by remember { mutableStateOf<List<KaraokeRecord>>(emptyList()) }
    var historyTick by remember { mutableIntStateOf(0) }
    var historyMessage by remember { mutableStateOf<String?>(null) }
    var deletingRecordId by remember { mutableStateOf<String?>(null) }
    var previewingRecordId by remember { mutableStateOf<String?>(null) }

    // Stage 2 · 演唱
    var singAttempt by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var singingPlaying by remember { mutableStateOf(false) }
    var currentSungMidi by remember { mutableStateOf<Float?>(null) }
    var recentSungTrail by remember { mutableStateOf<List<Pair<Long, Float>>>(emptyList()) }
    var hitQuality by remember { mutableStateOf(PitchHitQuality.IDLE) }
    var totalScore by remember { mutableFloatStateOf(0f) }
    var combo by remember { mutableIntStateOf(0) }
    var lastLineGrade by remember { mutableStateOf<String?>(null) }
    var liveSummary by remember { mutableStateOf(KaraokeScoreSummary(0f, 0f, 0f, "B")) }
    var origVocalVol by remember { mutableFloatStateOf(0.25f) }
    var lyricOffsetMs by remember { mutableIntStateOf(0) }
    var pitchSemitones by remember { mutableIntStateOf(0) }
    var activeScorer by remember { mutableStateOf<KaraokeScorer?>(null) }
    val pitchCanvasHolder = remember { PitchCanvasHolder() }

    // Stage 3 · 结算调音
    var recGain by remember { mutableFloatStateOf(1.0f) }
    var accGain by remember { mutableFloatStateOf(0.85f) }
    var reverbPreset by remember { mutableStateOf(ReverbPreset.KTV) }
    var delayOffsetMs by remember { mutableIntStateOf(0) }
    var reviewPlaying by remember { mutableStateOf(false) }
    var reviewPositionMs by remember { mutableLongStateOf(0L) }
    var reviewDurationMs by remember { mutableLongStateOf(0L) }
    var reviewError by remember { mutableStateOf<String?>(null) }
    var savedRecord by remember { mutableStateOf<KaraokeRecord?>(null) }
    var actionBusy by remember { mutableStateOf(false) }
    var actionMessage by remember { mutableStateOf<String?>(null) }

    val activeStems = if (selectedMode == DesktopKaraokeMode.LOCAL_FAST) fastStems else prepared

    // 过滤歌词开始前的纯前奏伴奏误检音符，并按升降调实时偏移参考音高条
    val effectivePitchTrack = remember(activeStems?.pitchTrack, resolvedLyrics, pitchSemitones) {
        val base = activeStems?.pitchTrack ?: PitchTrack()
        val firstLyricMs = resolvedLyrics.lines.firstOrNull()?.timeMs
        val filtered = if (firstLyricMs == null) base
        else base.copy(bars = base.bars.filterNot { it.endMs < firstLyricMs - 400L })
        if (pitchSemitones == 0) filtered
        else filtered.copy(bars = filtered.bars.map { it.copy(midi = it.midi + pitchSemitones) })
    }
    val offlineMode = selectedMode == DesktopKaraokeMode.AI_FULL &&
        (prepOrigin == KaraokeStemOrigin.OFFLINE_MIDSIDE ||
            prepared?.notice?.contains("离线") == true)

    val exitKaraoke = {
        preview.stop()
        guard.disposeAll()
        onExit()
    }

    DisposableEffect(Unit) {
        onDispose {
            preview.stop()
            guard.disposeAll()
        }
    }

    // Stage 1 · 实时感知音频设备变化（每 2 秒轻量刷新）
    LaunchedEffect(stage) {
        if (stage != KaraokeStage.PREPARE) {
            showDeviceMenu = false
            return@LaunchedEffect
        }
        while (isActive) {
            val snapshot = withContext(Dispatchers.IO) {
                val playback = runCatching { NativeKaraokeEngine.listPlaybackDevices() }.getOrDefault(emptyList())
                val capture = runCatching { NativeKaraokeEngine.listCaptureDevices() }.getOrDefault(emptyList())
                val defaultName = runCatching { NativeKaraokeEngine.defaultOutputDeviceName() }
                    .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                Triple(playback, capture, defaultName)
            }
            playbackDevices = snapshot.first
            captureDevices = snapshot.second
            val latestDefault = snapshot.third
            if (latestDefault != null && latestDefault != defaultDeviceName) {
                defaultDeviceName = latestDefault
            }
            delay(2_000)
        }
    }

    LaunchedEffect(latencyProfileKey) {
        latencyProfileMs = withContext(Dispatchers.IO) {
            runCatching { store.getLatency(latencyProfileKey)?.latencyMs }.getOrNull()
        }
    }

    LaunchedEffect(monitorHint) {
        if (monitorHint != null) {
            delay(3_000L)
            monitorHint = null
        }
    }

    // 历史记录：本地优先，已配置服务端时异步拉取增量成绩与延迟档案
    LaunchedEffect(songKey, historyTick) {
        val cfg = withContext(Dispatchers.IO) {
            runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        }
        serverConfig = cfg
        records = withContext(Dispatchers.IO) {
            runCatching { store.listRecords(songKey) }.getOrDefault(emptyList())
        }
        if (!cfg.isConfigured) return@LaunchedEffect
        try {
            val since = records.maxOfOrNull { it.updatedAt } ?: 0L
            val remoteRecords = withContext(Dispatchers.IO) {
                serverClient.pullRecords(cfg, since).getOrThrow().second
            }
            if (remoteRecords.isNotEmpty()) {
                withContext(Dispatchers.IO) {
                    val activeLocal = store.listRecords().associateBy { it.recordId }
                    for (remote in remoteRecords) {
                        val local = activeLocal[remote.recordId]
                        when {
                            remote.deleted -> if (local != null) store.deleteRecord(remote.recordId)
                            local == null -> store.saveRecord(remote)
                            remote.updatedAt > local.updatedAt -> store.saveRecord(
                                remote.copy(localAudioPath = local.localAudioPath)
                            )
                        }
                    }
                }
                records = withContext(Dispatchers.IO) { store.listRecords(songKey) }
            }
            val remoteProfiles = withContext(Dispatchers.IO) {
                serverClient.pullLatencyProfiles(cfg).getOrNull()
            }
            if (!remoteProfiles.isNullOrEmpty()) {
                withContext(Dispatchers.IO) {
                    for (profile in remoteProfiles) {
                        val local = store.getLatency(profile.profileKey)
                        if (local == null || profile.updatedAt > local.updatedAt) {
                            store.saveLatency(profile)
                        }
                    }
                }
                latencyProfileMs = withContext(Dispatchers.IO) {
                    runCatching { store.getLatency(latencyProfileKey)?.latencyMs }.getOrNull()
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            historyMessage = "服务端成绩同步暂不可用：${error.message ?: "网络错误"}"
        }
    }

    // 接入应用级后台伴奏准备（离开 K 歌页后任务继续在后台运行）
    LaunchedEffect(prepState, prepManager) {
        if (prepManager == null) return@LaunchedEffect
        val state = prepState ?: return@LaunchedEffect
        if (state.stemKey != stemKey) return@LaunchedEffect
        if (state.error == null) hasStartedPrep = true
        prepStep = state.step
        prepProgress = state.progress
        prepError = state.error
        prepOrigin = state.origin
        cloudUploaded = state.cloudUploaded
        cloudUploadState = state.cloudUploadState
        prepared = preparedStemsFromState(state)
    }

    // 并发补拉歌词
    LaunchedEffect(track.id) {
        if (resolvedLyrics.isEmpty && lyricsProvider != null) {
            val fetched = try {
                lyricsProvider.invoke()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                ParsedLyrics()
            }
            if (fetched.lines.isNotEmpty()) resolvedLyrics = fetched
        }
    }

    // 仅当本曲已有后台准备任务/有效本地 AI 缓存时才自动进入 AI 模式，否则停留模式选择页
    LaunchedEffect(track.id, stemKey, prepManager, autoEnterAi) {
        if (prepManager != null && autoEnterAi) {
            prepManager.startOrReuse(track, sourceAudioProvider = sourceAudioPathProvider)
        }
    }

    // Stage 2 · 打开双轨引擎并每 25ms 轮询位置 / 麦克风采样
    LaunchedEffect(stage, singAttempt) {
        if (stage != KaraokeStage.SINGING) return@LaunchedEffect
        val stems = activeStems
        if (stems == null) {
            prepError = "伴奏尚未准备完成"
            stage = KaraokeStage.PREPARE
            return@LaunchedEffect
        }
        guard.closeSession()
        guard.deleteRecFiles()
        val recDir = withContext(Dispatchers.IO) { Files.createTempDirectory("lx-karaoke-sing-") }
        val recPath = recDir.resolve("rec.pcm")
        withContext(Dispatchers.IO) {
            Files.createDirectories(recDir)
            if (!Files.exists(recPath)) Files.createFile(recPath)
        }
        guard.recDir = recDir
        guard.recPcm = recPath
        val session = try {
            withContext(Dispatchers.IO) {
                NativeKaraokeEngine.open(
                    stems.accPcm,
                    stems.vocPcm,
                    recPath,
                    enableMic = true,
                    playbackDeviceIndex = selectedPlaybackIndex,
                    captureDeviceIndex = selectedCaptureIndex,
                )
            }
        } catch (cancel: CancellationException) {
            guard.deleteRecFiles()
            throw cancel
        } catch (error: Throwable) {
            guard.deleteRecFiles()
            prepError = "无法启动演唱引擎：${error.message ?: error.javaClass.simpleName}"
            stage = KaraokeStage.PREPARE
            return@LaunchedEffect
        }
        guard.session = session
        val bluetoothOutput = isBluetoothOutput(deviceName)
        if (bluetoothOutput && monitorEnabled) {
            monitorEnabled = false
            monitorHint = BLUETOOTH_MONITOR_HINT
        }
        val monitorOn = monitorEnabled && !bluetoothOutput
        val (monitorExclusive, monitorLatency) = configureMonitor(session, monitorOn, monitorGain, monitorPreset)
        monitorExclusiveActive = monitorOn && monitorExclusive
        monitorLatencyMs = monitorLatency
        session.setGains(singingAccVol, origVocalVol)
        session.setPitchShift(pitchSemitones.toFloat())
        session.play()
        singingPlaying = true

        val detector = YinPitchDetector(NativeKaraokeEngine.SAMPLE_RATE, 2048)
        val ring = FloatArray(2048)
        val frame = FloatArray(2048)
        val micBuf = FloatArray(4096)
        var ringPos = 0
        var ringFilled = 0
        var sinceEval = 0
        val hopSamples = NativeKaraokeEngine.SAMPLE_RATE * 20 / 1000
        val lines = resolvedLyrics.lines
        val firstLineMs = lines.firstOrNull()?.timeMs
        val scoringPitchTrack = if (firstLineMs == null) stems.pitchTrack
        else stems.pitchTrack.copy(bars = stems.pitchTrack.bars.filterNot { it.endMs < firstLineMs - 400L })
        val scorer = if (selectedMode == DesktopKaraokeMode.AI_FULL) {
            KaraokeScorer(scoringPitchTrack).apply { semitoneOffset = pitchSemitones.toFloat() }
        } else null
        activeScorer = scorer
        pitchCanvasHolder.reset()
        var scoredLineIndex = -1
        var lastPolledPos = 0L
        try {
            while (isActive) {
                delay(25)
                if (guard.session !== session) break
                val pos = session.positionMs()
                positionMs = pos
                val playingNow = session.isPlaying()
                if (playingNow != singingPlaying) singingPlaying = playingNow

                val read = session.pollMic(micBuf, micBuf.size)
                if (scorer != null) {
                    if (pos < lastPolledPos - 400L) {
                        // 回退重录后，评分句索引与实时轨迹对齐到新的播放位置
                        scoredLineIndex = lines.indices.lastOrNull { index ->
                            karaokeLineEndMs(lines, index, track.durationMs) <= pos
                        } ?: -1
                        pitchCanvasHolder.reset()
                        recentSungTrail = emptyList()
                    }
                    if (read > 0) {
                        for (i in 0 until read) {
                            ring[ringPos] = micBuf[i]
                            ringPos += 1
                            if (ringPos >= ring.size) ringPos = 0
                            if (ringFilled < ring.size) ringFilled += 1
                            sinceEval += 1
                        }
                    }
                    if (ringFilled >= ring.size && sinceEval >= hopSamples) {
                        sinceEval = 0
                        for (i in 0 until ring.size) {
                            frame[i] = ring[(ringPos + i) % ring.size]
                        }
                        val midi = detector.detectMidi(frame)
                        val (trailSnapshot, filteredMidi) = pitchCanvasHolder.push(pos, midi)
                        currentSungMidi = filteredMidi
                        recentSungTrail = trailSnapshot

                        val scoringActive = firstLineMs == null || pos >= firstLineMs
                        if (scoringActive) {
                            val hit = scorer.evaluateFrame(pos, midi)
                            hitQuality = when (hit.verdict) {
                                PitchVerdict.PERFECT -> PitchHitQuality.PERFECT
                                PitchVerdict.GOOD -> PitchHitQuality.GOOD
                                PitchVerdict.MISS -> PitchHitQuality.MISS
                                null -> PitchHitQuality.IDLE
                            }
                            combo = hit.combo
                            val summary = scorer.summary()
                            totalScore = summary.totalScore
                            liveSummary = summary
                        }
                    }

                    // 每完成一句歌词自动弹出句评级
                    while (scoredLineIndex + 1 < lines.size) {
                        val index = scoredLineIndex + 1
                        val line = lines[index]
                        val lineEndMs = karaokeLineEndMs(lines, index, track.durationMs)
                        if (pos < lineEndMs) break
                        val grade = scorer.finishLine(line.timeMs, lineEndMs)
                        scoredLineIndex = index
                        if (grade != null) lastLineGrade = grade
                    }
                }
                lastPolledPos = pos
            }
        } finally {
            if (activeScorer === scorer) activeScorer = null
            if (guard.session === session) guard.closeSession()
        }
    }

    // Stage 3 · 自动打开试听混音引擎
    LaunchedEffect(stage) {
        if (stage != KaraokeStage.REVIEW) return@LaunchedEffect
        val stems = activeStems
        val recPath = guard.recPcm
        guard.closeReview()
        if (stems == null || recPath == null) {
            reviewError = "缺少试听所需的音频数据"
            return@LaunchedEffect
        }
        reviewError = null
        try {
            val review = withContext(Dispatchers.IO) {
                NativeKaraokeEngine.openReview(
                    stems.accPcm,
                    recPath,
                    playbackDeviceIndex = selectedPlaybackIndex,
                )
            }
            guard.review = review
            review.setPitchShift(pitchSemitones.toFloat())
            review.setMix(accGain, recGain, delayOffsetMs, reverbPreset.wet)
            reviewDurationMs = review.durationMs()
            reviewPlaying = false
            reviewPositionMs = 0L
            while (isActive) {
                delay(150)
                if (guard.review !== review) break
                reviewPlaying = review.isPlaying()
                reviewPositionMs = review.positionMs()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            reviewError = "无法打开试听混音：${error.message ?: error.javaClass.simpleName}"
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        FluidAmbientBackground(
            palette = ambientPalette,
            enabled = fluidAmbientEnabled,
            immersive = true,
        )

        when (stage) {
            KaraokeStage.PREPARE -> {
                val stems = prepared
                Column(
                    modifier = Modifier.fillMaxSize().padding(top = 48.dp, start = 32.dp, end = 32.dp, bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 顶栏
                    Row(
                        modifier = Modifier.widthIn(max = 980.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .clickable(onClick = exitKaraoke)
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回",
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "返回",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White,
                            )
                        }
                        val deviceCapsuleShape = RoundedCornerShape(50)
                        Row(
                            modifier = Modifier
                                .widthIn(max = 320.dp)
                                .clip(deviceCapsuleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(1.dp, Color.White.copy(alpha = 0.12f), deviceCapsuleShape)
                                .clickable { showDeviceMenu = true }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "输出 · $deviceName" +
                                    if (latencyProfileMs != null) " · 延迟 ${latencyProfileMs}ms" else " · 默认延迟",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.82f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = "切换音频设备",
                                tint = Color.White.copy(alpha = 0.82f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }

                    val startSinging: () -> Unit = {
                        preview.stop()
                        previewingRecordId = null
                        historyMessage = null
                        positionMs = 0L
                        singingPlaying = false
                        currentSungMidi = null
                        recentSungTrail = emptyList()
                        hitQuality = PitchHitQuality.IDLE
                        totalScore = 0f
                        combo = 0
                        lastLineGrade = null
                        liveSummary = KaraokeScoreSummary(0f, 0f, 0f, "B")
                        origVocalVol = 0.25f
                        lyricOffsetMs = 0
                        actionBusy = false
                        actionMessage = null
                        stage = KaraokeStage.SINGING
                        singAttempt++
                    }

                    val startFastPrep: () -> Unit = {
                        if (!fastPreparing) {
                            fastReady = false
                            fastStems = null
                            fastError = null
                            fastPreparing = true
                            fastProgress = 0.05f
                            fastStep = "读取本曲音频…"
                            scope.launch {
                                try {
                                    val tempDir = withContext(Dispatchers.IO) {
                                        Files.createTempDirectory("lx-karaoke-fast-")
                                    }
                                    guard.deleteFastFiles()
                                    guard.fastDir = tempDir
                                    val source = withContext(Dispatchers.IO) { sourceAudioPathProvider() }
                                        ?: error("无法获取本曲音频文件")
                                    val decodedPcm = tempDir.resolve("decoded.pcm")
                                    fastStep = "解码本曲音频…"
                                    fastProgress = 0.2f
                                    withContext(Dispatchers.IO) {
                                        NativeKaraokeEngine.decodeToPcm(source, decodedPcm)
                                    }
                                    fastStep = "分离伴奏与人声…"
                                    fastProgress = 0.55f
                                    val accPcm = tempDir.resolve("acc.pcm")
                                    val vocPcm = tempDir.resolve("voc.pcm")
                                    withContext(Dispatchers.IO) {
                                        separateMidSidePcmFiles(decodedPcm, accPcm, vocPcm)
                                        runCatching { Files.deleteIfExists(decodedPcm) }
                                    }
                                    fastStep = "准备就绪"
                                    fastProgress = 1f
                                    fastStems = PreparedKaraokeStems(
                                        accPcm = accPcm,
                                        vocPcm = vocPcm,
                                        pitchTrack = PitchTrack(version = 2),
                                        tempDir = tempDir,
                                        notice = null,
                                    )
                                    fastReady = true
                                } catch (cancel: CancellationException) {
                                    guard.deleteFastFiles()
                                    throw cancel
                                } catch (error: Throwable) {
                                    guard.deleteFastFiles()
                                    fastReady = false
                                    fastStems = null
                                    fastError = error.message?.takeIf { it.isNotBlank() } ?: "极速伴奏准备失败"
                                } finally {
                                    fastPreparing = false
                                }
                            }
                        }
                    }

                    val startAiPrep: (Boolean) -> Unit = { force ->
                        val local = useLocalAiForPrep
                        val cfg = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
                        if (!local && !cfg.isConfigured) {
                            showConfigDialog = true
                        } else {
                            hasStartedPrep = true
                            prepError = null
                            if (force) prepared = null
                            if (prepManager != null) {
                                val chosenPymss = if (local && pymssAddonInstalled && cfg.usePymssGpu) selectedPymssModelForPrep else null
                                prepManager.startOrReuse(
                                    track = track,
                                    forceRegenerate = force,
                                    overrideUseLocalAi = local,
                                    overrideAutoUpload = if (local) autoUploadForPrep else null,
                                    overridePymssModel = chosenPymss,
                                    sourceAudioProvider = sourceAudioPathProvider,
                                )
                            } else {
                                prepared = null
                                prepOrigin = null
                                cloudUploaded = false
                                cloudUploadState = null
                                prepProgress = 0.02f
                                prepStep = "读取本曲配置与缓存…"
                                scope.launch {
                                    try {
                                        val preparedStems = prepareKaraokeStems(
                                            track = track,
                                            songKey = songKey,
                                            stemKey = stemKey,
                                            store = store,
                                            serverClient = serverClient,
                                            sourceAudioPathProvider = sourceAudioPathProvider,
                                            onProgress = { step, progress ->
                                                prepStep = step
                                                prepProgress = progress.coerceIn(0f, 1f)
                                            },
                                        )
                                        prepared = preparedStems
                                        preparedStems.tempDir?.let { guard.offlineDir = it }
                                        prepStep = "准备就绪"
                                        prepProgress = 1f
                                    } catch (cancel: CancellationException) {
                                        throw cancel
                                    } catch (error: Throwable) {
                                        prepError = error.message?.takeIf { it.isNotBlank() } ?: "伴奏准备失败"
                                    }
                                }
                            }
                        }
                    }

                    val actionPanel: @Composable () -> Unit = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            AmbientVeil(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Text(
                                        text = "选择演唱模式",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        KaraokeModeCard(
                                            title = "🎵 本地极速伴奏（清唱版）",
                                            subtitle = "免服务器 · 几秒出声 · 仅伴奏与歌词（无音高打分）",
                                            selected = selectedMode == DesktopKaraokeMode.LOCAL_FAST,
                                            onClick = { selectedMode = DesktopKaraokeMode.LOCAL_FAST },
                                            modifier = Modifier.weight(1f),
                                        )
                                        KaraokeModeCard(
                                            title = "✨ AI 完整 K 歌（打分版）",
                                            subtitle = "AI 精准分离 · 音乐半音平稳音高轨 · 实时打分",
                                            selected = selectedMode == DesktopKaraokeMode.AI_FULL,
                                            onClick = { selectedMode = DesktopKaraokeMode.AI_FULL },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            }
                            AmbientVeil(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(22.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    if (selectedMode == DesktopKaraokeMode.LOCAL_FAST) {
                                        val fast = fastStems
                                        when {
                                            fastReady && fast != null -> {
                                                Text(
                                                    text = "极速伴奏已就绪",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color.White,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                Text(
                                                    text = "仅伴奏与歌词，不运行音高打分",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color.White.copy(alpha = 0.68f),
                                                )
                                                KaraokePrimaryButton(
                                                    onClick = startSinging,
                                                    modifier = Modifier.height(52.dp).widthIn(min = 220.dp),
                                                ) {
                                                    Icon(Icons.Rounded.Mic, contentDescription = null)
                                                    Spacer(Modifier.width(8.dp))
                                                    Text("开始演唱", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                            fastError != null -> {
                                                Text(
                                                    text = "极速伴奏准备失败",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color(0xFFFDA4AF),
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                Text(
                                                    text = fastError.orEmpty(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color.White.copy(alpha = 0.72f),
                                                    textAlign = TextAlign.Center,
                                                )
                                                KaraokePrimaryButton(onClick = startFastPrep) { Text("重试") }
                                            }
                                            fastPreparing -> {
                                                Text(
                                                    text = fastStep,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color.White,
                                                )
                                                LinearProgressIndicator(
                                                    progress = { fastProgress },
                                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)),
                                                    color = Color.White,
                                                    trackColor = Color.White.copy(alpha = 0.14f),
                                                )
                                                Text(
                                                    text = "${(fastProgress * 100).roundToInt()}%",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = Color.White.copy(alpha = 0.6f),
                                                    fontFamily = FontFamily.Monospace,
                                                )
                                            }
                                            else -> {
                                                Text(
                                                    text = "本地极速伴奏（清唱版）",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color.White,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                Text(
                                                    text = "直接在本机解码并做中置声道分离，几秒即可开唱，不会写入 AI 缓存。",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color.White.copy(alpha = 0.68f),
                                                    textAlign = TextAlign.Center,
                                                )
                                                KaraokePrimaryButton(
                                                    onClick = startFastPrep,
                                                    modifier = Modifier.height(52.dp).widthIn(min = 220.dp),
                                                ) {
                                                    Text("准备极速伴奏", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                    } else {
                                        if (!hasStartedPrep || stems != null || prepError != null) {
                                            Column(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    KaraokePresetPill(
                                                        text = if (pymssAddonInstalled && serverConfig.usePymssGpu) "本机 GPU AI" else "本机电脑 AI",
                                                        selected = useLocalAiForPrep,
                                                        onClick = { useLocalAiForPrep = true },
                                                    )
                                                    KaraokePresetPill(
                                                        text = "服务端 AI",
                                                        selected = !useLocalAiForPrep,
                                                        onClick = { useLocalAiForPrep = false },
                                                    )
                                                }
                                                if (useLocalAiForPrep && pymssAddonInstalled && serverConfig.usePymssGpu) {
                                                    Box {
                                                        KaraokeGhostButton(
                                                            onClick = { pymssModelMenuExpanded = true },
                                                            modifier = Modifier.height(36.dp),
                                                        ) {
                                                            Text(
                                                                text = "GPU 模型：${selectedPymssModelForPrep.shortLabel}",
                                                                style = MaterialTheme.typography.labelMedium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                            )
                                                            Spacer(Modifier.width(4.dp))
                                                            Icon(
                                                                imageVector = Icons.Rounded.ExpandMore,
                                                                contentDescription = "选择 GPU 模型",
                                                                modifier = Modifier.size(16.dp),
                                                            )
                                                        }
                                                        DropdownMenu(
                                                            expanded = pymssModelMenuExpanded,
                                                            onDismissRequest = { pymssModelMenuExpanded = false },
                                                        ) {
                                                            KaraokePymssModel.entries.forEach { option ->
                                                                DropdownMenuItem(
                                                                    text = {
                                                                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                                            Text(
                                                                                text = option.label,
                                                                                style = MaterialTheme.typography.bodyMedium,
                                                                                fontWeight = if (option == selectedPymssModelForPrep) FontWeight.SemiBold else FontWeight.Normal,
                                                                            )
                                                                            Text(
                                                                                text = option.description,
                                                                                style = MaterialTheme.typography.bodySmall,
                                                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                            )
                                                                        }
                                                                    },
                                                                    onClick = {
                                                                        selectedPymssModelForPrep = option
                                                                        pymssModelMenuExpanded = false
                                                                    },
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                if (useLocalAiForPrep && serverConfig.isConfigured) {
                                                    KaraokePresetPill(
                                                        text = "解析后上传云端缓存",
                                                        selected = autoUploadForPrep,
                                                        onClick = { autoUploadForPrep = !autoUploadForPrep },
                                                    )
                                                }
                                            }
                                        }
                                        when {
                                            !hasStartedPrep -> {
                                                Text(
                                                    text = "AI 完整 K 歌（打分版）",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color.White,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                Text(
                                                    text = "AI 精准分离伴奏与人声，并生成音乐半音平稳音高轨用于实时打分。",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color.White.copy(alpha = 0.68f),
                                                    textAlign = TextAlign.Center,
                                                )
                                                KaraokePrimaryButton(
                                                    onClick = { startAiPrep(false) },
                                                    modifier = Modifier.height(52.dp).widthIn(min = 220.dp),
                                                ) {
                                                    Text("准备 AI 伴奏", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                            stems != null -> {
                                                Text(
                                                    text = if (offlineMode) "本地伴奏已就绪" else "AI 伴奏已就绪",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color.White,
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                stems.notice?.takeIf { it.isNotBlank() && it != OFFLINE_STEM_NOTICE }?.let { notice ->
                                                    Text(
                                                        text = notice,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        color = Color.White.copy(alpha = 0.72f),
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                                Text(
                                                    text = "共 ${stems.pitchTrack.bars.size} 个参考音段",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color.White.copy(alpha = 0.68f),
                                                )
                                                KaraokePrimaryButton(
                                                    onClick = startSinging,
                                                    modifier = Modifier.height(52.dp).widthIn(min = 220.dp),
                                                ) {
                                                    Icon(Icons.Rounded.Mic, contentDescription = null)
                                                    Spacer(Modifier.width(8.dp))
                                                    Text("开始演唱", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                                }
                                                val cachedModelName = remember(stems, stemKey) {
                                                    prepManager?.cachedStemModel(stemKey)
                                                }
                                                val modelChanged = useLocalAiForPrep &&
                                                    pymssAddonInstalled &&
                                                    serverConfig.usePymssGpu &&
                                                    cachedModelName != null &&
                                                    cachedModelName != selectedPymssModelForPrep.catalogName
                                                KaraokeGhostButton(
                                                    onClick = { startAiPrep(true) },
                                                    modifier = Modifier.height(40.dp),
                                                ) {
                                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(if (modelChanged) "用「${selectedPymssModelForPrep.shortLabel}」重新生成" else "重新生成")
                                                }
                                                if (prepManager != null &&
                                                    prepOrigin == KaraokeStemOrigin.LOCAL_AI &&
                                                    serverConfig.isConfigured &&
                                                    !cloudUploaded
                                                ) {
                                                    KaraokeGhostButton(
                                                        onClick = { prepManager?.uploadActiveStemsToCloud() },
                                                        modifier = Modifier.fillMaxWidth(),
                                                    ) {
                                                        Text("☁️ 上传伴奏到云端（供手机秒开）")
                                                    }
                                                }
                                                cloudUploadState?.takeIf { it.isNotBlank() }?.let { uploadState ->
                                                    Text(
                                                        text = uploadState,
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = Color.White.copy(alpha = if (cloudUploaded) 0.84f else 0.66f),
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                                if (offlineMode) {
                                                    OfflineModeHint(modifier = Modifier.fillMaxWidth())
                                                }
                                            }
                                            prepError != null -> {
                                                Text(
                                                    text = "伴奏准备失败",
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color(0xFFFDA4AF),
                                                    fontWeight = FontWeight.SemiBold,
                                                )
                                                Text(
                                                    text = prepError.orEmpty(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = Color.White.copy(alpha = 0.72f),
                                                    textAlign = TextAlign.Center,
                                                )
                                                KaraokePrimaryButton(onClick = { startAiPrep(false) }) { Text("重试") }
                                            }
                                            else -> {
                                                Text(
                                                    text = prepStep,
                                                    style = MaterialTheme.typography.titleMedium,
                                                    color = Color.White,
                                                )
                                                LinearProgressIndicator(
                                                    progress = { prepProgress },
                                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)),
                                                    color = Color.White,
                                                    trackColor = Color.White.copy(alpha = 0.14f),
                                                )
                                                Text(
                                                    text = "${(prepProgress * 100).roundToInt()}%",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = Color.White.copy(alpha = 0.6f),
                                                    fontFamily = FontFamily.Monospace,
                                                )
                                                if (prepManager != null) {
                                                    TextButton(onClick = exitKaraoke) {
                                                        Text(
                                                            text = "后台准备（边听边等）",
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = Color.White.copy(alpha = 0.78f),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val historySection: @Composable () -> Unit = {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "本曲 K 歌记录",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White,
                                )
                                Text(
                                    text = "${records.size} 条",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.55f),
                                )
                            }
                            historyMessage?.let { message ->
                                Text(
                                    text = message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                            }
                            if (records.isEmpty()) {
                                Text(
                                    text = "还没有演唱记录，唱完第一遍后会留在这里",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color.White.copy(alpha = 0.52f),
                                    modifier = Modifier.padding(vertical = 10.dp),
                                )
                            } else {
                                records.forEach { record ->
                                    val audioPath = record.localAudioPath
                                        ?.let { runCatching { Path.of(it) }.getOrNull() }
                                        ?.takeIf { runCatching { Files.isRegularFile(it) }.getOrDefault(false) }
                                    HistoryRecordCard(
                                        record = record,
                                        deleting = deletingRecordId == record.recordId,
                                        previewing = previewingRecordId == record.recordId,
                                        previewAvailable = audioPath != null,
                                        onPreview = {
                                            if (audioPath == null) {
                                                historyMessage = "音频文件不存在"
                                            } else if (previewingRecordId == record.recordId) {
                                                preview.stop()
                                                previewingRecordId = null
                                            } else {
                                                preview.stop()
                                                previewingRecordId = null
                                                val ok = preview.play(audioPath) {
                                                    scope.launch {
                                                        if (previewingRecordId == record.recordId) {
                                                            previewingRecordId = null
                                                        }
                                                    }
                                                }
                                                if (ok) previewingRecordId = record.recordId
                                                else historyMessage = "无法试听该录音文件"
                                            }
                                        },
                                        onExport = {
                                            if (audioPath != null) {
                                                val target = DesktopNativeDialogs.saveFile(
                                                    null,
                                                    "导出 K 歌音频",
                                                    buildExportName(track, "K歌回放"),
                                                    "WAV 音频",
                                                    "*.wav",
                                                )
                                                if (target != null) {
                                                    val out = ensureWavExtension(target)
                                                    scope.launch {
                                                        historyMessage = null
                                                        val res = runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                out.toAbsolutePath().parent?.let { Files.createDirectories(it) }
                                                                Files.copy(audioPath, out, StandardCopyOption.REPLACE_EXISTING)
                                                            }
                                                        }
                                                        res.onSuccess {
                                                            historyMessage = "已导出到 ${out.fileName}"
                                                        }.onFailure { error ->
                                                            historyMessage = "导出失败：${error.message ?: "未知错误"}"
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onDelete = {
                                            if (deletingRecordId == null) {
                                                deletingRecordId = record.recordId
                                                if (previewingRecordId == record.recordId) {
                                                    preview.stop()
                                                    previewingRecordId = null
                                                }
                                                scope.launch {
                                                    var serverSynced = false
                                                    val res = runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            store.deleteRecord(record.recordId)
                                                        }
                                                        if (serverConfig.isConfigured) {
                                                            withContext(Dispatchers.IO) {
                                                                serverClient.deleteRecord(serverConfig, record.recordId).getOrThrow()
                                                            }
                                                            serverSynced = true
                                                        }
                                                    }
                                                    deletingRecordId = null
                                                    historyMessage = if (res.isSuccess) {
                                                        if (serverConfig.isConfigured && serverSynced) "已删除记录并同步服务端"
                                                        else "已删除记录"
                                                    } else {
                                                        "已在本机删除，服务端同步失败：${res.exceptionOrNull()?.message ?: "网络错误"}"
                                                    }
                                                    historyTick++
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    BoxWithConstraints(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (maxWidth >= 780.dp) {
                            Row(
                                modifier = Modifier.widthIn(max = 980.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.width(300.dp),
                                    verticalArrangement = Arrangement.spacedBy(16.dp),
                                ) {
                                    AlbumArtwork(
                                        url = coverUrl,
                                        contentDescription = track.title,
                                        size = 236.dp,
                                        cornerRadius = 22.dp,
                                        modifier = Modifier.shadow(28.dp, RoundedCornerShape(22.dp)),
                                    )
                                    Text(
                                        text = track.title,
                                        fontSize = 26.sp,
                                        lineHeight = 32.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = track.artist.ifBlank { "未知歌手" },
                                        fontSize = 15.sp,
                                        color = Color.White.copy(alpha = 0.70f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(20.dp),
                                ) {
                                    actionPanel()
                                    historySection()
                                    Spacer(Modifier.height(4.dp))
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                AlbumArtwork(
                                    url = coverUrl,
                                    contentDescription = track.title,
                                    size = 168.dp,
                                    cornerRadius = 18.dp,
                                    modifier = Modifier.shadow(20.dp, RoundedCornerShape(18.dp)),
                                )
                                Text(
                                    text = track.title,
                                    fontSize = 22.sp,
                                    lineHeight = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Text(
                                    text = track.artist.ifBlank { "未知歌手" },
                                    fontSize = 14.sp,
                                    color = Color.White.copy(alpha = 0.70f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                actionPanel()
                                Spacer(Modifier.height(2.dp))
                                historySection()
                            }
                        }
                    }
                }
            }

            KaraokeStage.SINGING -> {
                val lines = resolvedLyrics.lines
                val firstLineMs = lines.firstOrNull()?.timeMs
                val lyricPositionMs = (positionMs - lyricOffsetMs).coerceAtLeast(0L)
                val activeLyricIndex = resolvedLyrics.activeIndexAt(lyricPositionMs)
                val introRemainingMs = firstLineMs
                    ?.let { it - lyricPositionMs }
                    ?.takeIf { it > 0L }
                val lyricsListState = rememberLazyListState()
                val draggedState = lyricsListState.interactionSource.collectIsDraggedAsState()
                var userScrollUntilMs by remember { mutableLongStateOf(0L) }
                var scrollPaused by remember { mutableStateOf(false) }
                var rewindToast by remember { mutableStateOf<String?>(null) }
                var rewindToastTick by remember { mutableIntStateOf(0) }
                LaunchedEffect(Unit) {
                    while (isActive) {
                        if (draggedState.value || lyricsListState.isScrollInProgress) {
                            userScrollUntilMs = System.currentTimeMillis() + 3_000L
                        }
                        val paused = System.currentTimeMillis() < userScrollUntilMs
                        if (scrollPaused != paused) scrollPaused = paused
                        delay(100L)
                    }
                }
                LaunchedEffect(activeLyricIndex, scrollPaused) {
                    if (!scrollPaused && activeLyricIndex >= 0) {
                        lyricsListState.animateScrollToItem((activeLyricIndex - 2).coerceAtLeast(0))
                    }
                }
                LaunchedEffect(rewindToastTick) {
                    if (rewindToast != null) {
                        delay(2_000L)
                        rewindToast = null
                    }
                }
                val onRerecordLine: (LyricLine) -> Unit = { line ->
                    val session = guard.session
                    if (session != null) {
                        val leadInMs = (line.timeMs - 1_500L).coerceAtLeast(0L)
                        if (session.seekMs(leadInMs)) {
                            positionMs = leadInMs
                            activeScorer?.rewindTo(leadInMs)
                            val summary = activeScorer?.summary()
                            if (summary != null) {
                                totalScore = summary.totalScore
                                liveSummary = summary
                                combo = activeScorer?.currentCombo ?: 0
                            }
                            lastLineGrade = null
                            hitQuality = PitchHitQuality.IDLE
                            currentSungMidi = null
                            recentSungTrail = emptyList()
                            pitchCanvasHolder.reset()
                            userScrollUntilMs = 0L
                            scrollPaused = false
                            if (!singingPlaying) {
                                session.play()
                                singingPlaying = true
                            }
                            rewindToast = "已定位到「${line.text.take(14)}」，准备重录"
                            rewindToastTick++
                        }
                    }
                }
                Column(
                    modifier = Modifier.fillMaxSize().padding(top = 48.dp, start = 32.dp, end = 32.dp, bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.widthIn(max = 1040.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        IconButton(onClick = exitKaraoke) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "退出 K 歌", tint = Color.White)
                        }
                        Text(
                            text = "${track.title} · ${track.artist.ifBlank { "未知歌手" }}",
                            style = MaterialTheme.typography.titleMedium,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (singingPlaying) Color.White else Color.White.copy(alpha = 0.45f))
                            )
                            Text(
                                text = if (singingPlaying) "演唱中" else "已暂停",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = if (singingPlaying) 0.90f else 0.58f),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (selectedMode == DesktopKaraokeMode.AI_FULL) {
                        KaraokePitchCanvas(
                            pitchTrack = effectivePitchTrack,
                            positionMs = positionMs,
                            currentSungMidi = currentSungMidi,
                            recentSungTrail = recentSungTrail,
                            hitQuality = hitQuality,
                            totalScore = totalScore,
                            combo = combo,
                            lastLineGrade = lastLineGrade,
                            modifier = Modifier.widthIn(max = 1040.dp).fillMaxWidth().height(152.dp),
                        )
                    }
                    if (offlineMode) {
                        Spacer(Modifier.height(6.dp))
                        OfflineModeHint(
                            modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier.widthIn(max = 1040.dp).fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        KaraokeLyricsPane(
                            lyrics = resolvedLyrics,
                            lyricPositionMs = lyricPositionMs,
                            activeIndex = activeLyricIndex,
                            introRemainingMs = introRemainingMs,
                            listState = lyricsListState,
                            onSkipIntro = {
                                if (firstLineMs != null) {
                                    val target = (firstLineMs + lyricOffsetMs).coerceAtLeast(0L)
                                    if (guard.session?.seekMs(target) == true) {
                                        positionMs = target
                                    }
                                }
                            },
                            onLineClick = onRerecordLine,
                            modifier = Modifier.fillMaxSize(),
                        )
                        rewindToast?.let { toast ->
                            KaraokeFloatingPill(
                                text = toast,
                                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    AmbientVeil(
                        modifier = Modifier.widthIn(max = 780.dp).fillMaxWidth(),
                        cornerRadius = 28,
                        backgroundAlpha = 0.08f,
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "原唱音量",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                                Slider(
                                    value = origVocalVol,
                                    onValueChange = { value ->
                                        origVocalVol = value
                                        guard.session?.setGains(singingAccVol, value)
                                    },
                                    valueRange = 0f..1f,
                                    colors = whiteSliderColors(),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${(origVocalVol * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(44.dp),
                                )
                                KaraokePresetPill(
                                    text = "纯伴奏 0%",
                                    selected = origVocalVol <= 0.001f,
                                    onClick = {
                                        origVocalVol = 0f
                                        guard.session?.setGains(singingAccVol, 0f)
                                    },
                                )
                                KaraokePresetPill(
                                    text = "导唱 25%",
                                    selected = kotlin.math.abs(origVocalVol - 0.25f) < 0.01f,
                                    onClick = {
                                        origVocalVol = 0.25f
                                        guard.session?.setGains(singingAccVol, 0.25f)
                                    },
                                )
                                KaraokePresetPill(
                                    text = "原唱 100%",
                                    selected = origVocalVol >= 0.999f,
                                    onClick = {
                                        origVocalVol = 1f
                                        guard.session?.setGains(singingAccVol, 1f)
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "伴奏音量",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                                Slider(
                                    value = singingAccVol,
                                    onValueChange = { value ->
                                        singingAccVol = value
                                        guard.session?.setGains(value, origVocalVol)
                                    },
                                    onValueChangeFinished = {
                                        persistSingingAccGain(singingAccVol)
                                    },
                                    valueRange = 0.1f..1f,
                                    colors = whiteSliderColors(),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "${(singingAccVol * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.width(44.dp),
                                )
                                KaraokePresetPill(
                                    text = "伴奏 80%",
                                    selected = kotlin.math.abs(singingAccVol - 0.80f) < 0.01f,
                                    onClick = {
                                        singingAccVol = 0.80f
                                        guard.session?.setGains(0.80f, origVocalVol)
                                        persistSingingAccGain(0.80f)
                                    },
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "歌词偏移",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                                KaraokePresetPill(
                                    text = "-0.5s",
                                    selected = false,
                                    onClick = { lyricOffsetMs = (lyricOffsetMs - 500).coerceIn(-5_000, 5_000) },
                                )
                                Text(
                                    text = formatSignedSeconds(lyricOffsetMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    fontFamily = FontFamily.Monospace,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.width(56.dp),
                                )
                                KaraokePresetPill(
                                    text = "+0.5s",
                                    selected = false,
                                    onClick = { lyricOffsetMs = (lyricOffsetMs + 500).coerceIn(-5_000, 5_000) },
                                )
                                Text(
                                    text = "升降调",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White.copy(alpha = 0.78f),
                                )
                                KaraokePresetPill(
                                    text = "-",
                                    selected = false,
                                    onClick = {
                                        val next = (pitchSemitones - 1).coerceIn(-6, 6)
                                        pitchSemitones = next
                                        guard.session?.setPitchShift(next.toFloat())
                                        activeScorer?.semitoneOffset = next.toFloat()
                                    },
                                )
                                KaraokePresetPill(
                                    text = when {
                                        pitchSemitones == 0 -> "原调"
                                        pitchSemitones > 0 -> "+$pitchSemitones"
                                        else -> "$pitchSemitones"
                                    },
                                    selected = pitchSemitones != 0,
                                    onClick = {
                                        pitchSemitones = 0
                                        guard.session?.setPitchShift(0f)
                                        activeScorer?.semitoneOffset = 0f
                                    },
                                )
                                KaraokePresetPill(
                                    text = "+",
                                    selected = false,
                                    onClick = {
                                        val next = (pitchSemitones + 1).coerceIn(-6, 6)
                                        pitchSemitones = next
                                        guard.session?.setPitchShift(next.toFloat())
                                        activeScorer?.semitoneOffset = next.toFloat()
                                    },
                                )
                                KaraokePresetPill(
                                    text = if (monitorEnabled) "耳返 开" else "耳返 关",
                                    selected = monitorEnabled,
                                    onClick = {
                                        val next = !monitorEnabled
                                        monitorEnabled = next
                                        if (next && isBluetoothOutput(deviceName)) {
                                            monitorHint = BLUETOOTH_MONITOR_HINT
                                        }
                                        applyMonitorMode(guard.session, next, monitorGain, monitorPreset)
                                        persistMonitorConfig(next, monitorGain, monitorPreset)
                                    },
                                )
                                Spacer(Modifier.weight(1f))
                                Box(
                                    modifier = Modifier
                                        .size(46.dp)
                                        .clip(CircleShape)
                                        .background(Color.White)
                                        .clickable {
                                            val session = guard.session
                                            if (session != null) {
                                                if (singingPlaying) {
                                                    session.pause()
                                                    singingPlaying = false
                                                } else {
                                                    session.play()
                                                    singingPlaying = true
                                                }
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        if (singingPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (singingPlaying) "暂停" else "继续",
                                        tint = KaraokeInk,
                                    )
                                }
                                KaraokeGhostButton(
                                    onClick = {
                                        if (!actionBusy) {
                                            actionBusy = true
                                            scope.launch {
                                                val old = guard.session
                                                guard.session = null
                                                withContext(Dispatchers.IO) {
                                                    if (old != null) runCatching { old.close() }
                                                    guard.deleteRecFiles()
                                                }
                                                positionMs = 0L
                                                singingPlaying = false
                                                currentSungMidi = null
                                                recentSungTrail = emptyList()
                                                hitQuality = PitchHitQuality.IDLE
                                                totalScore = 0f
                                                combo = 0
                                                lastLineGrade = null
                                                liveSummary = KaraokeScoreSummary(0f, 0f, 0f, "B")
                                                lyricOffsetMs = 0
                                                actionBusy = false
                                                singAttempt++
                                            }
                                        }
                                    },
                                    enabled = !actionBusy,
                                ) { Text("重唱") }
                                KaraokeGhostButton(
                                    onClick = {
                                        if (!actionBusy) {
                                            actionBusy = true
                                            scope.launch {
                                                val old = guard.session
                                                guard.session = null
                                                withContext(Dispatchers.IO) {
                                                    if (old != null) runCatching { old.close() }
                                                }
                                                val remembered = withContext(Dispatchers.IO) {
                                                    runCatching { store.getLatency(latencyProfileKey)?.latencyMs }.getOrNull()
                                                }
                                                latencyProfileMs = remembered
                                                delayOffsetMs = (remembered ?: 0).coerceIn(-300, 300)
                                                recGain = 1.0f
                                                accGain = 0.85f
                                                reverbPreset = ReverbPreset.KTV
                                                savedRecord = null
                                                actionMessage = null
                                                reviewError = null
                                                reviewPlaying = false
                                                reviewPositionMs = 0L
                                                reviewDurationMs = 0L
                                                actionBusy = false
                                                stage = KaraokeStage.REVIEW
                                            }
                                        }
                                    },
                                    enabled = !actionBusy,
                                ) { Text("完成") }
                            }
                            if (monitorEnabled) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = "耳返音量",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.78f),
                                    )
                                    Slider(
                                        value = monitorSliderPosition(monitorGain),
                                        onValueChange = { position ->
                                            val value = monitorSliderGain(position)
                                            monitorGain = value
                                            applyMonitorPreset(guard.session, true, value, monitorPreset)
                                        },
                                        onValueChangeFinished = {
                                            persistMonitorConfig(monitorEnabled, monitorGain, monitorPreset)
                                        },
                                        valueRange = 0f..6f,
                                        colors = whiteSliderColors(),
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "${(monitorGain * 100).roundToInt()}%",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White,
                                        fontFamily = FontFamily.Monospace,
                                        textAlign = TextAlign.End,
                                        modifier = Modifier.width(62.dp),
                                    )
                                }
                                Text(
                                    text = when {
                                        monitorGain <= 8f -> "超过 800% 进入增强区，请用耳机缓慢调高"
                                        monitorPreset == 0 -> "增强区 · 干声仅放大和限幅，选录音棚可优化人声"
                                        else -> "增强区 · 低切降噪、柔和压缩和人声提亮，仅用于耳返"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (monitorGain > 8f) Color(0xFFFFD58A) else Color.White.copy(alpha = 0.72f),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    listOf("干声", "KTV", "录音棚", "演唱会").forEachIndexed { index, label ->
                                        KaraokePresetPill(
                                            text = label,
                                            selected = monitorPreset == index,
                                            onClick = {
                                                monitorPreset = index
                                                applyMonitorPreset(guard.session, monitorEnabled, monitorGain, index)
                                                persistMonitorConfig(monitorEnabled, monitorGain, index)
                                            },
                                        )
                                    }
                                    if (monitorExclusiveActive || monitorLatencyMs > 0) {
                                        Spacer(Modifier.weight(1f))
                                        val badgeColor = if (monitorExclusiveActive) {
                                            Color(0xFF34D399)
                                        } else {
                                            Color(0xFFFBBF24)
                                        }
                                        val badgeText = if (monitorExclusiveActive) {
                                            "独占极速 · ~${monitorLatencyMs}ms"
                                        } else {
                                            "共享模式 · ~${monitorLatencyMs}ms"
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(50))
                                                .background(badgeColor.copy(alpha = 0.14f))
                                                .border(1.dp, badgeColor.copy(alpha = 0.35f), RoundedCornerShape(50))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        ) {
                                            Text(
                                                text = badgeText,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = badgeColor,
                                                fontFamily = FontFamily.Monospace,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                            }
                            monitorHint?.let { hint ->
                                Text(
                                    text = hint,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.66f),
                                )
                            }
                        }
                    }
                }
            }

            KaraokeStage.REVIEW -> {
                val stems = activeStems
                val recPath = guard.recPcm
                val currentMix = KaraokeMixSettings(
                    accGain = accGain,
                    vocalGain = recGain,
                    offsetMs = delayOffsetMs,
                    reverb = reverbPreset,
                )
                val saveLatencyMemory = {
                    val value = delayOffsetMs
                    latencyProfileMs = value
                    scope.launch {
                        val profile = LatencyProfile(
                            profileKey = latencyProfileKey,
                            deviceOs = "windows",
                            deviceName = deviceName,
                            transport = "desktop",
                            latencyMs = value,
                            calibratedBy = "manual",
                            updatedAt = System.currentTimeMillis(),
                        )
                        withContext(Dispatchers.IO) {
                            runCatching { store.saveLatency(profile) }
                        }
                        if (serverConfig.isConfigured) {
                            withContext(Dispatchers.IO) {
                                runCatching { serverClient.pushLatencyProfile(serverConfig, profile) }
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.fillMaxSize().padding(top = 48.dp, start = 32.dp, end = 32.dp, bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier.widthIn(max = 920.dp).fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IconButton(onClick = exitKaraoke) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "退出 K 歌", tint = Color.White)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleLarge,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${track.artist.ifBlank { "未知歌手" }} · 结算调音",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.66f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Column(
                        modifier = Modifier
                            .widthIn(max = 920.dp)
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        if (selectedMode == DesktopKaraokeMode.LOCAL_FAST) {
                            AmbientVeil(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(22.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = "自由清唱完成",
                                        style = MaterialTheme.typography.titleLarge,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "本地极速伴奏 · 已录制你的清唱，可试听、调音与导出",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = Color.White.copy(alpha = 0.66f),
                                    )
                                }
                            }
                        } else {
                            AmbientVeil(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(22.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(22.dp),
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "本曲得分",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = Color.White.copy(alpha = 0.6f),
                                        )
                                        Text(
                                            text = formatKaraokeScore(liveSummary.totalScore),
                                            color = Color.White,
                                            fontSize = 46.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                            Text(
                                                text = "音准 ${liveSummary.pitchScore.roundToInt()}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color.White.copy(alpha = 0.72f),
                                            )
                                            Text(
                                                text = "节奏 ${liveSummary.rhythmScore.roundToInt()}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = Color.White.copy(alpha = 0.72f),
                                            )
                                        }
                                    }
                                    KaraokeGradeBadge(grade = liveSummary.grade, large = true)
                                }
                            }
                        }

                        AmbientVeil(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    KaraokePrimaryButton(
                                        onClick = {
                                            val review = guard.review ?: return@KaraokePrimaryButton
                                            if (review.isPlaying()) {
                                                review.pause()
                                                reviewPlaying = false
                                            } else {
                                                if (reviewDurationMs > 0L && reviewPositionMs >= reviewDurationMs - 80L) {
                                                    review.seekMs(0L)
                                                }
                                                review.play()
                                                reviewPlaying = true
                                            }
                                        },
                                        enabled = reviewError == null,
                                    ) {
                                        Icon(
                                            if (reviewPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                            contentDescription = null,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (reviewPlaying) "暂停试听" else "试听混音")
                                    }
                                    Text(
                                        text = "${formatDurationMs(reviewPositionMs)} / ${formatDurationMs(reviewDurationMs)}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.76f),
                                        fontFamily = FontFamily.Monospace,
                                    )
                                    reviewError?.let { error ->
                                        Text(
                                            text = error,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = Color(0xFFFDA4AF),
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = {
                                        if (reviewDurationMs > 0L) {
                                            (reviewPositionMs.toFloat() / reviewDurationMs.toFloat()).coerceIn(0f, 1f)
                                        } else 0f
                                    },
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)),
                                    color = Color.White,
                                    trackColor = Color.White.copy(alpha = 0.14f),
                                )
                            }
                        }

                        AmbientVeil(modifier = Modifier.fillMaxWidth(), cornerRadius = 24) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                Text(
                                    text = "混音调音",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                MixSliderRow(
                                    label = "人声音量",
                                    valueText = "${(recGain * 100).roundToInt()}%",
                                ) {
                                    Slider(
                                        value = recGain,
                                        onValueChange = { value ->
                                            recGain = value
                                            guard.review?.setMix(accGain, value, delayOffsetMs, reverbPreset.wet)
                                        },
                                        valueRange = 0f..1.5f,
                                        colors = whiteSliderColors(),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                MixSliderRow(
                                    label = "伴奏音量",
                                    valueText = "${(accGain * 100).roundToInt()}%",
                                ) {
                                    Slider(
                                        value = accGain,
                                        onValueChange = { value ->
                                            accGain = value
                                            guard.review?.setMix(value, recGain, delayOffsetMs, reverbPreset.wet)
                                        },
                                        valueRange = 0f..1.2f,
                                        colors = whiteSliderColors(),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        text = "混响预设",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = Color.White.copy(alpha = 0.78f),
                                        modifier = Modifier.width(96.dp),
                                    )
                                    ReverbPreset.entries.forEach { preset ->
                                        KaraokePresetPill(
                                            text = preset.label,
                                            selected = reverbPreset == preset,
                                            onClick = {
                                                reverbPreset = preset
                                                guard.review?.setMix(accGain, recGain, delayOffsetMs, preset.wet)
                                            },
                                        )
                                    }
                                }
                                MixSliderRow(
                                    label = "人声延迟对齐",
                                    valueText = formatOffsetMs(delayOffsetMs),
                                ) {
                                    Slider(
                                        value = delayOffsetMs.toFloat(),
                                        onValueChange = { value ->
                                            val next = value.roundToInt().coerceIn(-300, 300)
                                            if (next != delayOffsetMs) {
                                                delayOffsetMs = next
                                                guard.review?.setMix(accGain, recGain, next, reverbPreset.wet)
                                            }
                                        },
                                        onValueChangeFinished = { saveLatencyMemory() },
                                        valueRange = -300f..300f,
                                        colors = whiteSliderColors(),
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }

                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            KaraokePrimaryButton(
                                onClick = {
                                    if (!actionBusy && savedRecord == null) {
                                        if (stems == null || recPath == null) {
                                            actionMessage = "缺少录音数据，无法保存"
                                        } else {
                                            actionBusy = true
                                            actionMessage = null
                                            val now = System.currentTimeMillis()
                                            val recordId = "win-${UUID.randomUUID()}"
                                            val summarySnapshot = liveSummary
                                            val mixSnapshot = currentMix
                                            scope.launch {
                                                val result = runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        val frames = Files.size(stems.accPcm) / 8L
                                                        val durationMs = frames * 1_000L / NativeKaraokeEngine.SAMPLE_RATE
                                                        val outWav = store.worksDir().resolve("karaoke_${now}_${recordId.takeLast(8)}.wav")
                                                        val shift = pitchSemitones
                                                        val shiftedAcc = if (shift != 0) Files.createTempFile("lx-karaoke-shift-", ".pcm") else null
                                                        try {
                                                            val accSource = if (shiftedAcc != null) {
                                                                NativeKaraokeEngine.pitchShiftPcm(stems.accPcm, shiftedAcc, shift.toFloat())
                                                                shiftedAcc
                                                            } else {
                                                                stems.accPcm
                                                            }
                                                            mixKaraokeToWav(
                                                                accStereoF32Pcm = accSource,
                                                                recMonoF32Pcm = recPath,
                                                                outWavPath = outWav,
                                                                mix = mixSnapshot,
                                                            )
                                                        } finally {
                                                            if (shiftedAcc != null) runCatching { Files.deleteIfExists(shiftedAcc) }
                                                        }
                                                        val record = KaraokeRecord(
                                                            recordId = recordId,
                                                            songKey = songKey,
                                                            title = track.title,
                                                            artist = track.artist,
                                                            album = track.album,
                                                            totalScore = summarySnapshot.totalScore,
                                                            pitchScore = summarySnapshot.pitchScore,
                                                            rhythmScore = summarySnapshot.rhythmScore,
                                                            grade = summarySnapshot.grade,
                                                            durationMs = durationMs,
                                                            deviceName = deviceName,
                                                            deviceOs = "windows",
                                                            sungAt = now,
                                                            updatedAt = now,
                                                            deleted = false,
                                                            localAudioPath = outWav.toString(),
                                                        )
                                                        store.saveRecord(record)
                                                        record
                                                    }
                                                }
                                                result.onSuccess { record ->
                                                    savedRecord = record
                                                    actionMessage = "作品已保存到本机"
                                                    historyTick++
                                                    actionBusy = false
                                                    if (serverConfig.isConfigured) {
                                                        scope.launch {
                                                            val pushed = withContext(Dispatchers.IO) {
                                                                runCatching {
                                                                    serverClient.pushRecord(serverConfig, record).getOrThrow()
                                                                }
                                                            }
                                                            actionMessage = if (pushed.isSuccess) {
                                                                "作品已保存并同步到 K 歌服务"
                                                            } else {
                                                                "作品已保存到本机（服务端同步失败）"
                                                            }
                                                            historyTick++
                                                        }
                                                    }
                                                }.onFailure { error ->
                                                    actionBusy = false
                                                    actionMessage = "保存失败：${error.message ?: "未知错误"}"
                                                }
                                            }
                                        }
                                    }
                                },
                                enabled = !actionBusy && savedRecord == null,
                            ) {
                                Text(
                                    when {
                                        savedRecord != null -> "已保存作品"
                                        actionBusy -> "处理中…"
                                        else -> "保存作品"
                                    }
                                )
                            }
                            KaraokeGhostButton(
                                onClick = {
                                    if (stems == null || recPath == null) {
                                        actionMessage = "缺少录音数据，无法导出"
                                    } else {
                                        val target = DesktopNativeDialogs.saveFile(
                                            null,
                                            "导出 K 歌音频",
                                            buildExportName(track, "K歌混音"),
                                            "WAV 音频",
                                            "*.wav",
                                        )
                                        if (target != null) {
                                            val out = ensureWavExtension(target)
                                            val mixSnapshot = currentMix
                                            actionBusy = true
                                            scope.launch {
                                                val res = runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        out.toAbsolutePath().parent?.let { Files.createDirectories(it) }
                                                        val shift = pitchSemitones
                                                        val shiftedAcc = if (shift != 0) Files.createTempFile("lx-karaoke-shift-", ".pcm") else null
                                                        try {
                                                            val accSource = if (shiftedAcc != null) {
                                                                NativeKaraokeEngine.pitchShiftPcm(stems.accPcm, shiftedAcc, shift.toFloat())
                                                                shiftedAcc
                                                            } else {
                                                                stems.accPcm
                                                            }
                                                            mixKaraokeToWav(accSource, recPath, out, mixSnapshot)
                                                        } finally {
                                                            if (shiftedAcc != null) runCatching { Files.deleteIfExists(shiftedAcc) }
                                                        }
                                                    }
                                                }
                                                actionBusy = false
                                                res.onSuccess { actionMessage = "已导出到 ${out.fileName}" }
                                                    .onFailure { error ->
                                                        actionMessage = "导出失败：${error.message ?: "未知错误"}"
                                                    }
                                            }
                                        }
                                    }
                                },
                                enabled = !actionBusy,
                            ) { Text("导出音频") }
                            KaraokeGhostButton(
                                onClick = {
                                    if (!actionBusy) {
                                        actionBusy = true
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                guard.closeReview()
                                                guard.deleteRecFiles()
                                            }
                                            savedRecord = null
                                            actionMessage = null
                                            reviewError = null
                                            reviewPlaying = false
                                            reviewPositionMs = 0L
                                            reviewDurationMs = 0L
                                            positionMs = 0L
                                            singingPlaying = false
                                            currentSungMidi = null
                                            recentSungTrail = emptyList()
                                            hitQuality = PitchHitQuality.IDLE
                                            totalScore = 0f
                                            combo = 0
                                            lastLineGrade = null
                                            liveSummary = KaraokeScoreSummary(0f, 0f, 0f, "B")
                                            lyricOffsetMs = 0
                                            actionBusy = false
                                            stage = KaraokeStage.SINGING
                                            singAttempt++
                                        }
                                    }
                                },
                                enabled = !actionBusy,
                            ) { Text("再唱一遍") }
                            TextButton(
                                onClick = {
                                    if (!actionBusy) {
                                        actionBusy = true
                                        scope.launch {
                                            withContext(Dispatchers.IO) {
                                                guard.closeReview()
                                                guard.deleteRecFiles()
                                            }
                                            savedRecord = null
                                            actionMessage = null
                                            reviewError = null
                                            reviewPlaying = false
                                            reviewPositionMs = 0L
                                            reviewDurationMs = 0L
                                            actionBusy = false
                                            historyTick++
                                            stage = KaraokeStage.PREPARE
                                        }
                                    }
                                },
                                enabled = !actionBusy,
                            ) {
                                Text("放弃返回", color = Color.White.copy(alpha = 0.72f))
                            }
                        }
                        actionMessage?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White.copy(alpha = 0.84f),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
        }

        if (showDeviceMenu) {
            DeviceSwitchDialog(
                playbackDevices = playbackDevices,
                captureDevices = captureDevices,
                selectedPlaybackIndex = selectedPlaybackIndex,
                selectedCaptureIndex = selectedCaptureIndex,
                defaultOutputName = defaultDeviceName,
                onSelectPlayback = { index ->
                    selectedPlaybackIndex = index
                    if (stage == KaraokeStage.SINGING) {
                        val targetName = playbackDevices
                            .firstOrNull { index >= 0 && it.index == index }
                            ?.name?.trim()?.takeIf { it.isNotEmpty() }
                            ?: defaultDeviceName
                        val targetBluetooth = isBluetoothOutput(targetName)
                        val nextEnabled = monitorEnabled && !targetBluetooth
                        if (targetBluetooth && monitorEnabled) {
                            monitorEnabled = false
                            monitorHint = BLUETOOTH_MONITOR_HINT
                        }
                        applyMonitorMode(guard.session, nextEnabled, monitorGain, monitorPreset)
                    }
                },
                onSelectCapture = { index ->
                    selectedCaptureIndex = index
                    if (stage == KaraokeStage.SINGING) {
                        applyMonitorMode(
                            guard.session,
                            monitorEnabled && !isBluetoothOutput(deviceName),
                            monitorGain,
                            monitorPreset,
                        )
                    }
                },
                onDismiss = { showDeviceMenu = false },
            )
        }

        if (showConfigDialog) {
            AlertDialog(
                onDismissRequest = { showConfigDialog = false },
                shape = RoundedCornerShape(22.dp),
                containerColor = Color(0xD9141820),
                titleContentColor = Color.White,
                textContentColor = Color.White,
                title = {
                    Text(
                        text = "尚未配置 K 歌服务",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Text(
                        text = "在「设置 → K 歌服务」配置服务端地址与令牌，或切换为本机电脑 AI 后即可生成 AI 伴奏。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.78f),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showConfigDialog = false
                        onOpenSettings()
                    }) {
                        Text("去设置", color = Color.White)
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showConfigDialog = false
                        useLocalAiForPrep = true
                    }) {
                        Text("或切换为本机电脑 AI", color = Color.White.copy(alpha = 0.78f))
                    }
                },
            )
        }
    }
}

@Composable
private fun KaraokeModeCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f))
            .border(
                1.dp,
                if (selected) Color.White.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.12f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = if (selected) 0.78f else 0.58f),
            lineHeight = 17.sp,
        )
    }
}

@Composable
private fun KaraokeFloatingPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.45f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.9f),
            maxLines = 1,
        )
    }
}

@Composable
private fun DeviceSwitchDialog(
    playbackDevices: List<KaraokeAudioDevice>,
    captureDevices: List<KaraokeAudioDevice>,
    selectedPlaybackIndex: Int,
    selectedCaptureIndex: Int,
    defaultOutputName: String,
    onSelectPlayback: (Int) -> Unit,
    onSelectCapture: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = Color(0xD9141820),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        title = {
            Text(
                text = "音频设备",
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier.widthIn(min = 300.dp, max = 420.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "输出设备（耳机 / 音箱）",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.64f),
                )
                DeviceOptionRow(
                    title = "跟随 Windows 系统默认",
                    subtitle = defaultOutputName,
                    selected = selectedPlaybackIndex < 0,
                    onClick = { onSelectPlayback(-1) },
                )
                playbackDevices.forEach { device ->
                    DeviceOptionRow(
                        title = device.name.ifBlank { "输出设备 ${device.index}" },
                        subtitle = if (device.isDefault) "系统默认设备" else null,
                        selected = selectedPlaybackIndex == device.index,
                        onClick = { onSelectPlayback(device.index) },
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "输入麦克风",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.64f),
                )
                DeviceOptionRow(
                    title = "跟随 Windows 系统默认",
                    subtitle = null,
                    selected = selectedCaptureIndex < 0,
                    onClick = { onSelectCapture(-1) },
                )
                captureDevices.forEach { device ->
                    DeviceOptionRow(
                        title = device.name.ifBlank { "输入设备 ${device.index}" },
                        subtitle = if (device.isDefault) "系统默认设备" else null,
                        selected = selectedCaptureIndex == device.index,
                        onClick = { onSelectCapture(device.index) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成", color = Color.White) }
        },
    )
}

@Composable
private fun DeviceOptionRow(
    title: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f))
            .border(
                1.dp,
                if (selected) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.10f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .border(1.5.dp, if (selected) Color.White else Color.White.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(Color.White))
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.58f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 轻透融合容器：透出底层流体专辑光影，替代不透明深灰 GlassCard。 */
@Composable
private fun AmbientVeil(
    modifier: Modifier = Modifier,
    cornerRadius: Int = 24,
    backgroundAlpha: Float = 0.06f,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(cornerRadius.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Color.White.copy(alpha = backgroundAlpha))
            .border(1.dp, Color.White.copy(alpha = 0.11f), shape),
    ) {
        content()
    }
}

@Composable
private fun KaraokePrimaryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.White,
            contentColor = KaraokeInk,
            disabledContainerColor = Color.White.copy(alpha = 0.28f),
            disabledContentColor = KaraokeInk.copy(alpha = 0.6f),
        ),
        content = content,
    )
}

@Composable
private fun KaraokeGhostButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = RoundedCornerShape(50),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
        content = content,
    )
}

@Composable
private fun OfflineModeHint(modifier: Modifier = Modifier) {
    Text(
        text = OFFLINE_MODE_HINT,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.62f),
        textAlign = TextAlign.Center,
        lineHeight = 18.sp,
        modifier = modifier,
    )
}

@Composable
private fun HistoryRecordCard(
    record: KaraokeRecord,
    deleting: Boolean,
    previewing: Boolean,
    previewAvailable: Boolean,
    onPreview: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    val gradeColor = karaokeGradeColor(record.grade)
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.10f))
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(gradeColor.copy(alpha = 0.16f))
                    .border(1.dp, gradeColor.copy(alpha = 0.5f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = record.grade.ifBlank { "B" }.uppercase(),
                    color = gradeColor,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = formatKaraokeScore(record.totalScore),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                    )
                    Text(
                        text = "音准 ${record.pitchScore.roundToInt()} · 节奏 ${record.rhythmScore.roundToInt()}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.62f),
                    )
                }
                Text(
                    text = "${formatDateTime(record.sungAt)} · ${record.deviceName.ifBlank { "未知设备" }}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (previewAvailable) {
                TextButton(onClick = onPreview, enabled = !deleting) {
                    Text(if (previewing) "停止试听" else "试听", color = Color.White.copy(alpha = 0.86f))
                }
                TextButton(onClick = onExport, enabled = !deleting) {
                    Text("导出音频", color = Color.White.copy(alpha = 0.86f))
                }
            }
            TextButton(onClick = onDelete, enabled = !deleting) {
                Text(if (deleting) "删除中…" else "删除", color = Color(0xFFFDA4AF))
            }
        }
    }
}

@Composable
private fun KaraokePresetPill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.08f))
            .border(
                1.dp,
                if (selected) Color.White else Color.White.copy(alpha = 0.14f),
                shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) KaraokeInk else Color.White.copy(alpha = 0.86f),
            maxLines = 1,
        )
    }
}

@Composable
private fun MixSliderRow(
    label: String,
    valueText: String,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.78f),
            modifier = Modifier.width(96.dp),
        )
        content()
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.End,
            modifier = Modifier.width(76.dp),
        )
    }
}

@Composable
private fun KaraokeLyricsPane(
    lyrics: ParsedLyrics,
    lyricPositionMs: Long,
    activeIndex: Int,
    introRemainingMs: Long?,
    listState: LazyListState,
    onSkipIntro: () -> Unit,
    onLineClick: (LyricLine) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lines = lyrics.lines
    if (lines.isEmpty()) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "纯音乐 / 暂无歌词",
                style = MaterialTheme.typography.headlineMedium,
                color = Color.White.copy(alpha = 0.82f),
            )
            Text(
                text = "跟着伴奏尽情演唱吧",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.55f),
            )
        }
        return
    }
    val sung = Color.White
    val unsung = Color.White.copy(alpha = 0.36f)
    LazyColumn(
        state = listState,
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        contentPadding = PaddingValues(vertical = 20.dp),
    ) {
        if (activeIndex < 0) {
            val remaining = introRemainingMs ?: 0L
            if (remaining > 5_000L || remaining in 1L..3_000L) {
                item(key = "intro") {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (remaining > 5_000L) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.12f))
                                    .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(50))
                                    .clickable(onClick = onSkipIntro)
                                    .padding(horizontal = 18.dp, vertical = 8.dp),
                            ) {
                                Text(
                                    text = "跳过前奏",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "前奏 · 即将开始",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White.copy(alpha = 0.55f),
                            )
                        } else {
                            val countdown = ((remaining + 999L) / 1_000L).toInt().coerceIn(1, 3)
                            KaraokeCountdownLabel(countdown)
                        }
                    }
                }
            }
        }
        itemsIndexed(
            items = lines,
            key = { index, line -> "$index-${line.timeMs}-${line.text}" },
        ) { index, line ->
            val isActive = index == activeIndex
            val text: AnnotatedString = if (isActive && line.words.isNotEmpty()) {
                buildKaraokeLyricText(line, lyricPositionMs, sung, unsung)
            } else {
                AnnotatedString(line.text)
            }
            val color = when {
                isActive -> Color.White
                index < activeIndex -> Color.White.copy(alpha = 0.48f)
                else -> Color.White.copy(alpha = 0.34f)
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onLineClick(line) }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = text,
                    fontSize = if (isActive) 34.sp else 22.sp,
                    lineHeight = if (isActive) 44.sp else 30.sp,
                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Medium,
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isActive && !line.translation.isNullOrBlank()) {
                    Text(
                        text = line.translation,
                        fontSize = 16.sp,
                        lineHeight = 22.sp,
                        color = Color.White.copy(alpha = 0.65f),
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun KaraokeCountdownLabel(count: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        listOf(3, 2, 1).forEachIndexed { index, value ->
            if (index > 0) {
                Text(
                    text = "·",
                    color = Color.White.copy(alpha = 0.35f),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            val active = value == count
            Text(
                text = value.toString(),
                color = if (active) Color(0xFFFBBF24) else Color.White.copy(alpha = 0.35f),
                fontSize = if (active) 34.sp else 22.sp,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}

private fun buildKaraokeLyricText(
    line: LyricLine,
    positionMs: Long,
    sungColor: Color,
    unsungColor: Color,
): AnnotatedString = buildAnnotatedString {
    for (word in line.words) {
        val duration = word.durationMs.coerceAtLeast(1L)
        val fraction = ((positionMs - word.startMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        val text = word.text
        val sungCount = (text.length * fraction).roundToInt().coerceIn(0, text.length)
        if (sungCount > 0) {
            withStyle(SpanStyle(color = sungColor)) { append(text.substring(0, sungCount)) }
        }
        if (sungCount < text.length) {
            withStyle(SpanStyle(color = unsungColor)) { append(text.substring(sungCount)) }
        }
    }
}

// ---------------- 伴奏准备（服务端优先，离线优雅降级） ----------------

private suspend fun prepareKaraokeStems(
    track: Track,
    songKey: String,
    stemKey: String,
    store: KaraokeLocalStore,
    serverClient: KaraokeServerClient,
    sourceAudioPathProvider: suspend () -> Path?,
    onProgress: suspend (String, Float) -> Unit,
): PreparedKaraokeStems {
    val cacheDir = store.stemsCacheDir(stemKey)
    val accPcm = cacheDir.resolve("acc.pcm")
    val vocPcm = cacheDir.resolve("voc.pcm")
    val pitchJson = cacheDir.resolve("pitch.json")

    val cacheReady = withContext(Dispatchers.IO) {
        listOf(accPcm, vocPcm, pitchJson).all { path ->
            runCatching { Files.isRegularFile(path) && Files.size(path) > 0L }.getOrDefault(false)
        }
    }
    if (cacheReady) {
        val pitchTrack = withContext(Dispatchers.IO) {
            KaraokeJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
        }
        onProgress("已加载本地伴奏缓存", 1f)
        return PreparedKaraokeStems(
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchTrack = pitchTrack,
            tempDir = null,
            notice = null,
        )
    }

    val config = withContext(Dispatchers.IO) {
        runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
    }
    if (config.isConfigured) {
        try {
            return prepareServerStems(
                track = track,
                songKey = songKey,
                stemKey = stemKey,
                config = config,
                cacheDir = cacheDir,
                accPcm = accPcm,
                vocPcm = vocPcm,
                pitchJson = pitchJson,
                serverClient = serverClient,
                sourceAudioPathProvider = sourceAudioPathProvider,
                onProgress = onProgress,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Throwable) {
            listOf(accPcm, vocPcm, pitchJson).forEach { path ->
                runCatching { Files.deleteIfExists(path) }
            }
            val offline = prepareOfflineStems(
                sourceAudioPathProvider = sourceAudioPathProvider,
                onProgress = onProgress,
            )
            return offline.copy(
                notice = "服务端暂不可用，已切换$OFFLINE_STEM_NOTICE",
            )
        }
    }

    return prepareOfflineStems(
        sourceAudioPathProvider = sourceAudioPathProvider,
        onProgress = onProgress,
    )
}

private suspend fun prepareServerStems(
    track: Track,
    songKey: String,
    stemKey: String,
    config: KaraokeServerConfig,
    cacheDir: Path,
    accPcm: Path,
    vocPcm: Path,
    pitchJson: Path,
    serverClient: KaraokeServerClient,
    sourceAudioPathProvider: suspend () -> Path?,
    onProgress: suspend (String, Float) -> Unit,
): PreparedKaraokeStems {
    withContext(Dispatchers.IO) { Files.createDirectories(cacheDir) }
    onProgress("查询服务端伴奏缓存…", 0.12f)
    val existing = withContext(Dispatchers.IO) {
        serverClient.checkStem(config, stemKey).getOrThrow()
    }
    if (!existing.ready) {
        onProgress("读取本曲音频并上传…", 0.22f)
        val source = withContext(Dispatchers.IO) { sourceAudioPathProvider() }
            ?: error("无法获取本曲音频文件")
        val job = withContext(Dispatchers.IO) {
            serverClient.prepareStem(
                config = config,
                stemKey = stemKey,
                songKey = songKey,
                durationSec = (track.durationMs / 1_000L).toInt().coerceAtLeast(0),
                audioFile = source,
            ).getOrThrow()
        }
        val jobId = job.jobId
        var status = job
        var polls = 0
        while (status.status.trim().lowercase() !in SERVER_DONE_STATUSES) {
            if (status.status.trim().lowercase() in SERVER_FAILED_STATUSES) {
                error(status.error?.takeIf { it.isNotBlank() } ?: "服务端人声分离失败")
            }
            if (jobId.isBlank()) error("服务端未返回分离任务编号")
            if (++polls > 240) error("等待服务端人声分离超时")
            delay(1_500)
            val normalized = normalizeJobProgress(status.progress)
            onProgress("AI 人声分离中…", 0.25f + normalized * 0.45f)
            status = withContext(Dispatchers.IO) {
                serverClient.pollJob(config, jobId).getOrThrow()
            }
        }
    }

    onProgress("下载伴奏轨…", 0.76f)
    withContext(Dispatchers.IO) {
        serverClient.downloadStemAsset(
            config, stemKey, "accompaniment.m4a", cacheDir.resolve("accompaniment.m4a"),
        ).getOrThrow()
    }
    onProgress("下载人声轨与音高轨…", 0.84f)
    withContext(Dispatchers.IO) {
        serverClient.downloadStemAsset(
            config, stemKey, "vocals.m4a", cacheDir.resolve("vocals.m4a"),
        ).getOrThrow()
        serverClient.downloadStemAsset(config, stemKey, "pitch.json", pitchJson).getOrThrow()
    }
    onProgress("解码为演唱 PCM…", 0.92f)
    val accSource = cacheDir.resolve("accompaniment.m4a")
    val vocSource = cacheDir.resolve("vocals.m4a")
    try {
        withContext(Dispatchers.IO) {
            NativeKaraokeEngine.decodeToPcm(accSource, accPcm)
            NativeKaraokeEngine.decodeToPcm(vocSource, vocPcm)
        }
    } finally {
        runCatching { Files.deleteIfExists(accSource) }
        runCatching { Files.deleteIfExists(vocSource) }
    }
    val pitchTrack = withContext(Dispatchers.IO) {
        KaraokeJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
    }
    onProgress("准备就绪", 1f)
    return PreparedKaraokeStems(
        accPcm = accPcm,
        vocPcm = vocPcm,
        pitchTrack = pitchTrack,
        tempDir = null,
        notice = null,
    )
}

private suspend fun prepareOfflineStems(
    sourceAudioPathProvider: suspend () -> Path?,
    onProgress: suspend (String, Float) -> Unit,
): PreparedKaraokeStems {
    val tempDir = withContext(Dispatchers.IO) { Files.createTempDirectory("lx-karaoke-offline-") }
    try {
        onProgress("读取本曲音频…", 0.32f)
        val sourcePath = withContext(Dispatchers.IO) { sourceAudioPathProvider() }
            ?: error("无法获取本曲音频文件")
        onProgress("解码本机音频…", 0.44f)
        val decodedPcm = tempDir.resolve("decoded.pcm")
        withContext(Dispatchers.IO) {
            NativeKaraokeEngine.decodeToPcm(sourcePath, decodedPcm)
        }
        onProgress("分离伴奏与人声…", 0.62f)
        val accPcm = tempDir.resolve("acc.pcm")
        val vocPcm = tempDir.resolve("voc.pcm")
        withContext(Dispatchers.IO) {
            separateMidSidePcmFiles(decodedPcm, accPcm, vocPcm)
            runCatching { Files.deleteIfExists(decodedPcm) }
        }
        onProgress("提取参考音高轨迹…", 0.82f)
        val pitchTrack = withContext(Dispatchers.IO) {
            extractLocalPitchTrack(vocPcm, channels = NativeKaraokeEngine.CHANNELS)
        }
        onProgress("准备就绪", 1f)
        return PreparedKaraokeStems(
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchTrack = pitchTrack,
            tempDir = tempDir,
            notice = OFFLINE_STEM_NOTICE,
        )
    } catch (cancel: CancellationException) {
        runCatching { deleteRecursively(tempDir) }
        throw cancel
    } catch (error: Throwable) {
        runCatching { deleteRecursively(tempDir) }
        throw error
    }
}

private val SERVER_DONE_STATUSES = setOf("done", "ready", "completed", "complete", "succeeded", "success", "finished")
private val SERVER_FAILED_STATUSES = setOf("failed", "error", "cancelled", "canceled")

private fun normalizeJobProgress(progress: Float): Float =
    (if (progress > 1f) progress / 100f else progress).coerceIn(0f, 1f)

// ---------------- 资源保护：确保退出时关闭引擎并清理临时录音 ----------------

private class KaraokeResourceGuard {
    @Volatile var session: NativeKaraokeSession? = null
    @Volatile var review: NativeKaraokeReviewSession? = null
    @Volatile var recDir: Path? = null
    @Volatile var recPcm: Path? = null
    @Volatile var offlineDir: Path? = null
    @Volatile var fastDir: Path? = null

    @Synchronized
    fun closeSession() {
        val current = session
        session = null
        if (current != null) runCatching { current.close() }
    }

    @Synchronized
    fun closeReview() {
        val current = review
        review = null
        if (current != null) runCatching { current.close() }
    }

    @Synchronized
    fun deleteRecFiles() {
        val dir = recDir
        recDir = null
        recPcm = null
        if (dir != null) deleteRecursively(dir)
    }

    @Synchronized
    fun deleteOfflineFiles() {
        val dir = offlineDir
        offlineDir = null
        if (dir != null) deleteRecursively(dir)
    }

    @Synchronized
    fun deleteFastFiles() {
        val dir = fastDir
        fastDir = null
        if (dir != null) deleteRecursively(dir)
    }

    @Synchronized
    fun disposeAll() {
        closeSession()
        closeReview()
        deleteRecFiles()
        deleteOfflineFiles()
        deleteFastFiles()
    }
}

private fun deleteRecursively(path: Path) {
    if (!Files.exists(path)) return
    runCatching {
        Files.walk(path).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { item ->
                runCatching { Files.deleteIfExists(item) }
            }
        }
    }
}

// ---------------- 历史记录试听 ----------------

private class KaraokeWavPreview {
    private var clip: Clip? = null

    @Synchronized
    fun stop() {
        val current = clip
        clip = null
        if (current != null) {
            runCatching { current.stop() }
            runCatching { current.close() }
        }
    }

    @Synchronized
    fun play(path: Path, onFinished: () -> Unit): Boolean = runCatching {
        stop()
        val stream = AudioSystem.getAudioInputStream(path.toFile())
        val created = AudioSystem.getClip()
        created.open(stream)
        created.addLineListener { event ->
            if (event.type == LineEvent.Type.STOP) {
                val shouldNotify = synchronized(this) {
                    if (clip === created) {
                        clip = null
                        runCatching { created.close() }
                        true
                    } else {
                        false
                    }
                }
                if (shouldNotify) SwingUtilities.invokeLater { onFinished() }
            }
        }
        clip = created
        created.start()
        true
    }.getOrElse {
        stop()
        false
    }
}

// ---------------- 纯工具函数 ----------------

private fun karaokeLineEndMs(lines: List<LyricLine>, index: Int, durationMs: Long): Long {
    val line = lines[index]
    return when {
        index + 1 < lines.size -> lines[index + 1].timeMs
        else -> maxOf(
            line.timeMs + 3_000L,
            durationMs,
            line.words.maxOfOrNull { it.startMs + it.durationMs }?.plus(1_000L) ?: 0L,
        )
    }
}

private fun karaokeLatencyProfileKey(deviceName: String): String {
    val sanitized = deviceName.trim().lowercase().map { ch ->
        if (ch.isLetterOrDigit() || ch == '-' || ch == '_') ch else '_'
    }.joinToString("").trim('_').ifBlank { "default" }
    return "windows-$sanitized"
}

private fun formatDurationMs(ms: Long): String {
    val totalSeconds = (ms.coerceAtLeast(0L) / 1_000L)
    return "%d:%02d".format(Locale.US, totalSeconds / 60, totalSeconds % 60)
}

private fun formatDateTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs)
        .atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault()))

private fun formatSignedSeconds(ms: Int): String =
    if (ms == 0) "0.0s" else String.format(Locale.US, "%+.1fs", ms / 1_000f)

private fun formatOffsetMs(ms: Int): String =
    if (ms > 0) "+$ms ms" else "$ms ms"

private fun buildExportName(track: Track, suffix: String): String {
    val base = "${track.title.ifBlank { "K歌" }} - ${track.artist.ifBlank { "未知歌手" }}"
        .let { raw ->
            raw.map { ch -> if (ch in "\\/:*?\"<>|" || ch.code < 32) '_' else ch }
                .joinToString("")
                .trim()
                .take(80)
                .ifBlank { "karaoke" }
        }
    return "$base - $suffix.wav"
}

private fun ensureWavExtension(path: Path): Path =
    if (path.fileName.toString().lowercase().endsWith(".wav")) path
    else path.resolveSibling(path.fileName.toString() + ".wav")
