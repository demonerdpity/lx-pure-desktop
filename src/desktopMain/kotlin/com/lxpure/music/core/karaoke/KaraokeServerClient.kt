package com.lxpure.music.core.karaoke

import com.lxpure.music.core.userapi.desktopSystemProxySelector
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

@Serializable
private data class RecordsResponse(
    @SerialName("server_time") val serverTime: Long = 0,
    val records: List<KaraokeRecord> = emptyList(),
)

@Serializable
private data class RecordPushResponse(
    val ok: Boolean = false,
    val applied: Boolean = false,
    val record: KaraokeRecord? = null,
)

@Serializable
private data class LatencyProfilesResponse(
    val profiles: List<LatencyProfile> = emptyList(),
)

@Serializable
private data class LatencyProfileResponse(
    val ok: Boolean = false,
    val profile: LatencyProfile? = null,
)

@Serializable
private data class StagingCommitRequest(
    @SerialName("song_key") val songKey: String = "",
    @SerialName("duration_sec") val durationSec: Int = 0,
    val model: String = "pc_mdx_kara2",
)

@Serializable
data class StemCheckResponse(
    val ready: Boolean = false,
    @SerialName("stem_key") val stemKey: String = "",
    val urls: Map<String, String> = emptyMap(),
    val assets: List<String> = emptyList(),
    val model: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

private const val UPLOAD_WAV_CHUNK_FRAMES = 4096

/** Desktop client for `lx-pure-karaoke-server` (Bearer token auth, JSON over HTTP). */
class KaraokeServerClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun baseUrl(config: KaraokeServerConfig): HttpUrl {
        val raw = config.serverUrl.trim().trimEnd('/')
        return raw.toHttpUrlOrNull() ?: throw IllegalArgumentException("Karaoke 服务地址无效")
    }

    private fun apiUrl(config: KaraokeServerConfig, vararg segments: String): HttpUrl {
        val builder = baseUrl(config).newBuilder().addPathSegment("api").addPathSegment("v1")
        segments.forEach { builder.addPathSegment(it) }
        return builder.build()
    }

    private fun requestBuilder(config: KaraokeServerConfig, url: HttpUrl): Request.Builder =
        Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${config.apiToken.trim()}")
            .header("Accept", "application/json")

    private fun executeForBody(request: Request): String {
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "Karaoke 服务请求失败（HTTP ${response.code}）：${body.take(300)}"
                )
            }
            return body
        }
    }

    fun testHealth(config: KaraokeServerConfig): Result<KaraokeServerHealth> = runCatching {
        val request = requestBuilder(config, apiUrl(config, "health")).get().build()
        json.decodeFromString<KaraokeServerHealth>(executeForBody(request))
    }

    /** POST /api/v1/stems/check with JSON {"stem_key": stemKey}. */
    fun checkStem(config: KaraokeServerConfig, stemKey: String): Result<StemCheckResult> = runCatching {
        val body = """{"stem_key":${json.encodeToString(stemKey)}}"""
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = requestBuilder(config, apiUrl(config, "stems", "check")).post(body).build()
        httpClient.newCall(request).execute().use { response ->
            val respBody = response.body?.string().orEmpty()
            if (response.code == 404) {
                StemCheckResult(ready = false, stemKey = stemKey)
            } else {
                if (!response.isSuccessful) {
                    throw IllegalStateException(
                        "Karaoke 服务请求失败（HTTP ${response.code}）：${respBody.take(300)}"
                    )
                }
                json.decodeFromString<StemCheckResult>(respBody)
            }
        }
    }

    /** POST /api/v1/stems/prepare (multipart audio upload); returns the async job status. */
    fun prepareStem(
        config: KaraokeServerConfig,
        stemKey: String,
        songKey: String,
        durationSec: Int,
        audioFile: Path,
        force: Boolean = false,
    ): Result<StemJobStatus> = runCatching {
        require(Files.isRegularFile(audioFile)) { "音频文件不存在：$audioFile" }
        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("stem_key", stemKey)
            .addFormDataPart("song_key", songKey)
            .addFormDataPart("duration_sec", durationSec.toString())
            .addFormDataPart(
                "file",
                audioFile.fileName?.toString() ?: "audio.bin",
                audioFile.toFile().asRequestBody("application/octet-stream".toMediaType()),
            )
        if (force) multipartBuilder.addFormDataPart("force", "true")
        val multipart = multipartBuilder.build()
        val request = requestBuilder(config, apiUrl(config, "stems", "prepare"))
            .post(multipart)
            .build()
        json.decodeFromString<StemJobStatus>(executeForBody(request))
    }

    /** GET /api/v1/stems/jobs/{jobId}. */
    fun pollJob(config: KaraokeServerConfig, jobId: String): Result<StemJobStatus> = runCatching {
        val request = requestBuilder(config, apiUrl(config, "stems", "jobs", jobId)).get().build()
        json.decodeFromString<StemJobStatus>(executeForBody(request))
    }

    /** GET /api/v1/stems/{stemKey}/{assetName}, streamed to [targetFile]. */
    fun downloadStemAsset(
        config: KaraokeServerConfig,
        stemKey: String,
        assetName: String,
        targetFile: Path,
    ): Result<Path> = runCatching {
        require(assetName.isNotBlank() && !assetName.contains('/') && !assetName.contains('\\') && assetName != "..") {
            "非法资源名：$assetName"
        }
        val request = requestBuilder(config, apiUrl(config, "stems", stemKey, assetName))
            .get()
            .build()
        val absoluteTarget = targetFile.toAbsolutePath()
        absoluteTarget.parent?.let { Files.createDirectories(it) }
        val tempFile = absoluteTarget.resolveSibling(absoluteTarget.fileName.toString() + ".part")
        var lastError: Throwable? = null
        for (attempt in 1..3) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        val body = response.body?.string().orEmpty().take(300)
                        throw IllegalStateException(
                            "Karaoke 服务请求失败（HTTP ${response.code}）：$body"
                        )
                    }
                    val stream = response.body?.byteStream() ?: throw IllegalStateException("响应体为空")
                    stream.use { input ->
                        tempFile.toFile().outputStream().use { output -> input.copyTo(output) }
                    }
                }
                Files.move(tempFile, absoluteTarget, StandardCopyOption.REPLACE_EXISTING)
                return@runCatching targetFile
            } catch (error: Throwable) {
                runCatching { Files.deleteIfExists(tempFile) }
                lastError = error
                val retryable = error is java.io.IOException && attempt < 3
                if (!retryable) throw error
                Thread.sleep(attempt * 1000L)
            }
        }
        throw lastError ?: IllegalStateException("下载伴奏资源失败：$assetName")
    }

    /**
     * Streams already-separated local stems to the server staging endpoints
     * (`PUT /api/v1/stems/staging/{stemKey}/{asset}` + `POST .../commit`) so
     * mobile clients can reuse the cached result. Temp WAV files are removed
     * in `finally` regardless of success.
     */
    suspend fun uploadStemsToServer(
        config: KaraokeServerConfig,
        stemKey: String,
        songKey: String,
        durationSec: Int,
        accStereoF32Pcm: Path,
        vocStereoF32Pcm: Path,
        pitchJsonFile: Path,
        model: String = "pc_mdx_kara2",
        onProgress: suspend (String, Float) -> Unit = { _, _ -> },
    ): Result<StemCheckResponse> = runCatching {
        require(config.isConfigured) { "Karaoke 服务未配置" }
        require(Files.isRegularFile(accStereoF32Pcm)) { "伴奏 PCM 不存在：$accStereoF32Pcm" }
        require(Files.isRegularFile(vocStereoF32Pcm)) { "人声 PCM 不存在：$vocStereoF32Pcm" }
        require(Files.isRegularFile(pitchJsonFile)) { "音高轨文件不存在：$pitchJsonFile" }
        val uploadClient = httpClient.newBuilder()
            .writeTimeout(120, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()
        val tempDir = Files.createTempDirectory("karaoke-upload-")
        val tempAccWav = tempDir.resolve("accompaniment.wav")
        val tempVocWav = tempDir.resolve("vocals.wav")
        try {
            onProgress("编码伴奏轨…", 0.04f)
            withContext(Dispatchers.IO) { encodeStereoF32ToWav(accStereoF32Pcm, tempAccWav) }
            onProgress("编码人声轨…", 0.10f)
            withContext(Dispatchers.IO) { encodeStereoF32ToWav(vocStereoF32Pcm, tempVocWav) }
            onProgress("上传伴奏轨…", 0.16f)
            withContext(Dispatchers.IO) {
                putStagingFile(uploadClient, config, stemKey, "accompaniment", tempAccWav, "application/octet-stream")
            }
            onProgress("上传人声轨…", 0.42f)
            withContext(Dispatchers.IO) {
                putStagingFile(uploadClient, config, stemKey, "vocals", tempVocWav, "application/octet-stream")
            }
            onProgress("上传音高轨…", 0.68f)
            withContext(Dispatchers.IO) {
                putStagingFile(uploadClient, config, stemKey, "pitch", pitchJsonFile, "application/json")
            }
            onProgress("云端缓存转码发布中…", 0.82f)
            val commitBody = json.encodeToString(
                StagingCommitRequest(songKey = songKey, durationSec = durationSec, model = model)
            ).toRequestBody("application/json; charset=utf-8".toMediaType())
            val commitRequest = requestBuilder(config, apiUrl(config, "stems", "staging", stemKey, "commit"))
                .post(commitBody)
                .build()
            val responseText = withContext(Dispatchers.IO) {
                uploadClient.newCall(commitRequest).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw IllegalStateException(
                            "Karaoke 服务请求失败（HTTP ${response.code}）：${text.take(300)}"
                        )
                    }
                    text
                }
            }
            onProgress("云端缓存就绪", 1f)
            json.decodeFromString<StemCheckResponse>(responseText)
        } finally {
            runCatching { Files.deleteIfExists(tempAccWav) }
            runCatching { Files.deleteIfExists(tempVocWav) }
            runCatching { Files.deleteIfExists(tempDir) }
        }
    }

    private fun putStagingFile(
        client: OkHttpClient,
        config: KaraokeServerConfig,
        stemKey: String,
        asset: String,
        file: Path,
        mediaType: String,
    ) {
        val request = requestBuilder(config, apiUrl(config, "stems", "staging", stemKey, asset))
            .put(file.toFile().asRequestBody(mediaType.toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "Karaoke 服务请求失败（HTTP ${response.code}）：${body.take(300)}"
                )
            }
        }
    }

    private fun encodeStereoF32ToWav(sourceF32Pcm: Path, targetWav: Path) {
        val totalFrames = Files.size(sourceF32Pcm) / 8L
        val dataBytes = totalFrames * 4L
        targetWav.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        val inBytes = ByteArray(UPLOAD_WAV_CHUNK_FRAMES * 8)
        val inBuffer = ByteBuffer.wrap(inBytes).order(ByteOrder.LITTLE_ENDIAN)
        val outBytes = ByteArray(UPLOAD_WAV_CHUNK_FRAMES * 4)
        val outBuffer = ByteBuffer.wrap(outBytes).order(ByteOrder.LITTLE_ENDIAN)
        FileInputStream(sourceF32Pcm.toFile()).buffered(64 * 1024).use { input ->
            FileOutputStream(targetWav.toFile()).buffered(64 * 1024).use { output ->
                val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                header.put("RIFF".toByteArray(Charsets.US_ASCII))
                header.putInt((36L + dataBytes).coerceAtMost(0xFFFFFFFFL).toInt())
                header.put("WAVE".toByteArray(Charsets.US_ASCII))
                header.put("fmt ".toByteArray(Charsets.US_ASCII))
                header.putInt(16)
                header.putShort(1)
                header.putShort(2)
                header.putInt(44100)
                header.putInt(44100 * 4)
                header.putShort(4)
                header.putShort(16)
                header.put("data".toByteArray(Charsets.US_ASCII))
                header.putInt(dataBytes.coerceAtMost(0xFFFFFFFFL).toInt())
                output.write(header.array())

                var remainingBytes = totalFrames * 8L
                while (remainingBytes > 0) {
                    val want = minOf(remainingBytes, inBytes.size.toLong()).toInt()
                    var got = 0
                    while (got < want) {
                        val n = input.read(inBytes, got, want - got)
                        if (n < 0) break
                        got += n
                    }
                    if (got < 8) break
                    val frames = got / 8
                    inBuffer.clear()
                    outBuffer.clear()
                    for (i in 0 until frames) {
                        val left = inBuffer.float.coerceIn(-1f, 1f)
                        val right = inBuffer.float.coerceIn(-1f, 1f)
                        outBuffer.putShort((left * 32767f).roundToInt().toShort())
                        outBuffer.putShort((right * 32767f).roundToInt().toShort())
                    }
                    output.write(outBytes, 0, frames * 4)
                    remainingBytes -= got.toLong()
                    if (got < want) break
                }
            }
        }
    }

    /** GET /api/v1/records?since=&limit=; returns (server_time, records). */
    fun pullRecords(
        config: KaraokeServerConfig,
        sinceMs: Long,
    ): Result<Pair<Long, List<KaraokeRecord>>> = runCatching {
        val url = apiUrl(config, "records").newBuilder()
            .addQueryParameter("since", sinceMs.coerceAtLeast(0L).toString())
            .addQueryParameter("limit", "1000")
            .build()
        val request = requestBuilder(config, url).get().build()
        val response = json.decodeFromString<RecordsResponse>(executeForBody(request))
        response.serverTime to response.records
    }

    /** POST /api/v1/records; returns the server's canonical stored record. */
    fun pushRecord(config: KaraokeServerConfig, record: KaraokeRecord): Result<KaraokeRecord> = runCatching {
        val body = json.encodeToString(record)
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = requestBuilder(config, apiUrl(config, "records")).post(body).build()
        val response = json.decodeFromString<RecordPushResponse>(executeForBody(request))
        response.record ?: throw IllegalStateException("Karaoke 服务未返回成绩记录")
    }

    /** DELETE /api/v1/records/{recordId} (server writes a soft-delete tombstone). */
    fun deleteRecord(config: KaraokeServerConfig, recordId: String): Result<Unit> = runCatching {
        val request = requestBuilder(config, apiUrl(config, "records", recordId)).delete().build()
        executeForBody(request)
        Unit
    }

    fun pullLatencyProfiles(config: KaraokeServerConfig): Result<List<LatencyProfile>> = runCatching {
        val request = requestBuilder(config, apiUrl(config, "latency-profiles")).get().build()
        json.decodeFromString<LatencyProfilesResponse>(executeForBody(request)).profiles
    }

    fun pushLatencyProfile(
        config: KaraokeServerConfig,
        profile: LatencyProfile,
    ): Result<LatencyProfile> = runCatching {
        val body = json.encodeToString(profile)
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = requestBuilder(config, apiUrl(config, "latency-profiles", profile.profileKey))
            .put(body)
            .build()
        val response = json.decodeFromString<LatencyProfileResponse>(executeForBody(request))
        response.profile ?: throw IllegalStateException("Karaoke 服务未返回延迟档案")
    }

    /** GET /api/v1/playlist?since=<ms>; returns playlist rows (deleted tombstones included). */
    suspend fun pullPlaylist(
        config: KaraokeServerConfig,
        since: Long = 0L,
    ): Result<List<KaraokePlaylistItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = apiUrl(config, "playlist").newBuilder()
                .addQueryParameter("since", since.coerceAtLeast(0L).toString())
                .build()
            val request = requestBuilder(config, url).get().build()
            val root = json.parseToJsonElement(executeForBody(request))
            val array = when (root) {
                is JsonArray -> root
                is JsonObject -> (root["items"] ?: root["playlist"] ?: root["songs"]) as? JsonArray
                else -> null
            } ?: JsonArray(emptyList())
            array.map { json.decodeFromString(KaraokePlaylistItem.serializer(), it.toString()) }
        }
    }

    /** POST /api/v1/playlist with a JSON-encoded playlist row. */
    suspend fun pushPlaylistItem(
        config: KaraokeServerConfig,
        item: KaraokePlaylistItem,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = json.encodeToString(item)
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = requestBuilder(config, apiUrl(config, "playlist")).post(body).build()
            executeForBody(request)
            Unit
        }
    }

    /** DELETE /api/v1/playlist/{songKey} (server writes a soft-delete tombstone). */
    suspend fun deletePlaylistItem(
        config: KaraokeServerConfig,
        songKey: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val request = requestBuilder(config, apiUrl(config, "playlist", songKey)).delete().build()
            executeForBody(request)
            Unit
        }
    }

    companion object {
        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .proxySelector(desktopSystemProxySelector)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .build()
    }
}
