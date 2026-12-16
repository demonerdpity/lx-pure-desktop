package com.lxpure.music.core.userapi

import kotlinx.serialization.json.*
import okhttp3.Dns
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Only HTTPS, no implicit proxy/redirect/cookies, and every address returned by DNS must be public. */
internal object DesktopSourceHttp : ScriptRequest {
    private val scriptHttp = client(1_800)
    private val mediaHttp = client(25_000)
    private val seekableHttp = client(3_200)
    private val documentHttp = client(7_500)
    private const val MAX_BODY = 135_000L
    private const val MAX_AUDIO_BYTES = 180_000_000L
    private fun client(timeout: Long) = OkHttpClient.Builder().callTimeout(timeout, TimeUnit.MILLISECONDS)
        .connectTimeout(minOf(1_500,timeout),TimeUnit.MILLISECONDS)
        .readTimeout(minOf(4_500,timeout),TimeUnit.MILLISECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .proxy(Proxy.NO_PROXY)
        .dns(object:Dns {
            override fun lookup(hostname:String):List<InetAddress> {
                val resolved = Dns.SYSTEM.lookup(hostname)
                if (resolved.isEmpty() || resolved.any { !publicInternetAddress(it) }) throw UnknownHostException("地址不在公网")
                return resolved
            }
        })
        .build()

    internal fun publicInternetAddress(value: InetAddress): Boolean {
        if (value.isAnyLocalAddress || value.isLoopbackAddress || value.isLinkLocalAddress ||
            value.isSiteLocalAddress || value.isMulticastAddress) return false
        val address = value.address.map { b -> b.toInt() and 255 }
        if (address.size == 4) {
            val (a,b,c) = address
            return a in 1..223 && a !in listOf(10,127) &&
                !(a==100 && b in 64..127) && !(a==169 && b==254) && !(a==172 && b in 16..31) &&
                !(a==192 && b in listOf(0,168)) && !(a==198 && b in listOf(18,19)) &&
                !(a==198 && b==51 && c==100) && !(a==203 && b==0 && c==113)
        }
        if (address.size==16) return address[0] in 0x20..0x3f &&
            !(address[0]==0x20 && address[1]==0x02) &&
            !(address[0]==0x20 && address[1]==0x01 && address[2]==0 && address[3]==0) &&
            !(address[0]==0x20 && address[1]==0x01 && address[2]==0x0d && address[3]==0xb8)
        return false
    }

    private fun JsonElement?.content() = (this as? JsonPrimitive)?.contentOrNull
    private val permittedHeaders = setOf("accept","accept-language","content-type","user-agent","referer","origin",
        "authorization","cookie","x-api-key","x-requested-with")
    override fun request(source: DesktopScript, url: String, options: JsonObject): JsonObject {
        val target = permittedSourceUri(url, source.hosts) ?: error("未授权的地址")
        val method = options["method"].content()?.uppercase(Locale.ROOT) ?: "GET"
        require(method in setOf("GET","HEAD","POST")) { "不支持的请求方式" }
        val request = Request.Builder().url(target.toString().toHttpUrl())
        val headers = options["headers"] as? JsonObject
        for ((name,raw) in headers.orEmpty().entries.take(18)) {
            val value = raw.content()?.takeIf { it.length<=2_048 } ?: continue
            if (name.lowercase(Locale.ROOT) in permittedHeaders) request.header(name,value)
        }
        val form = options["form"] as? JsonObject
        val body = when {
            form!=null -> okhttp3.FormBody.Builder().apply {
                form.entries.take(64).forEach { (name,value) -> value.content()?.let { add(name,it) } }
            }.build().also { require(it.contentLength() <= 65_536L) }
            else -> {
                val item = options["body"]
                val text = if(item==null || item==JsonNull) "" else item.content() ?: item.toString()
                require(text.toByteArray().size<=65_536)
                val type = if (item is JsonObject || item is JsonArray) "application/json; charset=utf-8" else "text/plain; charset=utf-8"
                text.toRequestBody(type.toMediaType())
            }
        }
        scriptHttp.newCall(request.method(method, if(method=="POST") body else null).build()).execute().use { res ->
            val bf = ByteArrayOutputStream()
            res.body?.byteStream()?.use { bytes ->
                val buffer=ByteArray(8192)
                while (true) {
                    val count=bytes.read(buffer)
                    if(count<0) break
                    require(bf.size().toLong()+count<=MAX_BODY) {"脚本响应超限"}
                    bf.write(buffer,0,count)
                }
            }
            val binary = options["binary"].content()=="true"
            return buildJsonObject {
                put("statusCode",res.code)
                put("statusMessage",res.message)
                put("headers",buildJsonObject {
                    res.headers.names().take(30).forEach { name ->
                        if (!name.equals("Set-Cookie",ignoreCase=true)) res.header(name)?.takeIf { it.length <= 1024 }?.let { put(name,it) }
                    }
                })
                put("binary",binary)
                put("body", if (binary) Base64.getEncoder().encodeToString(bf.toByteArray()) else bf.toString(Charsets.UTF_8))
                put("finalUrl",target.toString())
            }
        }
    }

    /** Called only by an explicit URL-import dialog; never runs the downloaded script. */
    fun readUserChosenScript(address:String):String {
        val parsed=runCatching { URI(address.trim()) }.getOrNull() ?: error("请输入有效的 HTTPS 脚本链接。")
        val host=parsed.host?.lowercase(Locale.ROOT) ?: error("请输入有效的 HTTPS 脚本链接。")
        val target=permittedSourceUri(parsed.toString(),setOf(host)) ?: error("只支持 HTTPS 公网链接，不允许用户名、IP 或其他端口。")
        return try {
            readDocument(target,LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES, null).decodeToString(throwOnInvalidSequence=true)
        } catch (_:Exception) { error("无法读取脚本。请检查链接、网络或尝试从本地文件导入。") }
    }
    fun readApprovedImage(address:String,approved:Set<String>):ByteArray? =
        permittedSourceUri(address,approved)?.let { url ->
            runCatching { readDocument(url,2_000_000,setOf("image/png","image/jpeg","image/webp","image/gif")) }.getOrNull()
        }

    private fun readDocument(address:URI, max:Int, allowedMime:Set<String>?):ByteArray {
        val request=Request.Builder().url(address.toString().toHttpUrl()).get().build()
        return documentHttp.newCall(request).execute().use { reply->
            require(reply.isSuccessful && reply.code!=206)
            val body=reply.body ?: error("空文档")
            require(body.contentLength()<=max)
            if(allowedMime!=null) require(body.contentType()?.let {it.type+"/"+it.subtype} in allowedMime)
            body.byteStream().use { source->source.readNBytes(max+1).also{require(it.size in 1..max)} }
        }
    }

    suspend fun range(candidate:ScriptCandidate):DesktopAudioRanges? {
        val uri=permittedSourceUri(candidate.uri.toString(),candidate.source.hosts) ?: return null
        return DesktopAudioRanges.probe(seekableHttp,uri.toString().toHttpUrl())
    }

    /** Private bounded staging. Selecting another song cancels the HTTP call and any partial file. */
    suspend fun stage(candidate: ScriptCandidate, directory: Path): Path? {
        val target = permittedSourceUri(candidate.uri.toString(), candidate.source.hosts) ?: return null
        val request = Request.Builder().url(target.toString().toHttpUrl()).get().build()
        return receiveAuthorizedAudio(mediaHttp.newCall(request),directory)
    }

    internal suspend fun receiveAuthorizedAudio(transfer:Call,directory:Path):Path? =
        suspendCancellableCoroutine { waiting ->
            waiting.invokeOnCancellation { transfer.cancel() }
            transfer.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException) {
                    if(waiting.isActive)waiting.resume(null)
                }
                override fun onResponse(call:Call,response:Response) {
                    val staged=runCatching {
                        response.use { reply ->
                            val body=reply.body ?: return@use null
                            if(call.isCanceled() || !reply.isSuccessful || reply.code==206 ||
                                body.contentLength()>MAX_AUDIO_BYTES) return@use null
                            val mime=body.contentType()?.let { it.type+"/"+it.subtype }?.lowercase(Locale.ROOT)
                            if(mime!=null && !mime.startsWith("audio/") && mime!="application/octet-stream" && mime!="application/flac")
                                return@use null
                            val path=Files.createTempFile(directory,"playing-",".audio")
                            try {
                                body.byteStream().use { input ->
                                    Files.newOutputStream(path).use { out ->
                                        val buffer=ByteArray(32*1024)
                                        var total=0L
                                        while(true) {
                                            if(call.isCanceled()) throw IOException("Staging cancelled.")
                                            val count=input.read(buffer)
                                            if(count<0)break
                                            total+=count
                                            require(total<=MAX_AUDIO_BYTES)
                                            out.write(buffer,0,count)
                                        }
                                        require(total>0)
                                    }
                                }
                                path
                            } catch(error:Throwable) { Files.deleteIfExists(path);throw error }
                        }
                    }.getOrNull()
                    waiting.resume(staged) { _, abandoned, _ ->
                        abandoned?.let { file->runCatching { Files.deleteIfExists(file) } }
                    }
                }
            })
        }
}
