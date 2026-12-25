package com.lxpure.music.core.karaoke

import com.lxpure.desktop.NativeKaraokeEngine
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.Comparator
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val PrepJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private const val PREP_OFFLINE_NOTICE = "离线实时伴奏模式（配置自建 K 歌服务可解锁 AI 纯净伴奏）"
private const val KARAOKE_NOT_CONFIGURED_MESSAGE =
    "请先在「设置 → K 歌服务」配置服务端地址与令牌，或切换回本机电脑 AI"
private const val SOURCE_CLOUD_AI = "cloud_ai"
private const val SOURCE_LOCAL_AI = "local_ai"
private const val PREP_CLOUD_POLL_LIMIT = 240
private const val PREP_CLOUD_POLL_DELAY_MS = 1_500L
private val PREP_CLOUD_DONE_STATUSES = setOf("done", "ready", "completed", "complete", "succeeded", "success", "finished")
private val PREP_CLOUD_FAILED_STATUSES = setOf("failed", "error", "cancelled", "canceled")

enum class KaraokeStemOrigin { CACHE, LOCAL_AI, CLOUD_AI, OFFLINE_MIDSIDE }

data class DesktopKaraokePrepState(
    val track: Track,
    val songKey: String,
    val stemKey: String,
    val step: String,
    val progress: Float,
    val isReady: Boolean,
    val origin: KaraokeStemOrigin?,
    val notice: String?,
    val error: String?,
    val accPcm: Path?,
    val vocPcm: Path?,
    val pitchTrack: PitchTrack?,
    val tempDir: Path?,
    val cloudUploadState: String? = null,
    val cloudUploaded: Boolean = false,
)

/**
 * Desktop application-level karaoke stem preparation controller.
 * Preparation keeps running in the background after leaving the karaoke page.
 */
