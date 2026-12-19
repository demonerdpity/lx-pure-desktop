package com.lxpure.music.core.karaoke

import com.lxpure.desktop.NativeKaraokeEngine
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

private val PrepJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private const val PREP_OFFLINE_NOTICE = "离线实时伴奏模式（配置自建 K 歌服务可解锁 AI 纯净伴奏）"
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _activeJob = MutableStateFlow<DesktopKaraokePrepState?>(null)
    val activeJob: StateFlow<DesktopKaraokePrepState?> = _activeJob.asStateFlow()
    private var job: Job? = null
    private var uploadJob: Job? = null

    fun startOrReuse(track: Track, sourceAudioProvider: suspend () -> Path?) {
        val songKey = karaokeSongKey(track.title, track.artist)
        val stemKey = karaokeStemKey(songKey, track.durationMs)
        val existing = _activeJob.value
        if (existing != null && existing.stemKey == stemKey && existing.error == null &&
            (existing.isReady || job?.isActive == true)
        ) {
            return
        }

        cancel()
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
                val ready = prepareStems(track, songKey, stemKey, sourceAudioProvider, publish)
                if (!isActive) throw CancellationException("伴奏准备已取消")
                _activeJob.value = ready
                if (ready.origin == KaraokeStemOrigin.LOCAL_AI) {
                    val config = withContext(Dispatchers.IO) {
                        runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
                    }
                    if (config.isConfigured && config.autoUploadLocalStems) {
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
        val pitchJson = store.stemsCacheDir(stemKey).resolve("pitch.json")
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
    ): DesktopKaraokePrepState {
        val cacheDir = store.stemsCacheDir(stemKey)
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

        val cacheReady = withContext(Dispatchers.IO) {
            listOf(accPcm, vocPcm, pitchJson).all { path ->
                runCatching { Files.isRegularFile(path) && Files.size(path) > 0L }.getOrDefault(false)
            }
        }
        if (cacheReady) {
            val pitchTrack = withContext(Dispatchers.IO) {
                runCatching { PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson)) }.getOrNull()
            }
            if (pitchTrack != null) {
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

        val config = withContext(Dispatchers.IO) {
            runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        }

        if (config.useLocalAiCompute) {
            try {
                return prepareLocalAi(track, cacheDir, accPcm, vocPcm, pitchJson, sourceAudioProvider, emitter)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (localError: Throwable) {
                listOf(accPcm, vocPcm, pitchJson).forEach { path ->
                    runCatching { Files.deleteIfExists(path) }
                }
                val reason = localError.message?.takeIf { it.isNotBlank() } ?: localError.javaClass.simpleName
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
                            notice = "本机 AI 暂不可用（$reason），已切换云端 AI 伴奏",
                        )
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Throwable) {
                        listOf(accPcm, vocPcm, pitchJson).forEach { path ->
                            runCatching { Files.deleteIfExists(path) }
                        }
                        return prepareOfflineStems(
                            sourceAudioProvider = sourceAudioProvider,
                            emitter = emitter,
                            notice = "本机 AI 与云端服务暂不可用，已切换$PREP_OFFLINE_NOTICE",
                        )
                    }
                }
                return prepareOfflineStems(
                    sourceAudioProvider = sourceAudioProvider,
                    emitter = emitter,
                    notice = "本机 AI 暂不可用，已切换$PREP_OFFLINE_NOTICE",
                )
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
                )
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Throwable) {
                listOf(accPcm, vocPcm, pitchJson).forEach { path ->
                    runCatching { Files.deleteIfExists(path) }
                }
                return prepareOfflineStems(
                    sourceAudioProvider = sourceAudioProvider,
                    emitter = emitter,
                    notice = "服务端暂不可用，已切换$PREP_OFFLINE_NOTICE",
                )
            }
        }

        return prepareOfflineStems(
            sourceAudioProvider = sourceAudioProvider,
            emitter = emitter,
            notice = PREP_OFFLINE_NOTICE,
        )
    }

    private suspend fun prepareLocalAi(
        track: Track,
        cacheDir: Path,
        accPcm: Path,
        vocPcm: Path,
        pitchJson: Path,
        sourceAudioProvider: suspend () -> Path?,
        emitter: PrepEmitter,
    ): DesktopKaraokePrepState {
        val modelPath = store.localAiModelPath()
        withContext(Dispatchers.IO) { Files.createDirectories(cacheDir) }
        emitter.update("准备本机 AI 模型…", 0.05f)
        if (!KaraokeLocalAiRunner.isModelReady(modelPath)) {
            KaraokeLocalAiRunner.ensureModelDownloaded(modelPath) { message, fraction ->
                emitter.update(message, 0.05f + fraction.coerceIn(0f, 1f) * 0.25f)
            }
        }
        emitter.update("本机 AI 模型已就绪", 0.30f)

        val origPcm = cacheDir.resolve("orig.pcm")
        try {
            emitter.update("读取并解码本曲音频…", 0.35f)
            val sourcePath = withContext(Dispatchers.IO) { sourceAudioProvider() }
                ?: error("无法获取本曲音频文件")
            withContext(Dispatchers.IO) {
                NativeKaraokeEngine.decodeToPcm(sourcePath, origPcm)
            }
            emitter.update("本机 AI 人声分离中…", 0.36f)
            KaraokeLocalAiRunner.separateInSubprocess(
                origPcm = origPcm,
                accOut = accPcm,
                vocOut = vocPcm,
                pitchJsonOut = pitchJson,
                modelPath = modelPath,
            ) { message, fraction ->
                emitter.update(message, 0.35f + fraction.coerceIn(0f, 1f) * 0.60f)
            }
        } finally {
            runCatching { Files.deleteIfExists(origPcm) }
        }
        val pitchTrack = withContext(Dispatchers.IO) {
            PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
        }
        val ready = emitter.state.copy(
            step = "本机 AI 伴奏已就绪",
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
    ): DesktopKaraokePrepState {
        withContext(Dispatchers.IO) { Files.createDirectories(cacheDir) }
        emitter.update("查询服务端伴奏缓存…", 0.12f)
        val existing = withContext(Dispatchers.IO) {
            serverClient.checkStem(config, stemKey).getOrThrow()
        }
        if (!existing.ready) {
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
                ).getOrThrow()
            }
            val jobId = job.jobId
            var status = job
            var polls = 0
            while (status.status.trim().lowercase() !in PREP_CLOUD_DONE_STATUSES) {
                if (status.status.trim().lowercase() in PREP_CLOUD_FAILED_STATUSES) {
                    error(status.error?.takeIf { it.isNotBlank() } ?: "服务端人声分离失败")
                }
                if (jobId.isBlank()) error("服务端未返回分离任务编号")
                if (++polls > PREP_CLOUD_POLL_LIMIT) error("等待服务端人声分离超时")
                delay(PREP_CLOUD_POLL_DELAY_MS)
                val normalized = normalizePrepCloudProgress(status.progress)
                emitter.update("AI 人声分离中…", 0.25f + normalized * 0.45f)
                status = withContext(Dispatchers.IO) {
                    serverClient.pollJob(config, jobId).getOrThrow()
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
            PrepJson.decodeFromString<PitchTrack>(Files.readString(pitchJson))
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

    private suspend fun prepareOfflineStems(
        sourceAudioProvider: suspend () -> Path?,
        emitter: PrepEmitter,
        notice: String,
    ): DesktopKaraokePrepState {
        emitter.update("准备本机离线伴奏…", 0.10f)
        val tempDir = withContext(Dispatchers.IO) { Files.createTempDirectory("lx-karaoke-offline-") }
        try {
            emitter.update("读取本曲音频…", 0.16f) { it.copy(tempDir = tempDir) }
            val sourcePath = withContext(Dispatchers.IO) { sourceAudioProvider() }
                ?: error("无法获取本曲音频文件")
            emitter.update("解码本机音频…", 0.32f)
            val decodedPcm = tempDir.resolve("decoded.pcm")
            withContext(Dispatchers.IO) {
                NativeKaraokeEngine.decodeToPcm(sourcePath, decodedPcm)
            }
            emitter.update("分离伴奏与人声…", 0.52f)
            val accPcm = tempDir.resolve("acc.pcm")
            val vocPcm = tempDir.resolve("voc.pcm")
            withContext(Dispatchers.IO) {
                separateMidSidePcmFiles(decodedPcm, accPcm, vocPcm)
                runCatching { Files.deleteIfExists(decodedPcm) }
            }
            emitter.update("提取参考音高轨迹…", 0.76f)
            val pitchTrack = withContext(Dispatchers.IO) {
                extractLocalPitchTrack(vocPcm, channels = NativeKaraokeEngine.CHANNELS)
            }
            val ready = emitter.state.copy(
                step = "本地伴奏已就绪",
                progress = 1f,
                isReady = true,
                origin = KaraokeStemOrigin.OFFLINE_MIDSIDE,
                notice = notice,
                accPcm = accPcm,
                vocPcm = vocPcm,
                pitchTrack = pitchTrack,
                tempDir = tempDir,
            )
            emitter.set(ready)
            return ready
        } catch (cancel: CancellationException) {
            deleteRecursively(tempDir)
            throw cancel
        } catch (error: Throwable) {
            deleteRecursively(tempDir)
            throw error
        }
    }
}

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
