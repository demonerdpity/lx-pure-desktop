package com.lxpure.music.core.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.spec.MGF1ParameterSpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

internal const val LX_HELLO = "Hello~::^-^::~v4~"
private const val AUTH_PREFIX = "lx-music auth::"
private const val DEVICE_LABEL = "轻雪音乐 Desktop"
private const val ID_PREFIX = "OjppZDo6"
private const val MAX_MESSAGE_BYTES = 16 * 1024 * 1024
private const val MAX_HTTP_BYTES = 32 * 1024
internal val emptyLxSnapshot = buildJsonObject {
    put("defaultList", JsonArray(emptyList()))
    put("loveList", JsonArray(emptyList()))
    put("userList", JsonArray(emptyList()))
}

internal fun JsonObject.string(name: String): String? =
    (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal class LxSyncException(message: String, cause: Throwable? = null) : IOException(message,cause)

internal data class LxSyncDevice(
    val address: String,
    val serverId: String,
    val clientId: String,
    val secret: String,
    val serverName: String
) {
    override fun toString(): String = "LxSyncDevice"
}

internal class LxSyncClient(
    private val allowInsecureLoopbackForTests: Boolean = false,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .proxySelector(com.lxpure.music.core.userapi.desktopSystemProxySelector)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
) {
    private val opening=Mutex()
    private val connections=ConcurrentHashMap<String,LxSyncConnection>()

    fun normalizeAddress(raw: String): HttpUrl {
        val link = raw.trim().toHttpUrlOrNull() ?: throw LxSyncException("请输入完整的 HTTPS 地址。")
        val loopback = link.host in setOf("127.0.0.1", "::1", "localhost", "10.0.2.2")
        if (!link.isHttps && !(allowInsecureLoopbackForTests && loopback)) {
            throw LxSyncException("洛雪同步必须通过 HTTPS 连接。")
        }
        if (link.username.isNotEmpty() || link.password.isNotEmpty() || link.query != null || link.fragment != null) {
            throw LxSyncException("服务地址不要包含用户名、密码、查询参数或片段。")
        }
        // Remove only empty trailing segments; preserve reverse-proxy subpaths.
        return link.newBuilder().apply {
            for (i in link.pathSegments.lastIndex downTo 1) {
                if (link.pathSegments[i].isNotEmpty()) break
                removePathSegment(i)
            }
        }.build()
    }

    suspend fun pair(rawAddress: String, code: String, existing: LxSyncDevice? = null): LxSyncDevice =
        withContext(Dispatchers.IO) {
            val url = normalizeAddress(rawAddress)
            if (request(url.route("hello")) != LX_HELLO) {
                throw LxSyncException("此地址没有返回支持的洛雪同步协议。")
            }
            val serverId = request(url.route("id")).takeIf { it.startsWith(ID_PREFIX) }
                ?.removePrefix(ID_PREFIX)?.takeIf { it.isNotBlank() && it.length <= 256 }
                ?: throw LxSyncException("无法确认洛雪同步服务器身份。")
            if (existing != null && existing.serverId == serverId && existing.address == url.toString() && code.isEmpty()) {
                val reply = request(url.route("ah"), "i" to existing.clientId,
                    "m" to aesEncrypt(AUTH_PREFIX + DEVICE_LABEL, existing.secret))
                if (aesDecrypt(reply, existing.secret) != LX_HELLO) {
                    throw LxSyncException("已配对设备无法验证，请重新配对。")
                }
                return@withContext existing
            }
            if (code.isEmpty()) throw LxSyncException("请输入洛雪同步连接码。")
            if (code.length > 1024) throw LxSyncException("连接码过长。")

            val codeKey = Base64.getEncoder().encodeToString(md5(code).take(16).toByteArray(Charsets.US_ASCII))
            val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            val publicKey = Base64.getEncoder().encodeToString(keys.public.encoded)
            val device = listOf(AUTH_PREFIX, publicKey, DEVICE_LABEL).joinToString("\n")
            val response = request(url.route("ah"), "m" to aesEncrypt(device, codeKey))
            val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
            cipher.init(Cipher.DECRYPT_MODE, keys.private,
                OAEPParameterSpec("SHA-1", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
            val info = try {
                requireObject(Json.parseToJsonElement(cipher.doFinal(Base64.getDecoder().decode(response)).toString(Charsets.UTF_8)))
            } catch (_: Exception) {
                throw LxSyncException("配对响应无效。")
            }
            val id = info.string("clientId")?.takeIf { it.isNotBlank() && it.length <= 256 }
                ?: throw LxSyncException("配对响应缺少设备 ID。")
            val key = info.string("key") ?: throw LxSyncException("配对响应缺少设备密钥。")
            if (runCatching { Base64.getDecoder().decode(key).size }.getOrDefault(0) != 16) {
                throw LxSyncException("配对响应中的设备密钥无效。")
            }
            LxSyncDevice(url.toString(), serverId, id, key, info.string("serverName").orEmpty().take(140))
        }

    suspend fun open(device: LxSyncDevice, liveUpdates: Boolean = false): LxSyncConnection {
        val url = normalizeAddress(device.address).route("socket").newBuilder()
            .addQueryParameter("i", device.clientId)
            .addQueryParameter("t", aesEncrypt("lx-music connect", device.secret))
            .build()
        val cacheKey=device.address+"::"+device.clientId
        val connection = opening.withLock {
            connections[cacheKey]?.let { previous ->
                if (!previous.isEnding) throw LxSyncException("本机同步连接仍在使用，请先断开。")
                previous.waitForTransport()
            }
            val next=LxSyncConnection(liveUpdates) { closed -> connections.remove(cacheKey,closed) }
            connections[cacheKey]=next
            try { next.socket=http.newWebSocket(Request.Builder().url(url).build(),next) }
            catch(error:Exception) {connections.remove(cacheKey,next);throw error}
            next
        }
        try {
            withTimeout(35_000) { connection.ready.await() }
            return connection
        } catch (error: Throwable) {
            connection.close()
            throw error
        }
    }

    private fun request(url: HttpUrl, vararg headers: Pair<String, String>): String {
        val request = Request.Builder().url(url).apply { headers.forEach { (name, value) -> header(name, value) } }.build()
        return http.newCall(request).execute().use { reply ->
            when (reply.code) {
                401 -> throw LxSyncException("验证失败，请检查连接码或重新配对。")
                403 -> throw LxSyncException("服务器暂时拒绝连接，请稍后重试。")
                404 -> throw LxSyncException("同步地址不存在，请检查反代路径。")
            }
            if (!reply.isSuccessful) throw LxSyncException("同步服务 HTTP ${reply.code}。")
            val source = reply.body?.source() ?: throw LxSyncException("同步服务没有返回内容。")
            if (source.request((MAX_HTTP_BYTES + 1).toLong())) throw LxSyncException("同步服务响应过大。")
            source.readUtf8()
        }
    }
}

internal class LxIncomingDelta(
    val action: JsonObject,
    private val acknowledge: () -> Unit,
) {
    fun complete() = acknowledge()
}

internal class LxSyncConnection(
    private val liveUpdates: Boolean = false,
    private val afterTransportClose:(LxSyncConnection)->Unit = {}
) : WebSocketListener(), AutoCloseable {
    @Volatile lateinit var socket: WebSocket
    internal val ready = CompletableDeferred<Unit>()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val events = Channel<LxIncomingDelta>(32)
    val incoming: ReceiveChannel<LxIncomingDelta> get() = events
    private val changed = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private val transportClosed=CompletableDeferred<Unit>()
    internal val isEnding get()=ended.get()
    internal suspend fun waitForTransport() {
        if(withTimeoutOrNull(2300L) { transportClosed.await();true }!=true && ::socket.isInitialized) {
            socket.cancel()
            withTimeoutOrNull(400L) { transportClosed.await() }
        }
    }
    private fun markClosed() {
        transportClosed.complete(Unit)
        afterTransportClose(this)
    }
    private var featureAccepted = false
    private var listFinished = false
    @Volatile var snapshot: JsonObject = emptyLxSnapshot
        private set

    val needsRefresh: Boolean get() = changed.get() || ended.get()

    override fun onMessage(webSocket: WebSocket, text: String) {
        if (ended.get()) return
        // v2.1.2 also emits a text heartbeat for previously registered mobile devices.
        // OkHttp already answers real WebSocket PING control frames; no text reply is expected.
        if(text=="ping") return
        try {
            val request = requireObject(Json.parseToJsonElement(decodeLxFrame(text)))
            val name = request.string("name")?.takeIf { it.length <= 256 } ?: return
            val path = request["path"] as? JsonArray
            if (path.isNullOrEmpty()) {
                val reply = pending.remove(name) ?: return
                if (request["error"] == null || request["error"] == JsonNull) reply.complete(Unit)
                else reply.completeExceptionally(LxSyncException("服务器没有确认本次修改。"))
                return
            }
            if (path.size != 1) {
                webSocket.send(encodeLxFrame(failure(name)))
                return
            }
            val operation = (path.single() as? JsonPrimitive)?.contentOrNull
            val input = request["data"] as? JsonArray
            val result: JsonElement = when (operation) {
                "getEnabledFeatures" -> {
                    val kind = (input?.getOrNull(0) as? JsonPrimitive)?.contentOrNull
                    val versions = input?.getOrNull(1) as? JsonObject
                    featureAccepted = kind == "server" && (versions?.get("list") as? JsonPrimitive)?.intOrNull == 1
                    buildJsonObject {
                        if (featureAccepted) put("list", buildJsonObject { put("skipSnapshot", true) })
                    }
                }
                // Always present an empty client on handshake: the official server then sends
                // its data without changing song lists. Never answer with local library data.
                "list_sync_get_list_data" -> emptyLxSnapshot
                "list_sync_get_md5" -> JsonPrimitive(md5(emptyLxSnapshot.toString()))
                "list_sync_get_sync_mode" -> JsonPrimitive("cancel")
                "list_sync_set_list_data" -> {
                    snapshot = requireObject(input?.firstOrNull())
                    JsonNull
                }
                "list_sync_finished" -> {
                    listFinished = true
                    JsonNull
                }
                "onListSyncAction" -> {
                    if (liveUpdates) {
                        val delta = requireObject(input?.firstOrNull())
                        val message = LxIncomingDelta(delta) {
                            if (!webSocket.send(encodeLxFrame(success(name, JsonNull)))) {
                                throw LxSyncException("无法确认收到的歌单变化。")
                            }
                        }
                        if (events.trySend(message).isFailure) throw LxSyncException("同步更新队列已满，需要重新连接。")
                        // Acknowledge after the consumer has applied this action in Room.
                        return
                    }
                    changed.set(true)
                    JsonNull
                }
                "finished" -> JsonNull
                else -> {
                    webSocket.send(encodeLxFrame(failure(name)))
                    return
                }
            }
            if (!webSocket.send(encodeLxFrame(success(name, result)))) throw LxSyncException("同步连接已关闭。")
            if (operation == "finished") {
                if (featureAccepted && listFinished) ready.complete(Unit)
                else ready.completeExceptionally(LxSyncException("服务器没有完成歌单协议协商。"))
            }
        } catch (failure: Exception) {
            end(if(failure is LxSyncException) failure.message ?: "同步连接已关闭。"
                else "无法解析洛雪同步数据，请确认服务器版本。",failure)
            webSocket.cancel()
        }
    }

    suspend fun addOnly(listId: String, tracks: JsonArray) {
        if (!ready.isCompleted || needsRefresh) throw LxSyncException("歌单可能已更新，请重新预览。")
        if (tracks.isEmpty()) return
        require(tracks.size <= 200)
        sendDelta(lxTrackAdd(listId, tracks.map(::requireObject), prepend = false))
    }

    suspend fun sendDelta(action: JsonObject) {
        if (!ready.isCompleted || ended.get()) throw LxSyncException("同步连接已断开。")
        val name = "onListSyncAction__" + UUID.randomUUID()
        val ack = CompletableDeferred<Unit>()
        pending[name] = ack
        val body = buildJsonObject {
            put("name", name)
            put("path", JsonArray(listOf(JsonPrimitive("onListSyncAction"))))
            put("data", JsonArray(listOf(action)))
        }
        try {
            if (!socket.send(encodeLxFrame(body))) throw LxSyncException("同步连接已断开。")
            withTimeout(18_000) { ack.await() }
        } finally {
            pending.remove(name)
        }
    }

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        end(if (response == null) "无法建立同步连接，请检查网络与 HTTPS 证书。" else "WebSocket 连接失败（HTTP ${response.code}）。",t)
        markClosed()
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        end("同步连接已关闭（${code}）。")
        webSocket.close(1000, null)
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
        end("同步连接已关闭。")
        markClosed()
    }

    private fun end(message: String,cause:Throwable?=null) {
        if (!ended.compareAndSet(false, true)) return
        val error = LxSyncException(message,cause)
        ready.completeExceptionally(error)
        pending.values.forEach { it.completeExceptionally(error) }
        pending.clear()
        events.close(error)
    }

    override fun close() {
        end("同步连接已关闭。")
        if (::socket.isInitialized && !socket.close(1000, null)) socket.cancel()
    }

    private fun success(name: String, value: JsonElement) = buildJsonObject {
        put("name", name); put("error", JsonNull); put("data", value)
    }

    private fun failure(name: String) = buildJsonObject {
        put("name", name)
        put("error", "Unsupported LX playlist operation")
    }
}

private fun HttpUrl.route(segment: String): HttpUrl = newBuilder().addPathSegment(segment).build()
private fun requireObject(input: JsonElement?): JsonObject =
    input as? JsonObject ?: throw LxSyncException("同步服务返回的数据格式不正确。")

private fun md5(value: String) = MessageDigest.getInstance("MD5").digest(value.toByteArray(Charsets.UTF_8))
    .joinToString("") { it.toUByte().toString(16).padStart(2, '0') }

private fun aesEncrypt(value: String, key: String): String = Base64.getEncoder().encodeToString(
    aes(Cipher.ENCRYPT_MODE, key).doFinal(value.toByteArray(Charsets.UTF_8))
)

private fun aesDecrypt(value: String, key: String): String =
    aes(Cipher.DECRYPT_MODE, key).doFinal(Base64.getDecoder().decode(value)).toString(Charsets.UTF_8)

private fun aes(mode: Int, key: String): Cipher = Cipher.getInstance("AES/ECB/PKCS5Padding").apply {
    // The official protocol defines this primitive for pairing only; TLS is still required.
    init(mode, SecretKeySpec(Base64.getDecoder().decode(key), "AES"))
}

internal fun encodeLxFrame(data: JsonObject): String {
    val json = data.toString()
    val bytes = json.toByteArray(Charsets.UTF_8)
    if (bytes.size > MAX_MESSAGE_BYTES) throw LxSyncException("歌单数据过大。")
    if (json.length <= 1024) return json
    return "cg_" + Base64.getEncoder().encodeToString(ByteArrayOutputStream().use { output ->
        GZIPOutputStream(output).use { it.write(bytes) }
        output.toByteArray()
    })
}

internal fun decodeLxFrame(message: String): String {
    if (message.length > MAX_MESSAGE_BYTES) throw LxSyncException("歌单数据过大。")
    if (!message.startsWith("cg_")) {
        if (message.toByteArray(Charsets.UTF_8).size > MAX_MESSAGE_BYTES) throw LxSyncException("歌单数据过大。")
        return message
    }
    return GZIPInputStream(ByteArrayInputStream(Base64.getDecoder().decode(message.substring(3)))).use { input ->
        val target = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (true) {
            val count = input.read(chunk)
            if (count < 0) break
            if (target.size() + count > MAX_MESSAGE_BYTES) throw LxSyncException("解压后的歌单数据过大。")
            target.write(chunk, 0, count)
        }
        target.toString(Charsets.UTF_8.name())
    }
}
