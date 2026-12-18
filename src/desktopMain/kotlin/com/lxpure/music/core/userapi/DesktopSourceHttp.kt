package com.lxpure.music.core.userapi

import com.lxpure.music.core.musicsdk.awaitResponse as awaitExternalProbe

import kotlinx.serialization.json.*
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.MultipartBody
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
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Follow the OS proxy first, then the JVM selector; direct routes use the normal system DNS. */
private val systemFallbackProxySelector: ProxySelector? = ProxySelector.getDefault()
internal val desktopSystemProxySelector: ProxySelector = object : ProxySelector() {
    override fun select(uri: URI): List<Proxy> {
        val manual = if (uri.host.isNullOrBlank()) null else windowsManualSourceProxy(uri)
        if (manual != null) return listOf(manual)
        return systemFallbackProxySelector?.select(uri)?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)
    }
    override fun connectFailed(uri: URI, sa: SocketAddress, ioe: IOException) {
        systemFallbackProxySelector?.connectFailed(uri, sa, ioe)
    }
}

private const val ARTWORK_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
private val redirectCodes = setOf(301, 302, 303, 307, 308)

internal object DesktopSourceHttp : ScriptRequest {
    private val scriptHttp = client(35_000,8_000,30_000)
    private val mediaHttp = client(45_000,8_000,30_000, followRedirects = true)
    private val seekableHttp = client(12_000,6_000,10_000, followRedirects = true)
    private val documentHttp = client(7_500)
    private val playlistHttp = client(10_000,4_000,6_000)
    private val importHttp = client(21_000,8_000,15_000)
    private val artworkHttp = OkHttpClient.Builder()
        .callTimeout(20,TimeUnit.SECONDS)
        .connectTimeout(8,TimeUnit.SECONDS)
        .readTimeout(15,TimeUnit.SECONDS)
        .followRedirects(true).followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .proxySelector(desktopSystemProxySelector)
        .build()

    internal fun verifyOneTimeMediaOrigin(target:URI):Boolean=runCatching {
        val host=target.host.lowercase(Locale.ROOT)
        check(target.rawQuery==null && permittedSourceUri(target.toASCIIString(),setOf(host))!=null)
        if(com.sun.jna.Platform.isWindows()) {
            val selected=windowsManualSourceProxy(target) ?:
                ProxySelector.getDefault()?.select(URI("https",target.host,null,null))?.firstOrNull() ?: Proxy.NO_PROXY
            // CONNECT by name hides the target IP from this app. Never move a new,
            // one-time origin onto direct networking to get around a configured proxy.
            check(selected.type()==Proxy.Type.DIRECT)
        }
        requirePublicSourceAddresses(Dns.SYSTEM.lookup(host))
        true
    }.getOrDefault(false)

    private const val MAX_BODY = 4_000_000L
    private const val MAX_AUDIO_BYTES = 180_000_000L
    private fun client(timeout:Long,connect:Long=minOf(1_500,timeout),read:Long=minOf(4_500,timeout),
        followRedirects:Boolean=false) =
        OkHttpClient.Builder().callTimeout(timeout,TimeUnit.MILLISECONDS)
        .connectTimeout(connect,TimeUnit.MILLISECONDS)
        .readTimeout(read,TimeUnit.MILLISECONDS)
        .followRedirects(followRedirects).followSslRedirects(followRedirects)
        .retryOnConnectionFailure(false)
        .proxySelector(desktopSystemProxySelector)
        .build()

    internal fun requirePublicSourceAddresses(resolved:List<InetAddress>):List<InetAddress> {
        if(resolved.isEmpty() || resolved.any{!publicInternetAddress(it)}) throw UnknownHostException("地址不在公网")
        return resolved
    }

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

    override fun request(source:DesktopScript,url:String,options:JsonObject):JsonObject {
        validHttpUri(url) ?: error("无效的地址。")
        return requestWithTransport(source,url,options,scriptHttp)
    }