class KaraokePrepManager(
    private val store: KaraokeLocalStore,
    private val serverClient: KaraokeServerClient = KaraokeServerClient(),
    private val prepareModel: suspend (Path, suspend (String, Float) -> Unit) -> Unit =
        KaraokeLocalAiRunner::ensureModelDownloaded,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _activeJob = MutableStateFlow<DesktopKaraokePrepState?>(null)
    val activeJob: StateFlow<DesktopKaraokePrepState?> = _activeJob.asStateFlow()
    private var job: Job? = null
    private var uploadJob: Job? = null

    private val _playlistItems = MutableStateFlow<List<KaraokePlaylistItem>>(emptyList())
    val playlistItems: StateFlow<List<KaraokePlaylistItem>> = _playlistItems.asStateFlow()
    private val _queueStatuses = MutableStateFlow<Map<String, KaraokeQueueProgress>>(emptyMap())
    val queueStatuses: StateFlow<Map<String, KaraokeQueueProgress>> = _queueStatuses.asStateFlow()

    private data class QueueTask(
        val item: KaraokePlaylistItem,
        val audioResolver: suspend (Track) -> Path?,
    )

    private class PlaylistTaskCancelledException : Exception()
    private class PlaylistTaskYieldException : Exception()

    private val queueChannel = Channel<QueueTask>(Channel.UNLIMITED)
    private val queuedStemKeys = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var activeQueueStemKey: String? = null

    @Volatile
    private var abortQueueStemKey: String? = null

    init {
        // Single serial background worker: playlist songs are parsed one by one (FIFO).
        scope.launch {
            for (task in queueChannel) {
                runQueueTask(task)
            }
        }
    }

    fun hasValidLocalAiCache(stemKey: String): Boolean = isLocalStemCacheReady(stemKey)

    fun cachedStemModel(stemKey: String): String? = stemModel(store.stemCachePath(stemKey))

    fun startOrReuse(
        track: Track,
        forceRegenerate: Boolean = false,
        overrideUseLocalAi: Boolean? = null,
        overrideAutoUpload: Boolean? = null,
        overridePymssModel: KaraokePymssModel? = null,
        sourceAudioProvider: suspend () -> Path?,
    ) {
        val songKey = karaokeSongKey(track.title, track.artist)
        val stemKey = karaokeStemKey(songKey, track.durationMs)
        val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        val useLocalAi = overrideUseLocalAi ?: config.useLocalAiCompute
        if (!config.isConfigured && !useLocalAi) {
            cancelForeground()
            _activeJob.value = DesktopKaraokePrepState(
                track = track,
                songKey = songKey,
                stemKey = stemKey,
                step = "伴奏准备失败",
                progress = 0f,
                isReady = false,
                origin = null,
                notice = null,
                error = KARAOKE_NOT_CONFIGURED_MESSAGE,
                accPcm = null,
                vocPcm = null,
                pitchTrack = null,
                tempDir = null,
            )
            return
        }
        val existing = _activeJob.value
        if (!forceRegenerate && existing != null && existing.stemKey == stemKey && existing.error == null &&
            ((existing.isReady && existing.accPcm != null) || job?.isActive == true)
        ) {
            return
        }

        cancelForeground()
        if (forceRegenerate) runCatching { store.deleteStemCache(stemKey) }
        val initial = DesktopKaraokePrepState(
            track = track,
            songKey = songKey,
            stemKey = stemKey,
            step = "检查本地伴奏缓存…",
            progress = 0.02f,
            isReady = false,
            origin = null,
            notice = null,
            error = null,
            accPcm = null,
            vocPcm = null,
            pitchTrack = null,
            tempDir = null,
        )
        _activeJob.value = initial
        job = scope.launch {
            try {
                val publish: (DesktopKaraokePrepState) -> Unit = { state ->
                    if (!isActive) throw CancellationException("伴奏准备已取消")
                    _activeJob.value = state
                }
                // If the playlist queue is mid-way through this stem, let it yield first.
                while (activeQueueStemKey == stemKey) delay(100L)
                val ready = prepareStems(
                    track = track,
                    songKey = songKey,
                    stemKey = stemKey,
                    sourceAudioProvider = sourceAudioProvider,
                    publish = publish,
                    forceRegenerate = forceRegenerate,
                    overrideUseLocalAi = overrideUseLocalAi,
                    overrideAutoUpload = overrideAutoUpload,
                    overridePymssModel = overridePymssModel,
                )
                if (!isActive) throw CancellationException("伴奏准备已取消")
                _activeJob.value = ready
                if (ready.isReady && _playlistItems.value.any { karaokeStemKey(it.songKey, it.durationMs) == stemKey } &&
                    isLocalStemCacheReady(stemKey)
                ) {
                    updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.READY_LOCAL, 1f, "本机已就绪"))
                }
                if (ready.origin == KaraokeStemOrigin.LOCAL_AI) {
                    val config = withContext(Dispatchers.IO) {
                        runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
                    }
                    val autoUpload = overrideAutoUpload ?: config.autoUploadLocalStems
                    if (config.isConfigured && autoUpload) {
                        uploadActiveStemsToCloud()
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                if (isActive) {
                    _activeJob.value = initial.copy(
                        step = "伴奏准备失败",
                        progress = 0f,
                        error = error.message?.takeIf { it.isNotBlank() } ?: "伴奏准备失败",
                    )
                }
            }
        }
    }

    fun uploadActiveStemsToCloud() {
        val current = _activeJob.value ?: return
        if (!current.isReady || current.cloudUploaded) return
        if (uploadJob?.isActive == true) return
        val accPcm = current.accPcm ?: return
        val vocPcm = current.vocPcm ?: return
        val stemKey = current.stemKey
        val songKey = current.songKey
        val cacheDir = accPcm.parent ?: store.stemCachePath(stemKey)
        if (stemSource(cacheDir) != SOURCE_LOCAL_AI) return
        val pitchJson = cacheDir.resolve("pitch.json")
        val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        if (!config.isConfigured) {
            if (_activeJob.value?.stemKey == stemKey) {
                _activeJob.value = current.copy(cloudUploadState = "未配置云端服务，无法上传")
            }
            return
        }
        _activeJob.value = current.copy(cloudUploadState = "上传伴奏到云端中… 0%", cloudUploaded = false)
        val durationSec = (current.track.durationMs / 1_000L).toInt().coerceAtLeast(0)
        uploadJob = scope.launch {
            val result = runCatching {
                serverClient.uploadStemsToServer(
                    config = config,
                    stemKey = stemKey,
                    songKey = songKey,
                    durationSec = durationSec,
                    accStereoF32Pcm = accPcm,
                    vocStereoF32Pcm = vocPcm,
                    pitchJsonFile = pitchJson,
                    model = uploadModelTag(cacheDir),
                    onProgress = { _, fraction ->
                        val pct = (fraction.coerceIn(0f, 1f) * 100).roundToInt()
                        val state = _activeJob.value
                        if (state != null && state.stemKey == stemKey && !state.cloudUploaded) {
                            _activeJob.value = state.copy(cloudUploadState = "上传伴奏到云端中… $pct%")
                        }
                    },
                )
            }
            val state = _activeJob.value
            if (state != null && state.stemKey == stemKey) {
                result.onSuccess {
                    _activeJob.value = state.copy(
                        cloudUploadState = "已同步到云端缓存（手机端可秒开）",
                        cloudUploaded = true,
                    )
                }.onFailure { error ->
                    _activeJob.value = state.copy(
                        cloudUploadState = "上传云端失败：${error.message?.takeIf { it.isNotBlank() } ?: "网络错误"}",
                        cloudUploaded = false,
                    )
                }
            }
        }
    }

    fun cancel() {
        activeQueueStemKey?.let { abortQueueStemKey = it }
        cancelForeground()
    }

    private fun cancelForeground() {
        uploadJob?.cancel()
        uploadJob = null
        job?.cancel()
        job = null
        val state = _activeJob.value
        _activeJob.value = null
        state?.tempDir?.let { deleteRecursively(it) }
    }

    fun dismissBanner() {
        val current = _activeJob.value ?: return
        if (!current.isReady) {
            cancel()
            return
        }
        uploadJob?.cancel()
        uploadJob = null
        current.tempDir?.let { deleteRecursively(it) }
        _activeJob.value = null
    }

    fun close() {
        cancel()
        scope.cancel()
    }

    private suspend fun prepareStems(
        track: Track,
        songKey: String,
        stemKey: String,
        sourceAudioProvider: suspend () -> Path?,
        publish: (DesktopKaraokePrepState) -> Unit,
        forceRegenerate: Boolean = false,
        overrideUseLocalAi: Boolean? = null,
        @Suppress("UNUSED_PARAMETER") overrideAutoUpload: Boolean? = null,
        overridePymssModel: KaraokePymssModel? = null,
    ): DesktopKaraokePrepState {
        val cacheDir = store.stemCachePath(stemKey)
        val accPcm = cacheDir.resolve("acc.pcm")
        val vocPcm = cacheDir.resolve("voc.pcm")
        val pitchJson = cacheDir.resolve("pitch.json")
        val emitter = PrepEmitter(
            onState = publish,
            initial = DesktopKaraokePrepState(
                track = track,
                songKey = songKey,
                stemKey = stemKey,
                step = "检查本地伴奏缓存…",
                progress = 0.02f,
                isReady = false,
                origin = null,
                notice = null,
                error = null,
                accPcm = null,
                vocPcm = null,
                pitchTrack = null,
                tempDir = null,
            ),
        )
        emitter.set(emitter.state)

        val config = withContext(Dispatchers.IO) {
            runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        }
        val useLocalAi = overrideUseLocalAi ?: config.useLocalAiCompute
        if (!config.isConfigured && !useLocalAi) {
            error(KARAOKE_NOT_CONFIGURED_MESSAGE)
        }

        val cacheFiles = listOf(accPcm, vocPcm, pitchJson)
        val anyCacheFile = withContext(Dispatchers.IO) {
            cacheFiles.any { path -> runCatching { Files.exists(path) }.getOrDefault(false) }
        }
        val cacheReady = withContext(Dispatchers.IO) {
            cacheFiles.all { path ->
                runCatching { Files.isRegularFile(path) && Files.size(path) > 0L }.getOrDefault(false)
            }
        }
        if (anyCacheFile && !isAiStemCacheDir(cacheDir)) {
            withContext(Dispatchers.IO) { store.deleteStemCache(stemKey) }
        } else if (!forceRegenerate && cacheReady) {
            val cachedPitch = withContext(Dispatchers.IO) {
                runCatching { PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson)) }.getOrNull()
            }
            if (cachedPitch != null) {
                val pitchTrack = withContext(Dispatchers.IO) {
                    upgradeLegacyPitchTrackIfNeeded(cachedPitch, pitchJson, config, stemKey)
                }
                withContext(Dispatchers.IO) { touchCacheDir(cacheDir) }
                val ready = emitter.state.copy(
                    step = "已加载本地伴奏缓存",
                    progress = 1f,
                    isReady = true,
                    origin = KaraokeStemOrigin.CACHE,
                    accPcm = accPcm,
                    vocPcm = vocPcm,
                    pitchTrack = pitchTrack,
                    tempDir = null,
                )
                emitter.set(ready)
                return ready
            }
        }

        // Cloud-cached stems are a cache hit: download them directly even when local AI is enabled.
        if (!forceRegenerate && config.isConfigured && useLocalAi) {
            val cloudReady = withContext(Dispatchers.IO) {
                runCatching { serverClient.checkStem(config, stemKey).getOrThrow().ready }.getOrDefault(false)
            }
            if (cloudReady) {
                try {
                    return prepareCloudStems(
                        track = track,
                        songKey = songKey,
                        stemKey = stemKey,
                        config = config,
                        cacheDir = cacheDir,
                        accPcm = accPcm,
                        vocPcm = vocPcm,
                        pitchJson = pitchJson,
                        sourceAudioProvider = sourceAudioProvider,
                        emitter = emitter,
                        notice = null,
                        forceRegenerate = forceRegenerate,
                    )
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Throwable) {
                    deleteCachedStems(accPcm, vocPcm, pitchJson)
                }
            }
        }

        if (useLocalAi) {
            try {
                return prepareLocalAi(
                    track = track,
                    config = config,
                    overridePymssModel = overridePymssModel,
                    cacheDir = cacheDir,
                    accPcm = accPcm,
                    vocPcm = vocPcm,
                    pitchJson = pitchJson,
                    sourceAudioProvider = sourceAudioProvider,
                    emitter = emitter,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (localError: Throwable) {
                deleteCachedStems(accPcm, vocPcm, pitchJson)
                val reason = localError.message?.takeIf { it.isNotBlank() } ?: localError.javaClass.simpleName
                error("本机 AI 伴奏准备失败：$reason")
            }
        }

        if (config.isConfigured) {
            try {
                return prepareCloudStems(
                    track = track,
                    songKey = songKey,
                    stemKey = stemKey,
                    config = config,
                    cacheDir = cacheDir,
                    accPcm = accPcm,
                    vocPcm = vocPcm,
                    pitchJson = pitchJson,
                    sourceAudioProvider = sourceAudioProvider,
                    emitter = emitter,
                    notice = null,
                    forceRegenerate = forceRegenerate,
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (cloudError: Throwable) {
                deleteCachedStems(accPcm, vocPcm, pitchJson)
                val reason = cloudError.message?.takeIf { it.isNotBlank() } ?: cloudError.javaClass.simpleName
                error("云端 AI 伴奏准备失败：$reason")
            }
        }

        error(KARAOKE_NOT_CONFIGURED_MESSAGE)
    }

    private suspend fun prepareLocalAi(
        track: Track,
        config: KaraokeServerConfig,
        overridePymssModel: KaraokePymssModel?,
        cacheDir: Path,
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
        sourceAudioProvider: suspend () -> Path?,
        emitter: PrepEmitter,
    ): DesktopKaraokePrepState {
        val (pitchTrack, usedModelLabel) = runLocalAiSeparation(
            track = track,
            config = config,
            overridePymssModel = overridePymssModel,
            cacheDir = cacheDir,
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchJson = pitchJson,
            sourceAudioProvider = sourceAudioProvider,
            onProgress = { message, fraction -> emitter.update(message, fraction) },
        )
        withContext(Dispatchers.IO) { touchAndPruneStemCache(cacheDir) }
        val ready = emitter.state.copy(
            step = if (usedModelLabel != null) "本机 GPU ($usedModelLabel) 伴奏已就绪" else "本机 AI 伴奏已就绪",
            progress = 1f,
            isReady = true,
            origin = KaraokeStemOrigin.LOCAL_AI,
            notice = null,
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchTrack = pitchTrack,
            tempDir = null,
        )
        emitter.set(ready)
        return ready
    }

    private suspend fun runLocalAiSeparation(
        track: Track,
        config: KaraokeServerConfig,
        overridePymssModel: KaraokePymssModel?,
        cacheDir: Path,
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
        sourceAudioProvider: suspend () -> Path?,
        onProgress: suspend (String, Float) -> Unit,
    ): Pair<PitchTrack, String?> {
        withContext(Dispatchers.IO) { Files.createDirectories(cacheDir) }
        val addonDir = store.pymssAddonDir()
        val usePymss = config.usePymssGpu && KaraokePymssRunner.isInstalled(addonDir)
        val origPcm = cacheDir.resolve("orig.pcm")
        var modelTag = "mdx_inst_main"
        var gpuModelLabel: String? = null
        try {
            var pymssCompleted = false
            if (usePymss) {
                val chosenModel = overridePymssModel ?: config.resolvedPymssModel
                onProgress("读取并解码本曲音频…", 0.08f)
                val sourcePath = withContext(Dispatchers.IO) { sourceAudioProvider() }
                    ?: error("无法获取本曲音频文件")
                withContext(Dispatchers.IO) { NativeKaraokeEngine.decodeToPcm(sourcePath, origPcm) }
                try {
                    onProgress("启动 pymss GPU (${chosenModel.shortLabel})…", 0.14f)
                    val modelsDir = withContext(Dispatchers.IO) { store.pymssModelsDir() }
                    KaraokePymssRunner.separateInSubprocess(
                        origPcm = origPcm,
                        accOut = accPcm,
                        vocOut = vocPcm,
                        addonDir = addonDir,
                        modelsDir = modelsDir,
                        model = chosenModel,
                    ) { message, fraction ->
                        onProgress(message, 0.14f + fraction.coerceIn(0f, 1f) * 0.68f)
                    }
                    onProgress("提取参考音高曲线…", 0.84f)
                    val crepeModel = withContext(Dispatchers.IO) { store.ensureBundledCrepeModel() ?: store.crepeModelPath() }
                    KaraokeLocalAiRunner.extractPitchInSubprocess(
                        accPcm = accPcm,
                        vocPcm = vocPcm,
                        pitchJsonOut = pitchJson,
                        crepeModelPath = crepeModel,
                    ) { message, fraction ->
                        onProgress(message, 0.84f + fraction.coerceIn(0f, 1f) * 0.12f)
                    }
                    modelTag = chosenModel.catalogName
                    gpuModelLabel = chosenModel.shortLabel
                    pymssCompleted = true
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (gpuErr: Throwable) {
                    runCatching { Files.deleteIfExists(accPcm) }
                    runCatching { Files.deleteIfExists(vocPcm) }
                    runCatching { Files.deleteIfExists(pitchJson) }
                    onProgress("pymss GPU 异常，自动回退内置 ONNX…", 0.20f)
                }
            }
            if (!pymssCompleted) {
                val modelPath = store.localAiModelPath()
                onProgress("准备本机 AI 模型…", 0.05f)
                prepareModel(modelPath) { message, fraction ->
                    onProgress(message, 0.05f + fraction.coerceIn(0f, 1f) * 0.25f)
                }
                onProgress("本机 AI 模型已就绪", 0.30f)
                if (!Files.isRegularFile(origPcm)) {
                    onProgress("读取并解码本曲音频…", 0.35f)
                    val sourcePath = withContext(Dispatchers.IO) { sourceAudioProvider() }
                        ?: error("无法获取本曲音频文件")
                    withContext(Dispatchers.IO) { NativeKaraokeEngine.decodeToPcm(sourcePath, origPcm) }
                }
                onProgress("本机 AI 人声分离中…", 0.36f)
                withContext(Dispatchers.IO) { store.ensureBundledCrepeModel() }
                KaraokeLocalAiRunner.separateInSubprocess(
                    origPcm = origPcm,
                    accOut = accPcm,
                    vocOut = vocPcm,
                    pitchJsonOut = pitchJson,
                    modelPath = modelPath,
                ) { message, fraction ->
                    onProgress(message, 0.35f + fraction.coerceIn(0f, 1f) * 0.60f)
                }
            }
        } finally {
            runCatching { Files.deleteIfExists(origPcm) }
        }
        val pitchTrack = withContext(Dispatchers.IO) {
            val pitch = PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
            Files.writeString(cacheDir.resolve("source.txt"), SOURCE_LOCAL_AI, Charsets.UTF_8)
            Files.writeString(cacheDir.resolve("model.txt"), modelTag, Charsets.UTF_8)
            pitch
        }
        return pitchTrack to gpuModelLabel
    }

    private suspend fun prepareCloudStems(
        track: Track,
        songKey: String,
        stemKey: String,
        config: KaraokeServerConfig,
        cacheDir: Path,
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
        sourceAudioProvider: suspend () -> Path?,
        emitter: PrepEmitter,
        notice: String?,
        forceRegenerate: Boolean = false,
    ): DesktopKaraokePrepState {
        withContext(Dispatchers.IO) { Files.createDirectories(cacheDir) }
        emitter.update("查询服务端伴奏缓存…", 0.12f)
        val existing = if (forceRegenerate) {
            null
        } else {
            withContext(Dispatchers.IO) {
                serverClient.checkStem(config, stemKey).getOrThrow()
            }
        }
        if (existing?.ready != true) {
            emitter.update("读取本曲音频并上传…", 0.22f)
            val source = withContext(Dispatchers.IO) { sourceAudioProvider() }
                ?: error("无法获取本曲音频文件")
            val job = withContext(Dispatchers.IO) {
                serverClient.prepareStem(
                    config = config,
                    stemKey = stemKey,
                    songKey = songKey,
                    durationSec = (track.durationMs / 1_000L).toInt().coerceAtLeast(0),
                    audioFile = source,
                    force = forceRegenerate,
                ).getOrThrow()
            }
            val jobId = job.jobId
            var status = job
            var polls = 0
            var consecutivePollErrors = 0
            while (status.status.trim().lowercase() !in PREP_CLOUD_DONE_STATUSES) {
                if (status.status.trim().lowercase() in PREP_CLOUD_FAILED_STATUSES) {
                    error(status.error?.takeIf { it.isNotBlank() } ?: "服务端人声分离失败")
                }
                if (jobId.isBlank()) error("服务端未返回分离任务编号")
                if (++polls > PREP_CLOUD_POLL_LIMIT) error("等待服务端人声分离超时")
                delay(PREP_CLOUD_POLL_DELAY_MS)
                val normalized = normalizePrepCloudProgress(status.progress)
                emitter.update("AI 人声分离中…", 0.25f + normalized * 0.45f)
                val polled = withContext(Dispatchers.IO) { serverClient.pollJob(config, jobId) }
                val nextStatus = polled.getOrNull()
                if (nextStatus != null) {
                    consecutivePollErrors = 0
                    status = nextStatus
                } else {
                    val err = polled.exceptionOrNull()
                    if (err is CancellationException) throw err
                    if (++consecutivePollErrors >= 3) {
                        throw err ?: IllegalStateException("查询云端分离进度失败")
                    }
                }
            }
        }
        val accSource = cacheDir.resolve("accompaniment.m4a")
        val vocSource = cacheDir.resolve("vocals.m4a")
        try {
            emitter.update("下载伴奏轨…", 0.76f)
            withContext(Dispatchers.IO) {
                serverClient.downloadStemAsset(config, stemKey, "accompaniment.m4a", accSource).getOrThrow()
            }
            emitter.update("下载人声轨与音高轨…", 0.84f)
            withContext(Dispatchers.IO) {
                serverClient.downloadStemAsset(config, stemKey, "vocals.m4a", vocSource).getOrThrow()
                serverClient.downloadStemAsset(config, stemKey, "pitch.json", pitchJson).getOrThrow()
            }
            emitter.update("解码为演唱 PCM…", 0.92f)
            withContext(Dispatchers.IO) {
                NativeKaraokeEngine.decodeToPcm(accSource, accPcm)
                NativeKaraokeEngine.decodeToPcm(vocSource, vocPcm)
            }
        } finally {
            runCatching { Files.deleteIfExists(accSource) }
            runCatching { Files.deleteIfExists(vocSource) }
        }
        val pitchTrack = withContext(Dispatchers.IO) {
            val track = PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
            Files.writeString(cacheDir.resolve("source.txt"), SOURCE_CLOUD_AI, Charsets.UTF_8)
            touchAndPruneStemCache(cacheDir)
            track
        }
        val ready = emitter.state.copy(
            step = "云端 AI 伴奏已就绪",
            progress = 1f,
            isReady = true,
            origin = KaraokeStemOrigin.CLOUD_AI,
            notice = notice,
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchTrack = pitchTrack,
            tempDir = null,
        )
        emitter.set(ready)
        return ready
    }

    // ---------------- 卡拉OK歌单：云端/本地同步 + 后台串行解析队列 ----------------

    /** Loads the local playlist, syncs the cloud copy when configured, and queues unready songs. */
    fun loadAndSyncPlaylist(audioResolver: suspend (Track) -> Path?) {
        scope.launch {
            runCatching { store.purgeNonAiStemCaches() }
            val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
            var items = runCatching { store.listPlaylist() }.getOrDefault(emptyList())
            _playlistItems.value = items
            if (config.isConfigured) {
                val remote = runCatching { serverClient.pullPlaylist(config, 0L).getOrThrow() }.getOrNull()
                if (!remote.isNullOrEmpty()) {
                    items = runCatching { store.mergeRemotePlaylist(remote) }.getOrDefault(items)
                    _playlistItems.value = items
                }
            }
            refreshPlaylistStatuses(items)
            if (!config.isKaraokeReady) return@launch
            items.forEach { item ->
                val stemKey = karaokeStemKey(item.songKey, item.durationMs)
                val status = _queueStatuses.value[stemKey]?.status
                if (status != KaraokeQueueItemStatus.READY_LOCAL && status != KaraokeQueueItemStatus.READY_CLOUD) {
                    enqueueItem(item, audioResolver)
                }
            }
        }
    }

    /** Adds a track to the karaoke playlist and immediately queues its background stem parsing. */
    fun addToKaraokePlaylist(track: Track, audioResolver: suspend (Track) -> Path?) {
        val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        if (!config.isKaraokeReady) return
        val songKey = karaokeSongKey(track.title, track.artist)
        val now = System.currentTimeMillis()
        val item = KaraokePlaylistItem(
            songKey = songKey,
            stemKey = karaokeStemKey(songKey, track.durationMs),
            title = track.title,
            artist = track.artist,
            album = track.album,
            coverUrl = track.coverUrl.orEmpty(),
            durationMs = track.durationMs,
            trackJson = runCatching { PrepJson.encodeToString(track) }.getOrDefault("{}"),
            addedAt = now,
            updatedAt = now,
            deleted = false,
            stemReady = false,
        )
        runCatching { store.addToPlaylist(item) }
        _playlistItems.value = runCatching { store.listPlaylist() }.getOrDefault(_playlistItems.value)
        _queueStatuses.update { it - item.stemKey }
        enqueueItem(item, audioResolver)
        scope.launch {
            val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
            if (config.isConfigured) runCatching { serverClient.pushPlaylistItem(config, item) }
        }
    }

    fun removeFromKaraokePlaylist(songKey: String) {
        val item = _playlistItems.value.firstOrNull { it.songKey == songKey }
            ?: runCatching { store.listPlaylist().firstOrNull { it.songKey == songKey } }.getOrNull()
        runCatching { store.removeFromPlaylist(songKey) }
        _playlistItems.value = runCatching { store.listPlaylist() }
            .getOrDefault(_playlistItems.value.filterNot { it.songKey == songKey })
        if (item != null) {
            val key = karaokeStemKey(item.songKey, item.durationMs)
            _queueStatuses.update { it - key }
            if (_activeJob.value?.stemKey == key && job?.isActive != true) _activeJob.value = null
            if (activeQueueStemKey == key) abortQueueStemKey = key
        }
        scope.launch {
            val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
            if (config.isConfigured) runCatching { serverClient.deletePlaylistItem(config, songKey) }
        }
    }

    /** Re-syncs the cloud playlist and re-queues every song that is still not ready. */
    fun retryUnreadyInPlaylist(audioResolver: suspend (Track) -> Path?) {
        scope.launch {
            val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
            if (!config.isKaraokeReady) return@launch
            if (config.isConfigured) {
                val remote = runCatching { serverClient.pullPlaylist(config, 0L).getOrThrow() }.getOrNull()
                if (!remote.isNullOrEmpty()) {
                    val merged = runCatching { store.mergeRemotePlaylist(remote) }.getOrDefault(_playlistItems.value)
                    _playlistItems.value = merged
                }
            }
            val items = _playlistItems.value
            refreshPlaylistStatuses(items)
            items.forEach { item ->
                val stemKey = karaokeStemKey(item.songKey, item.durationMs)
                val status = _queueStatuses.value[stemKey]?.status
                if (status != KaraokeQueueItemStatus.READY_LOCAL && status != KaraokeQueueItemStatus.READY_CLOUD) {
                    enqueueItem(item, audioResolver)
                }
            }
        }
    }

    fun decodeTrack(item: KaraokePlaylistItem): Track {
        val parsed = runCatching { PrepJson.decodeFromString<Track>(item.trackJson) }.getOrNull()
        if (parsed != null) return parsed
        return Track(
            id = "karaoke-${item.songKey}",
            title = item.title,
            artist = item.artist,
            album = item.album,
            durationMs = item.durationMs,
            coverUrl = item.coverUrl.takeIf { it.isNotBlank() },
        )
    }

    private fun refreshPlaylistStatuses(items: List<KaraokePlaylistItem>) {
        val next = _queueStatuses.value.toMutableMap()
        for (item in items) {
            val stemKey = karaokeStemKey(item.songKey, item.durationMs)
            val existing = next[stemKey]
            if (existing?.status == KaraokeQueueItemStatus.QUEUED || existing?.status == KaraokeQueueItemStatus.PREPARING) {
                continue
            }
            when {
                isLocalStemCacheReady(stemKey) ->
                    next[stemKey] = KaraokeQueueProgress(KaraokeQueueItemStatus.READY_LOCAL, 1f, "本机已就绪")
                item.stemReady ->
                    next[stemKey] = KaraokeQueueProgress(KaraokeQueueItemStatus.READY_CLOUD, 1f, "云端已就绪")
            }
        }
        _queueStatuses.value = next
    }

    private fun enqueueItem(item: KaraokePlaylistItem, audioResolver: suspend (Track) -> Path?) {
        val stemKey = karaokeStemKey(item.songKey, item.durationMs)
        if (!queuedStemKeys.add(stemKey)) return
        updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.QUEUED, 0f, "排队等待解析"))
        if (queueChannel.trySend(QueueTask(item, audioResolver)).isFailure) {
            queuedStemKeys.remove(stemKey)
            updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.FAILED, 0f, "队列繁忙"))
        }
    }

    private suspend fun runQueueTask(task: QueueTask) {
        val songKey = task.item.songKey
        val stemKey = karaokeStemKey(songKey, task.item.durationMs)
        var requeue = false
        try {
            // Wait for any foreground karaoke preparation so we never parse two songs at once.
            while (job?.isActive == true) {
                if (_playlistItems.value.none { it.songKey == songKey }) {
                    _queueStatuses.update { it - stemKey }
                    queuedStemKeys.remove(stemKey)
                    return
                }
                delay(300L)
            }
            if (_playlistItems.value.none { it.songKey == songKey }) {
                _queueStatuses.update { it - stemKey }
                queuedStemKeys.remove(stemKey)
                return
            }
            activeQueueStemKey = stemKey
            processPlaylistTask(task)
            queuedStemKeys.remove(stemKey)
        } catch (_: PlaylistTaskCancelledException) {
            runCatching { store.deleteStemCache(stemKey) }
            _queueStatuses.update { it - stemKey }
            queuedStemKeys.remove(stemKey)
            if (job?.isActive != true && _activeJob.value?.stemKey == stemKey) _activeJob.value = null
        } catch (_: PlaylistTaskYieldException) {
            runCatching { store.deleteStemCache(stemKey) }
            requeue = true
            updateQueueStatus(
                stemKey,
                KaraokeQueueProgress(KaraokeQueueItemStatus.QUEUED, 0f, "等待前台伴奏准备完成"),
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            queuedStemKeys.remove(stemKey)
            val message = error.message?.takeIf { it.isNotBlank() } ?: "伴奏解析失败"
            updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.FAILED, 0f, message))
            publishQueueFailure(task.item, message)
        } finally {
            if (activeQueueStemKey == stemKey) activeQueueStemKey = null
            if (abortQueueStemKey == stemKey) abortQueueStemKey = null
            if (requeue) {
                delay(500L)
                queueChannel.trySend(task)
            }
        }
    }

    private suspend fun processPlaylistTask(task: QueueTask) {
        val item = task.item
        val songKey = item.songKey
        val stemKey = karaokeStemKey(songKey, item.durationMs)
        val track = decodeTrack(item)

        fun ensureActiveInPlaylist() {
            if (_playlistItems.value.none { it.songKey == songKey }) throw PlaylistTaskCancelledException()
            if (abortQueueStemKey == stemKey) throw PlaylistTaskCancelledException()
        }
        fun queueProgress(step: String, value: Float) {
            ensureActiveInPlaylist()
            if (job?.isActive == true) throw PlaylistTaskYieldException()
            publishQueueProgress(track, songKey, stemKey, step, value)
        }

        queueProgress("检查本地伴奏缓存…", 0.02f)
        val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        if (!config.isKaraokeReady) {
            error(KARAOKE_NOT_CONFIGURED_MESSAGE)
        }
        val cacheDir = store.stemCachePath(stemKey)
        val accPcm = cacheDir.resolve("acc.pcm")
        val vocPcm = cacheDir.resolve("voc.pcm")
        val pitchJson = cacheDir.resolve("pitch.json")
        val anyCacheFile = withContext(Dispatchers.IO) {
            listOf(accPcm, vocPcm, pitchJson).any { path ->
                runCatching { Files.exists(path) }.getOrDefault(false)
            }
        }
        val cachedPitch = if (anyCacheFile && !isAiStemCacheDir(cacheDir)) {
            withContext(Dispatchers.IO) { store.deleteStemCache(stemKey) }
            null
        } else {
            readCachedPitchTrack(accPcm, vocPcm, pitchJson, cacheDir)
        }
        if (cachedPitch != null) {
            val pitchTrack = upgradeLegacyPitchTrackIfNeeded(cachedPitch, pitchJson, config, stemKey)
            withContext(Dispatchers.IO) { touchCacheDir(cacheDir) }
            finishReadyLocal(track, songKey, stemKey, accPcm, vocPcm, pitchTrack, KaraokeStemOrigin.CACHE, "本机缓存命中")
            return
        }

        if (config.isConfigured) {
            queueProgress("查询云端伴奏缓存…", 0.06f)
            val cloudReady = withContext(Dispatchers.IO) {
                runCatching { serverClient.checkStem(config, stemKey).getOrThrow().ready }.getOrDefault(false)
            }
            if (cloudReady) {
                ensureActiveInPlaylist()
                markItemStemReady(item)
                finishReadyCloud(track, songKey, stemKey, "云端伴奏已就绪")
                return
            }
        }

        if (config.useLocalAiCompute) {
            try {
                val pitch = prepareQueueLocalAi(config, track, cacheDir, accPcm, vocPcm, pitchJson, task.audioResolver) { step, value ->
                    queueProgress(step, value)
                }
                finishReadyLocal(track, songKey, stemKey, accPcm, vocPcm, pitch, KaraokeStemOrigin.LOCAL_AI, "本机 AI 已就绪")
                activeQueueStemKey = null
                if (config.isConfigured && config.autoUploadLocalStems) {
                    uploadQueueStemsToCloud(config, track, songKey, stemKey, item, accPcm, vocPcm, pitchJson)
                }
                withContext(Dispatchers.IO) { touchAndPruneStemCache(cacheDir) }
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (cancelled: PlaylistTaskCancelledException) {
                throw cancelled
            } catch (yield: PlaylistTaskYieldException) {
                throw yield
            } catch (localError: Throwable) {
                deleteCachedStems(accPcm, vocPcm, pitchJson)
                val localReason = localError.message?.takeIf { it.isNotBlank() } ?: localError.javaClass.simpleName
                error("本机 AI 伴奏准备失败：$localReason")
            }
        }

        if (config.isConfigured) {
            try {
                prepareQueueCloud(config, track, songKey, stemKey, task.audioResolver) { step, value ->
                    queueProgress(step, value)
                }
                ensureActiveInPlaylist()
                markItemStemReady(item)
                finishReadyCloud(track, songKey, stemKey, "云端伴奏已就绪")
                return
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (cancelled: PlaylistTaskCancelledException) {
                throw cancelled
            } catch (yield: PlaylistTaskYieldException) {
                throw yield
            } catch (cloudError: Throwable) {
                deleteCachedStems(accPcm, vocPcm, pitchJson)
                val reason = cloudError.message?.takeIf { it.isNotBlank() } ?: cloudError.javaClass.simpleName
                error("云端 AI 伴奏准备失败：$reason")
            }
        }

        error(KARAOKE_NOT_CONFIGURED_MESSAGE)
    }

    private suspend fun prepareQueueLocalAi(
        config: KaraokeServerConfig,
        track: Track,
        cacheDir: Path,
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
        audioResolver: suspend (Track) -> Path?,
        onProgress: (String, Float) -> Unit,
    ): PitchTrack {
        // Queue tasks always honor the default pymss model configured in Settings (overridePymssModel = null).
        return runLocalAiSeparation(
            track = track,
            config = config,
            overridePymssModel = null,
            cacheDir = cacheDir,
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchJson = pitchJson,
            sourceAudioProvider = { audioResolver(track) },
            onProgress = { msg, frac -> onProgress(msg, frac) },
        ).first
    }

    private suspend fun prepareQueueCloud(
        config: KaraokeServerConfig,
        track: Track,
        songKey: String,
        stemKey: String,
        audioResolver: suspend (Track) -> Path?,
        onProgress: (String, Float) -> Unit,
    ) {
        onProgress("查询云端伴奏缓存…", 0.08f)
        val existing = withContext(Dispatchers.IO) { serverClient.checkStem(config, stemKey).getOrThrow() }
        if (!existing.ready) {
            onProgress("读取本曲音频并上传…", 0.14f)
            val source = withContext(Dispatchers.IO) { audioResolver(track) }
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
            var consecutivePollErrors = 0
            while (status.status.trim().lowercase() !in PREP_CLOUD_DONE_STATUSES) {
                if (status.status.trim().lowercase() in PREP_CLOUD_FAILED_STATUSES) {
                    error(status.error?.takeIf { it.isNotBlank() } ?: "服务端人声分离失败")
                }
                if (jobId.isBlank()) error("服务端未返回分离任务编号")
                if (++polls > PREP_CLOUD_POLL_LIMIT) error("等待服务端人声分离超时")
                delay(PREP_CLOUD_POLL_DELAY_MS)
                val normalized = normalizePrepCloudProgress(status.progress)
                onProgress("云端 AI 人声分离中…", 0.18f + normalized * 0.72f)
                val polled = withContext(Dispatchers.IO) { serverClient.pollJob(config, jobId) }
                val nextStatus = polled.getOrNull()
                if (nextStatus != null) {
                    consecutivePollErrors = 0
                    status = nextStatus
                } else {
                    val err = polled.exceptionOrNull()
                    if (err is CancellationException) throw err
                    if (++consecutivePollErrors >= 3) {
                        throw err ?: IllegalStateException("查询云端分离进度失败")
                    }
                }
            }
            onProgress("云端伴奏已就绪", 0.94f)
        }
    }

    private suspend fun uploadQueueStemsToCloud(
        config: KaraokeServerConfig,
        track: Track,
        songKey: String,
        stemKey: String,
        item: KaraokePlaylistItem,
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
    ) {
        val cacheDir = accPcm.parent
        if (cacheDir == null || stemSource(cacheDir) != SOURCE_LOCAL_AI) return
        val durationSec = (track.durationMs / 1_000L).toInt().coerceAtLeast(0)
        val uploaded = runCatching {
            serverClient.uploadStemsToServer(
                config = config,
                stemKey = stemKey,
                songKey = songKey,
                durationSec = durationSec,
                accStereoF32Pcm = accPcm,
                vocStereoF32Pcm = vocPcm,
                pitchJsonFile = pitchJson,
                model = uploadModelTag(cacheDir),
                onProgress = { _, fraction ->
                    if (_playlistItems.value.any { it.songKey == songKey }) {
                        val pct = (fraction.coerceIn(0f, 1f) * 100).roundToInt()
                        updateQueueStatus(
                            stemKey,
                            KaraokeQueueProgress(
                                KaraokeQueueItemStatus.READY_LOCAL,
                                1f,
                                "本机已就绪 · 上传云端缓存中… $pct%",
                            ),
                        )
                    }
                },
            ).getOrThrow()
        }
        if (_playlistItems.value.none { it.songKey == songKey }) return
        if (uploaded.isSuccess) {
            markItemStemReady(item)
            updateQueueStatus(
                stemKey,
                KaraokeQueueProgress(KaraokeQueueItemStatus.READY_LOCAL, 1f, "本机已就绪 · 已同步云端缓存"),
            )
        } else {
            updateQueueStatus(
                stemKey,
                KaraokeQueueProgress(KaraokeQueueItemStatus.READY_LOCAL, 1f, "本机已就绪 · 云端同步失败"),
            )
        }
    }

    private fun publishQueueProgress(
        track: Track,
        songKey: String,
        stemKey: String,
        step: String,
        progress: Float,
    ) {
        val value = progress.coerceIn(0f, 1f)
        updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.PREPARING, value, step))
        if (job?.isActive == true) return
        _activeJob.value = DesktopKaraokePrepState(
            track = track,
            songKey = songKey,
            stemKey = stemKey,
            step = step,
            progress = value,
            isReady = false,
            origin = null,
            notice = null,
            error = null,
            accPcm = null,
            vocPcm = null,
            pitchTrack = null,
            tempDir = null,
        )
    }

    private fun updateQueueStatus(stemKey: String, progress: KaraokeQueueProgress) {
        _queueStatuses.update { it + (stemKey to progress) }
    }

    private fun finishReadyLocal(
        track: Track,
        songKey: String,
        stemKey: String,
        accPcm: Path,
        vocPcm: Path,
        pitchTrack: PitchTrack,
        origin: KaraokeStemOrigin,
        detail: String,
    ) {
        if (_playlistItems.value.none { it.songKey == songKey }) throw PlaylistTaskCancelledException()
        updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.READY_LOCAL, 1f, detail))
        if (job?.isActive == true) return
        _activeJob.value = DesktopKaraokePrepState(
            track = track,
            songKey = songKey,
            stemKey = stemKey,
            step = "歌单伴奏已就绪",
            progress = 1f,
            isReady = true,
            origin = origin,
            notice = if (origin == KaraokeStemOrigin.OFFLINE_MIDSIDE) PREP_OFFLINE_NOTICE else null,
            error = null,
            accPcm = accPcm,
            vocPcm = vocPcm,
            pitchTrack = pitchTrack,
            tempDir = null,
        )
    }

    private fun finishReadyCloud(track: Track, songKey: String, stemKey: String, detail: String) {
        if (_playlistItems.value.none { it.songKey == songKey }) throw PlaylistTaskCancelledException()
        updateQueueStatus(stemKey, KaraokeQueueProgress(KaraokeQueueItemStatus.READY_CLOUD, 1f, detail))
        if (job?.isActive == true) return
        _activeJob.value = DesktopKaraokePrepState(
            track = track,
            songKey = songKey,
            stemKey = stemKey,
            step = "云端伴奏已就绪",
            progress = 1f,
            isReady = true,
            origin = KaraokeStemOrigin.CLOUD_AI,
            notice = null,
            error = null,
            accPcm = null,
            vocPcm = null,
            pitchTrack = null,
            tempDir = null,
        )
    }

    private fun publishQueueFailure(item: KaraokePlaylistItem, message: String) {
        if (job?.isActive == true) return
        val songKey = item.songKey
        val stemKey = karaokeStemKey(songKey, item.durationMs)
        _activeJob.value = DesktopKaraokePrepState(
            track = decodeTrack(item),
            songKey = songKey,
            stemKey = stemKey,
            step = "伴奏准备失败",
            progress = 0f,
            isReady = false,
            origin = null,
            notice = null,
            error = message,
            accPcm = null,
            vocPcm = null,
            pitchTrack = null,
            tempDir = null,
        )
    }

    private fun markItemStemReady(item: KaraokePlaylistItem) {
        val current = runCatching { store.listPlaylist() }.getOrDefault(emptyList())
            .firstOrNull { it.songKey == item.songKey } ?: return
        if (current.stemReady) return
        val updated = current.copy(
            stemReady = true,
            updatedAt = maxOf(System.currentTimeMillis(), current.updatedAt + 1L),
        )
        runCatching { store.addToPlaylist(updated) }
        _playlistItems.value = runCatching { store.listPlaylist() }.getOrDefault(_playlistItems.value)
        scope.launch {
            val config = runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
            if (config.isConfigured) runCatching { serverClient.pushPlaylistItem(config, updated) }
        }
    }

    private fun stemSource(cacheDir: Path): String? =
        runCatching { Files.readString(cacheDir.resolve("source.txt")).trim() }.getOrNull()

    private fun isAiStemCacheDir(cacheDir: Path): Boolean {
        val source = stemSource(cacheDir)
        return source == SOURCE_CLOUD_AI || source == SOURCE_LOCAL_AI
    }

    private fun isLocalStemCacheReady(stemKey: String): Boolean {
        val dir = store.stemCachePath(stemKey)
        val files = listOf("acc.pcm", "voc.pcm", "pitch.json").map { name -> dir.resolve(name) }
        val anyExists = files.any { file -> runCatching { Files.exists(file) }.getOrDefault(false) }
        if (anyExists && !isAiStemCacheDir(dir)) {
            runCatching { store.deleteStemCache(stemKey) }
            return false
        }
        return files.all { file ->
            runCatching { Files.isRegularFile(file) && Files.size(file) > 0L }.getOrDefault(false)
        } && isAiStemCacheDir(dir)
    }

    private suspend fun readCachedPitchTrack(
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
        cacheDir: Path,
    ): PitchTrack? =
        withContext(Dispatchers.IO) {
            val ready = listOf(accPcm, vocPcm, pitchJson).all { file ->
                runCatching { Files.isRegularFile(file) && Files.size(file) > 0L }.getOrDefault(false)
            }
            if (!ready || !isAiStemCacheDir(cacheDir)) return@withContext null
            runCatching { PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson)) }.getOrNull()
        }

    /**
     * Upgrades cached legacy pitch tracks to v5: prefers a fresh v5 `pitch.json`
     * from the server when configured, otherwise re-extracts locally from `voc.pcm`
     * with CREPE Small (falling back to YIN), then smooths any leftover v1 bars.
     */
    private suspend fun upgradeLegacyPitchTrackIfNeeded(
        pitchTrack: PitchTrack,
        pitchJson: Path,
        config: KaraokeServerConfig,
        stemKey: String,
    ): PitchTrack {
        if (pitchTrack.version >= 5) return pitchTrack
        var base = pitchTrack
        if (config.isConfigured) {
            val refreshed = withContext(Dispatchers.IO) {
                runCatching {
                    serverClient.downloadStemAsset(config, stemKey, "pitch.json", pitchJson).getOrThrow()
                    PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
                }.getOrNull()
            }
            if (refreshed != null) {
                if (refreshed.version >= 5) return refreshed
                base = refreshed
            }
        }
        val vocPcm = pitchJson.parent?.resolve("voc.pcm")
        val accPcm = pitchJson.parent?.resolve("acc.pcm")
        // A valid instrumental can produce no notes. Never replace cached notes
        // with an empty result from truncated or mismatched stereo float PCM.
        val localUpgrade = if (vocPcm != null && accPcm != null && withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = Files.size(vocPcm)
                    bytes >= 44100L * 8 * 120 / 1000 && bytes % 8 == 0L && Files.size(accPcm) == bytes
                }.getOrDefault(false)
            }) {
            withContext(Dispatchers.IO) {
                val model = store.ensureBundledCrepeModel()
                val crepe = if (model != null) {
                    runCatching { extractCrepePitchTrack(vocPcm, model, accPcmPath = accPcm) }.getOrNull()
                } else {
                    null
                }
                crepe ?: runCatching { extractLocalPitchTrack(vocPcm, channels = 2, accPcmPath = accPcm) }.getOrNull()
            }
        } else {
            null
        }
        if (localUpgrade != null && (localUpgrade.version >= 5 || localUpgrade.bars.isNotEmpty() || base.bars.isEmpty())) {
            withContext(Dispatchers.IO) {
                runCatching {
                    Files.writeString(pitchJson, PrepJson.encodeToString(localUpgrade), Charsets.UTF_8)
                }
            }
            return localUpgrade
        }
        val smoothed = smoothPitchTrack(base)
        withContext(Dispatchers.IO) {
            runCatching {
                Files.writeString(pitchJson, PrepJson.encodeToString(smoothed), Charsets.UTF_8)
            }
        }
        return smoothed
    }

    private fun stemModel(cacheDir: Path): String? =
        runCatching { Files.readString(cacheDir.resolve("model.txt"), Charsets.UTF_8).trim() }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }

    private fun uploadModelTag(cacheDir: Path): String {
        val raw = stemModel(cacheDir) ?: return "pc_mdx_kara2"
        return if (raw.startsWith("pc_")) raw else "pc_$raw"
    }

    private fun deleteCachedStems(accPcm: Path, vocPcm: Path, pitchJson: Path) {
        listOf(accPcm, vocPcm, pitchJson).forEach { path -> runCatching { Files.deleteIfExists(path) } }
        pitchJson.parent?.let { dir ->
            runCatching { Files.deleteIfExists(dir.resolve("source.txt")) }
            runCatching { Files.deleteIfExists(dir.resolve("model.txt")) }
        }
    }

    private fun touchCacheDir(cacheDir: Path) {
        runCatching { Files.setLastModifiedTime(cacheDir, FileTime.fromMillis(System.currentTimeMillis())) }
    }

    private fun touchAndPruneStemCache(cacheDir: Path) {
        touchCacheDir(cacheDir)
        runCatching { store.pruneStemsCache(MAX_DESKTOP_STEM_CACHE_BYTES, setOf(cacheDir.fileName.toString())) }
    }
}

private const val MAX_DESKTOP_STEM_CACHE_BYTES = 1024L * 1024L * 1024L

private fun normalizePrepCloudProgress(progress: Float): Float =
    (if (progress > 1f) progress / 100f else progress).coerceIn(0f, 1f)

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

private class PrepEmitter(
    private val onState: (DesktopKaraokePrepState) -> Unit,
    initial: DesktopKaraokePrepState,
) {
    var state: DesktopKaraokePrepState = initial
        private set

    fun update(
        step: String,
        progress: Float,
        transform: (DesktopKaraokePrepState) -> DesktopKaraokePrepState = { it },
    ) {
        state = transform(state).copy(step = step, progress = progress.coerceIn(0f, 1f))
        onState(state)
    }

    fun set(newState: DesktopKaraokePrepState) {
        state = newState
        onState(state)
    }
}