    private fun scriptHeaders(options:JsonObject):List<Pair<String,String>> {
        val headers=options["headers"] as? JsonObject ?: return emptyList()
        val result=mutableListOf<Pair<String,String>>()
        for((name,raw) in headers.entries.take(64)) {
            val value=raw.content()?.takeIf {it.length<=2_048 && it.none(Char::isISOControl)} ?: continue
            if(name.isBlank() || name.length>128) continue
            result.add(name to value)
        }
        return result
    }

    private fun scriptRequestBody(options:JsonObject,headers:List<Pair<String,String>>):RequestBody? {
        val formData=options["formData"] as? JsonObject
        if(formData!=null) return MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            formData.entries.take(64).forEach { (name,value) -> value.content()?.let { addFormDataPart(name,it) } }
        }.build().also { require(it.contentLength() <= 2_000_000L) {"脚本请求体超限"} }
        val form = options["form"] as? JsonObject
        if(form!=null) return FormBody.Builder().apply {
            form.entries.take(64).forEach { (name,value) -> value.content()?.let { add(name,it) } }
        }.build().also { require(it.contentLength() <= 2_000_000L) {"脚本请求体超限"} }
        val item = options["body"]
        if(item==null || item==JsonNull) return null
        val text = item.content() ?: item.toString()
        require(text.toByteArray().size<=2_000_000) {"脚本请求体超限"}
        val explicitType = headers.lastOrNull { it.first.equals("Content-Type", true) }?.second
            ?.let { runCatching { it.toMediaType() }.getOrNull() }
        val fallbackType = if (item is JsonObject || item is JsonArray) "application/json; charset=utf-8" else "text/plain; charset=utf-8"
        return text.toRequestBody(explicitType ?: fallbackType.toMediaType())
    }

    private fun scriptResponse(reply:Response,options:JsonObject):JsonObject {
        val mediaType=reply.body?.contentType()
        val bf = ByteArrayOutputStream()
        reply.body?.byteStream()?.use { bytes ->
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
            put("statusCode",reply.code)
            put("statusMessage",reply.message)
            put("headers",buildJsonObject {
                reply.headers.names().take(64).forEach { name ->
                    val value=reply.headers.values(name).joinToString(", ")
                    if (value.length<=8_192) put(name,value)
                }
            })
            put("binary",binary)
            put("body",desktopSourceResponseBody(bf.toByteArray(),mediaType,binary))
            put("finalUrl",reply.request.url.toString())
        }
    }

    /** Production supplies the system-proxy client. Only tests inject transport. */
    internal fun requestWithTransport(source:DesktopScript,url:String,options:JsonObject,transport:OkHttpClient):JsonObject {
        val initial = validHttpUri(url) ?: error("无效的地址")
        val method = options["method"].content()?.uppercase(Locale.ROOT) ?: "GET"
        require(method in setOf("GET","HEAD","POST","PUT","DELETE","PATCH","OPTIONS")) { "不支持的请求方式" }
        val headers=scriptHeaders(options)
        val body=scriptRequestBody(options,headers)
        val requested=(options["timeout"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            ?.coerceIn(100L,30_000L) ?: boundedDesktopScriptTimeout(options)
        val follow=(options["follow_max"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        val maxRedirects=when {follow==null -> 5; follow<=0 -> 0; else -> minOf(follow,20)}
        val hopper=transport.newBuilder().followRedirects(false).followSslRedirects(false).build()
        var current=initial
        var currentMethod=method
        var hops=0
        while(true) {
            val builder=Request.Builder().url(current.toString().toHttpUrl())
            var hasUserAgent=false
            for((name,value) in headers) {
                if(runCatching { builder.header(name,value) }.isSuccess && name.equals("User-Agent",true))
                    hasUserAgent=true
            }
            if(!hasUserAgent) builder.header("User-Agent","LX-Pure-Desktop/0.4.6")
            val payload=when {
                currentMethod in setOf("GET","HEAD") -> null
                body!=null -> body
                currentMethod in setOf("POST","PUT","PATCH") -> "".toRequestBody("text/plain; charset=utf-8".toMediaType())
                else -> null
            }
            val transfer=hopper.newCall(builder.method(currentMethod,payload).build())
            transfer.timeout().timeout(requested,TimeUnit.MILLISECONDS)
            var next:URI?=null
            val done=transfer.execute().use { reply ->
                if(reply.code in redirectCodes && hops<maxRedirects) {
                    val location=reply.header("Location")
                        ?.takeIf {it.length in 1..4096 && it.none(Char::isISOControl)}
                    val resolved=location?.let { runCatching { current.resolve(URI(it)) }.getOrNull() }
                        ?.let { validHttpUri(it.toString()) }
                    if(resolved!=null) {
                        next=resolved
                        if(reply.code==303 || (reply.code in setOf(301,302) &&
                                currentMethod!="GET" && currentMethod!="HEAD")) currentMethod="GET"
                        null
                    } else scriptResponse(reply,options)
                } else scriptResponse(reply,options)
            }
            if(done!=null) return done
            current=next ?: error("无效的跳转地址")
            hops++
        }
    }

    /** User-requested import only. The user-chosen link and every redirect use the OS proxy. */
    fun fetchUserChosenScript(address:String):DesktopScriptDownload {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(25)
        return receiveDesktopScriptLink(address) { target ->
            val request=Request.Builder().url(target.toString().toHttpUrl())
                .header("User-Agent","LXPure/1.1")
                .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                .header("Accept","text/plain, application/javascript, application/json, application/octet-stream;q=0.8")
                .get().build()
            try {
                val call=importHttp.newCall(request)
                call.timeout().deadlineNanoTime(deadline)
                call.execute().use { reply ->
                    if(reply.code in redirectCodes) return@use DesktopScriptResponse.Redirect(reply.header("Location"))
                    val body=reply.body
                    val mime=body?.contentType()?.let {it.type+"/"+it.subtype}
                    val size=body?.contentLength() ?: 0
                    val text=validateDesktopScriptDocument(reply.code,mime,size) {
                        body?.byteStream()?.use { stream -> stream.readNBytes(LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES+1) }
                        ?: byteArrayOf()
                    }
                    DesktopScriptResponse.Document(text)
                }
            } catch (_:java.io.InterruptedIOException) {
                throw DesktopScriptRouteUnavailable("读取音源超时。请检查网络后重试。")
            } catch (_:javax.net.ssl.SSLException) {
                throw DesktopScriptImportFailure("链接的 HTTPS 证书或安全连接无法验证，未导入音源。")
            } catch (_:java.net.UnknownHostException) {
                throw DesktopScriptRouteUnavailable("无法解析音源下载域名。")
            } catch (e:IOException) {
                // CONNECT failures are reported as IOExceptions by OkHttp 4; do not
                // mistake an explicit proxy refusal for an offline mirror.
                val denied=desktopProxyConnectDenial(e)
                if(denied!=null) throw DesktopScriptImportFailure(denied)
                throw DesktopScriptRouteUnavailable("无法连接音源网站或系统代理。请检查网络后重试。")
            }
        }
    }

    private fun cacheableImageMime(mime:String?):Boolean =
        mime==null || mime.startsWith("image/") || mime=="application/octet-stream"

    internal fun artworkCacheTransport(cache:okhttp3.Cache,base:OkHttpClient=artworkHttp):OkHttpClient =
        base.newBuilder().cache(cache).addNetworkInterceptor { chain ->
            val reply=chain.proceed(chain.request())
            val mime=reply.body?.contentType()?.let{(it.type+"/"+it.subtype).lowercase(Locale.ROOT)}
            val length=reply.body?.contentLength()?:-1L
            if(reply.header("Set-Cookie")!=null || reply.cacheControl.isPrivate ||
                (reply.code!=304 && (reply.code!=200 || !cacheableImageMime(mime) || length !in 1..10_000_000L)))
                reply.newBuilder().header("Cache-Control","no-store").build()
            else reply
        }.build()

    internal fun eligiblePublicArtwork(url:URI,official:Set<String>):Boolean =
        validHttpUri(url.toString())!=null

    fun readApprovedImage(address:String,approved:Set<String>,official:Set<String> = emptySet(),
        publicTransport:OkHttpClient?=null):ByteArray? = runCatching {
        val source=validHttpUri(address.trim()) ?: return@runCatching null
        val client=publicTransport ?: artworkHttp
        val request=Request.Builder().url(source.toString().toHttpUrl()).get()
            .header("User-Agent",ARTWORK_USER_AGENT)
            .header("Accept","image/webp,image/apng,image/*,*/*;q=0.8")
            .build()
        val call=client.newCall(request)
        call.timeout().deadlineNanoTime(System.nanoTime()+TimeUnit.SECONDS.toNanos(20))
        call.execute().use { reply ->
            if(reply.code!=200) return@use null
            val image=reply.body ?: return@use null
            val mime=image.contentType()?.let{(it.type+"/"+it.subtype).lowercase(Locale.ROOT)}
            if(mime!=null && !mime.startsWith("image/") && mime!="application/octet-stream") return@use null
            if(image.contentLength()>10_000_000L) return@use null
            image.byteStream().use { stream ->
                stream.readNBytes(10_000_001).takeIf { it.size in 1..10_000_000 }
            }
        }
    }.getOrNull()

    internal fun approvedArtworkRedirect(from:URI,location:String?,approved:Set<String>,official:Set<String>):URI? {
        val raw=location?.takeIf{it.length in 1..4096 && it.none(Char::isISOControl)}?:return null
        val resolved=runCatching {from.resolve(URI(raw))}.getOrNull()?:return null
        return validHttpUri(resolved.toString())
    }

    private fun readDocument(address:URI,max:Int,allowedMime:Set<String>?,transport:OkHttpClient=documentHttp):ByteArray {
        val request=Request.Builder().url(address.toString().toHttpUrl()).get().build()
        return transport.newCall(request).execute().use { reply->
            require(reply.isSuccessful && reply.code!=206)
            val body=reply.body ?: error("空文档")
            require(body.contentLength()<=max)
            if(allowedMime!=null) require(body.contentType()?.let {it.type+"/"+it.subtype} in allowedMime)
            body.byteStream().use { source->source.readNBytes(max+1).also{require(it.size in 1..max)} }
        }
    }

    /** User-initiated URL reads for a playlist: same bounded HTTPS transport, never any script. */
    fun readUserPlaylist(address:String):String {
        val target=explicitPublicDocument(address)?:error("请输入有效的公网 HTTPS 歌单地址。")
        return try {
            readDocument(target,262_144,setOf("text/plain","application/vnd.apple.mpegurl","audio/x-mpegurl",
                "application/x-mpegurl","application/octet-stream","audio/mpegurl"),playlistHttp).decodeToString(throwOnInvalidSequence=true)
        } catch (_:Exception) {error("无法读取网络歌单。请检查地址是否公开可访问、是否为 UTF-8 M3U 文件。")}
    }
    fun readUserPlaylistLyrics(target:URI):String? =
        explicitPublicDocument(target.toASCIIString())?.let {allowed ->
            runCatching {readDocument(allowed,262_144,setOf("text/plain","application/octet-stream","application/x-subrip"),playlistHttp)
                .decodeToString(throwOnInvalidSequence=true)}.getOrNull()
        }

    private fun explicitPublicDocument(value:String):URI? {
        val input=runCatching {URI(value)}.getOrNull()?:return null
        if(input.rawQuery!=null)return null
        val name=input.host?.lowercase(Locale.ROOT)?:return null
        return permittedSourceUri(value,setOf(name))
    }

    /** Explicit source test: inspect a bounded byte prefix without staging or playing audio. */
    suspend fun probeAudioCandidate(candidate:ScriptCandidate):Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val target=validHttpUri(candidate.uri.toString())?:return@withContext false
            val req=Request.Builder().url(target.toString().toHttpUrl()).get()
                .header("Range","bytes=0-511").header("Accept-Encoding","identity").build()
            try {
                seekableHttp.newCall(req).awaitExternalProbe().use { reply ->
                    if(reply.code !in setOf(200,206) || reply.header("Content-Encoding")?.lowercase() !in setOf(null,"identity"))
                        return@use false
                    if(reply.code==206 && reply.header("Content-Range")?.startsWith("bytes 0-")!=true)return@use false
                    val body=reply.body?:return@use false
                    val mime=body.contentType()?.toString().orEmpty()
                    if(mime.contains("text/") || mime.contains("json"))return@use false
                    val prefix=body.byteStream().readNBytes(512)
                    if(prefix.size<12)return@use false
                    val magic=prefix.copyOfRange(0,4).decodeToString()
                    magic=="fLaC" || magic=="OggS" || magic=="RIFF" && prefix.copyOfRange(8,12).decodeToString()=="WAVE" ||
                        magic.startsWith("ID3") ||
                        prefix.copyOfRange(4,8).decodeToString()=="ftyp" ||
                        (prefix[0].toInt() and 255)==255 && (prefix[1].toInt() and 224)==224
                }
            } catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(_:Exception){false}
        }

    suspend fun range(candidate:ScriptCandidate,cache:DesktopAudioRangeCache?=null):DesktopAudioRanges? =
        sourceRange(candidate,cache)

    private suspend fun sourceRange(candidate:ScriptCandidate,cache:DesktopAudioRangeCache?):DesktopAudioRanges? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val uri=validHttpUri(candidate.uri.toString())?:return@withContext null
            DesktopAudioRanges.probe(seekableHttp,uri.toString().toHttpUrl(),cache.takeIf{candidate.oneTimeAudioHost==null},
                candidate.source.contentId+":"+candidate.quality.lxType)
        }

    suspend fun rangeApprovedAudio(input:URI,hosts:Set<String>,cache:DesktopAudioRangeCache?=null,
        partition:String=""):DesktopAudioRanges? {
        val uri=validHttpUri(input.toString()) ?: return null
        return DesktopAudioRanges.probe(seekableHttp,uri.toString().toHttpUrl(),cache,partition)
    }

    /** Private bounded staging. Selecting another song cancels the HTTP call and any partial file. */
    suspend fun stage(candidate:ScriptCandidate,directory:Path,onBytes:((Long,Long?)->Unit)?=null):Path? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val uri=validHttpUri(candidate.uri.toString())?:return@withContext null
            val request=Request.Builder().url(uri.toString().toHttpUrl()).get().build()
            receiveAuthorizedAudio(mediaHttp.newCall(request),directory,onBytes)
        }

    suspend fun stageApprovedAudio(input:URI,hosts:Set<String>,directory:Path,onBytes:((Long,Long?)->Unit)?=null):Path? {
        val target=validHttpUri(input.toString()) ?: return null
        val request=Request.Builder().url(target.toString().toHttpUrl()).get().build()
        return receiveAuthorizedAudio(mediaHttp.newCall(request),directory,onBytes)
    }

    internal suspend fun receiveAuthorizedAudio(transfer:Call,directory:Path,onBytes:((Long,Long?)->Unit)?=null):Path? =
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
                            if(call.isCanceled() || reply.code !in setOf(200,206) ||
                                body.contentLength()>MAX_AUDIO_BYTES) return@use null
                            val mime=body.contentType()?.let { it.type+"/"+it.subtype }?.lowercase(Locale.ROOT)
                            val allowedMime=mime==null || mime.isEmpty() || mime.startsWith("audio/") ||
                                mime in setOf("application/octet-stream","application/ogg","video/mp4",
                                    "binary/octet-stream","application/flac")
                            if(!allowedMime) return@use null
                            val path=Files.createTempFile(directory,"playing-",".audio")
                            try {
                                body.byteStream().use { input ->
                                    Files.newOutputStream(path).use { out ->
                                        val buffer=ByteArray(32*1024)
                                        var total=0L
                                        var lastEmit=0L
                                        val expected=body.contentLength().takeIf{it>0L}
                                        onBytes?.invoke(0L,expected)
                                        while(true) {
                                            if(call.isCanceled()) throw IOException("Staging cancelled.")
                                            val count=input.read(buffer)
                                            if(count<0)break
                                            total+=count
                                            require(total<=MAX_AUDIO_BYTES)
                                            out.write(buffer,0,count)
                                            if(onBytes!=null) {
                                                val now=System.nanoTime()
                                                if(lastEmit==0L || now-lastEmit>=300_000_000L) {
                                                    onBytes(total,expected)
                                                    lastEmit=now
                                                }
                                            }
                                        }
                                        require(total>0 && (expected==null || total==expected))
                                        onBytes?.invoke(total,expected)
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
