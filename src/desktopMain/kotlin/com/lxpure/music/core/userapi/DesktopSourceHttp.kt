package com.lxpure.music.core.userapi

import com.lxpure.music.core.musicsdk.awaitResponse as awaitExternalProbe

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
import java.net.ProxySelector
import java.net.URI
import java.net.UnknownHostException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit

/** HTTPS only, no implicit redirects/cookies. Direct routes and approved proxy origins are checked for public DNS. */
internal object DesktopSourceHttp : ScriptRequest {
    private val scriptHttp = client(10_000,5_000,10_000)
    private val mediaHttp = client(25_000)
    private val seekableHttp = client(3_200)
    private val documentHttp = client(7_500)
    private val playlistHttp = client(10_000,4_000,6_000)
    private val importHttp = client(21_000,8_000,15_000)
    // OS proxy selection is limited to interactive source downloads and exact public GitHub file
    // routes. Arbitrary download destinations and untrusted script traffic retain pinned public DNS.
    private fun importClient(target:URI):OkHttpClient {
        if(!desktopSystemProxyImportAllowed(target)) return importHttp
        val systemProxy=windowsManualSourceProxy(target) ?:
            ProxySelector.getDefault()?.select(URI("https",target.host,null,null))?.firstOrNull()
            ?:return importHttp
        if(systemProxy.type()==Proxy.Type.DIRECT) return importHttp
        if(systemProxy.type()!=Proxy.Type.HTTP)
            throw DesktopScriptImportFailure("系统为此链接设置了不受支持的代理类型。应用未绕过系统代理。")
        // OkHttp resolves an HTTP proxy's hostname via Dns, not the origin's. Validate
        // origin addresses explicitly; the proxy endpoint itself is trusted OS configuration.
        requirePublicSourceAddresses(Dns.SYSTEM.lookup(target.host))
        return importHttp.newBuilder().proxy(systemProxy).dns(Dns.SYSTEM).build()
    }

    // Unlike script downloads this route can only be reached after the user approved this
    // exact origin for this particular script. No proxy is applied to other HTTP clients.
    private fun approvedWindowsSourceClient(base:OkHttpClient,target:URI,hosts:Set<String>):OkHttpClient {
        check(permittedSourceUri(target.toASCIIString(),hosts)!=null) {"该音源未获准访问此 HTTPS 域名。"}
        if(!com.sun.jna.Platform.isWindows()) return base
        val selected=windowsManualSourceProxy(target) ?:
            ProxySelector.getDefault()?.select(URI("https",target.host,null,null))?.firstOrNull() ?: Proxy.NO_PROXY
        if(selected.type()==Proxy.Type.DIRECT)return base
        if(selected.type()!=Proxy.Type.HTTP)throw IOException("系统代理类型不支持，音源未改用直连。")
        // Match link import: validate the public destination *before* involving the
        // OS-configured proxy. Proxy DNS is trusted only for that exact TLS authority.
        requirePublicSourceAddresses(Dns.SYSTEM.lookup(target.host))
        return base.newBuilder().proxy(selected).dns(Dns.SYSTEM).build()
    }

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

    private fun sourceAudioClient(base:OkHttpClient,target:URI,candidate:ScriptCandidate):OkHttpClient {
        if(candidate.oneTimeAudioHost==null)return approvedWindowsSourceClient(base,target,candidate.mediaHosts)
        check(target.host.equals(candidate.oneTimeAudioHost,true) && verifyOneTimeMediaOrigin(target))
        // This base keeps public-only DNS for the actual direct socket, no cookies,
        // auth, redirect, or connection retry. A media grant is never a script grant.
        return base
    }

    private const val MAX_BODY = 135_000L
    private const val MAX_AUDIO_BYTES = 180_000_000L
    private fun client(timeout:Long,connect:Long=minOf(1_500,timeout),read:Long=minOf(4_500,timeout)) =
        OkHttpClient.Builder().callTimeout(timeout,TimeUnit.MILLISECONDS)
        .connectTimeout(connect,TimeUnit.MILLISECONDS)
        .readTimeout(read,TimeUnit.MILLISECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .proxy(Proxy.NO_PROXY)
        .dns(object:Dns {
            override fun lookup(hostname:String):List<InetAddress> {
                val resolved = Dns.SYSTEM.lookup(hostname)
                return requirePublicSourceAddresses(resolved)
            }
        })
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
    private val permittedHeaders = setOf("accept","accept-language","content-type","user-agent","referer","origin",
        "authorization","cookie","x-api-key","x-requested-with")
    override fun request(source:DesktopScript,url:String,options:JsonObject):JsonObject {
        val target=permittedSourceUri(url,source.hosts)?:error("该音源未获准访问此 HTTPS 域名。")
        return requestWithTransport(source,url,options,approvedWindowsSourceClient(scriptHttp,target,source.hosts))
    }

    /** Production always supplies the HTTPS/public-DNS client. Only tests inject transport. */
    internal fun requestWithTransport(source:DesktopScript,url:String,options:JsonObject,transport:OkHttpClient):JsonObject {
        val target = permittedSourceUri(url, source.hosts) ?: error("未授权的地址")
        val method = options["method"].content()?.uppercase(Locale.ROOT) ?: "GET"
        require(method in setOf("GET","HEAD","POST")) { "不支持的请求方式" }
        val request=Request.Builder().url(target.toString().toHttpUrl())
            .header("User-Agent","LX-Pure-Desktop/0.4.6")
        val headers=options["headers"] as? JsonObject
        for((name,raw) in headers.orEmpty().entries.take(18)) {
            val value=raw.content()?.takeIf {it.length<=2_048 && it.none(Char::isISOControl)}?:continue
            val key=name.lowercase(Locale.ROOT)
            if(key=="user-agent")continue // A script cannot turn desktop into a privileged mobile client.
            if(key=="x-client") {
                // Origin has already been approved for this specific script. Keep the
                // unmodified public metadata that its own LX preload actually yields.
                // Never forward a mobile identity, secret, or caller-supplied header to another path/origin.
                if(method=="GET" && target.host.equals("yy.kxwa.top",true) && target.rawPath=="/lx/api/token.php" &&
                    value.matches(Regex("""XingHaiMusicSource/v[0-9]{1,3}(\.[0-9]{1,3}){2} \(unknown\)"""))) {
                    request.header("X-Client",value)
                }
                continue
            }
            if(key in permittedHeaders || (key=="x-token" && options["verifiedSourceToken"].content()=="true"))
                request.header(name,value)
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
        val transfer=transport.newCall(request.method(method,if(method=="POST") body else null).build())
        val requested=(options["timeout"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            ?.coerceIn(100L,10_000L) ?: boundedDesktopScriptTimeout(options)
        transfer.timeout().timeout(requested,TimeUnit.MILLISECONDS)
        transfer.execute().use { res ->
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
                put("body",desktopSourceResponseBody(bf.toByteArray(),res.body?.contentType(),binary))
                put("finalUrl",res.request.url.toString())
            }
        }
    }

    /** User-requested import only. Separate HTTP requests revalidate DNS at every HTTPS hop. */
    fun fetchUserChosenScript(address:String):DesktopScriptDownload {
        val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(25)
        return receiveDesktopScriptLink(address) { target ->
            val request=Request.Builder().url(target.toString().toHttpUrl())
                .header("User-Agent","LXPure/1.1")
                .cacheControl(okhttp3.CacheControl.FORCE_NETWORK)
                .header("Accept","text/plain, application/javascript, application/json, application/octet-stream;q=0.8")
                .get().build()
            try {
                val transport=importClient(target)
                val usingProxy=transport.proxy?.type()==Proxy.Type.HTTP
                val call=transport.newCall(request)
                call.timeout().deadlineNanoTime(deadline)
                call.execute().use { reply ->
                    if(reply.code in setOf(301,302,303,307,308)) return@use DesktopScriptResponse.Redirect(reply.header("Location"),usingProxy)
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
                throw DesktopScriptRouteUnavailable("无法解析音源下载域名，或地址不是公网。")
            } catch (e:IOException) {
                // CONNECT failures are reported as IOExceptions by OkHttp 4; do not
                // mistake an explicit proxy refusal for an offline mirror.
                val denied=desktopProxyConnectDenial(e)
                if(denied!=null) throw DesktopScriptImportFailure(denied)
                throw DesktopScriptRouteUnavailable("无法连接音源网站或系统代理。请检查网络后重试。")
            }
        }
    }
    internal fun artworkCacheTransport(cache:okhttp3.Cache,base:OkHttpClient=documentHttp):OkHttpClient =
        base.newBuilder().cache(cache).addNetworkInterceptor { chain ->
            val reply=chain.proceed(chain.request())
            val mime=reply.body?.contentType()?.let{it.type+"/"+it.subtype}
            val length=reply.body?.contentLength()?:-1L
            if(reply.header("Set-Cookie")!=null || reply.cacheControl.isPrivate ||
                (reply.code!=304 && (mime !in imageMimes || length !in 1..2_000_000L || reply.code!=200)))
                reply.newBuilder().header("Cache-Control","no-store").build()
            else reply
        }.build()

    private val imageMimes=setOf("image/png","image/jpeg","image/webp","image/gif")
    internal fun eligiblePublicArtwork(url:URI,official:Set<String>):Boolean =
        url.scheme.equals("https",true) && url.port in setOf(-1,443) &&
            url.host?.lowercase(Locale.ROOT) in official && url.rawQuery==null &&
            url.rawUserInfo==null && url.rawFragment==null

    fun readApprovedImage(address:String,approved:Set<String>,official:Set<String> = emptySet(),
        publicTransport:OkHttpClient?=null):ByteArray? {
        return runCatching {
            var url=permittedSourceUri(address,approved)?:return null
            val seen=mutableSetOf<URI>()
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10)
            repeat(4) {
                check(seen.add(url))
                val base=publicTransport?.takeIf { eligiblePublicArtwork(url,official) }?:documentHttp
                // The app already validated this exact cover host; honor the OS proxy just
                // as approved source audio does. Each redirect is independently validated.
                val client=approvedWindowsSourceClient(base,url,approved)
                val req=Request.Builder().url(url.toASCIIString().toHttpUrl()).get().build()
                val call=client.newCall(req)
                call.timeout().deadlineNanoTime(deadline)
                val next=call.execute().use { reply->
                    if(reply.code in setOf(301,302,303,307,308)) {
                        approvedArtworkRedirect(url,reply.header("Location"),approved,official)
                            ?:error("不安全的封面跳转")
                    } else {
                        require(reply.code==200)
                        val image=reply.body?:error("空封面")
                        require(image.contentLength()<=2_000_000L &&
                            image.contentType()?.let{it.type+"/"+it.subtype} in imageMimes)
                        return image.byteStream().use { it.readNBytes(2_000_001).also { body->
                            require(body.size in 1..2_000_000)
                        } }
                    }
                }
                url=next
            }
            error("封面跳转超限")
        }.getOrNull()
    }

    internal fun approvedArtworkRedirect(from:URI,location:String?,approved:Set<String>,official:Set<String>):URI? {
        val raw=location?.takeIf{it.length in 1..2048 && it.none(Char::isISOControl)}?:return null
        val resolved=runCatching {from.resolve(URI(raw))}.getOrNull()?:return null
        val safe=permittedSourceUri(resolved.toASCIIString(),approved)?:return null
        return safe.takeIf { from.host.equals(it.host,true) ||
            (from.host.lowercase(Locale.ROOT) in official && it.host.lowercase(Locale.ROOT) in official &&
                from.rawQuery==null && it.rawQuery==null) }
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
            val target=permittedSourceUri(candidate.uri.toASCIIString(),candidate.mediaHosts)?:return@withContext false
            val req=Request.Builder().url(target.toString().toHttpUrl()).get()
                .header("Range","bytes=0-511").header("Accept-Encoding","identity").build()
            try {
                sourceAudioClient(seekableHttp,target,candidate).newCall(req).awaitExternalProbe().use { reply ->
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
            val uri=permittedSourceUri(candidate.uri.toASCIIString(),candidate.mediaHosts)?:return@withContext null
            val client=try {sourceAudioClient(seekableHttp,uri,candidate)}
                catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){return@withContext null}
            DesktopAudioRanges.probe(client,uri.toString().toHttpUrl(),cache.takeIf{candidate.oneTimeAudioHost==null},
                candidate.source.contentId+":"+candidate.quality.lxType)
        }

    suspend fun rangeApprovedAudio(input:URI,hosts:Set<String>,cache:DesktopAudioRangeCache?=null,
        partition:String=""):DesktopAudioRanges? {
        val uri=permittedSourceUri(input.toASCIIString(),hosts) ?: return null
        return DesktopAudioRanges.probe(seekableHttp,uri.toString().toHttpUrl(),cache,partition)
    }

    /** Private bounded staging. Selecting another song cancels the HTTP call and any partial file. */
    suspend fun stage(candidate:ScriptCandidate,directory:Path,onBytes:((Long,Long?)->Unit)?=null):Path? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val uri=permittedSourceUri(candidate.uri.toASCIIString(),candidate.mediaHosts)?:return@withContext null
            val client=try {sourceAudioClient(mediaHttp,uri,candidate)}
                catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(_:Exception){return@withContext null}
            val request=Request.Builder().url(uri.toString().toHttpUrl()).get().build()
            receiveAuthorizedAudio(client.newCall(request),directory,onBytes)
        }

    suspend fun stageApprovedAudio(input:URI,hosts:Set<String>,directory:Path,onBytes:((Long,Long?)->Unit)?=null):Path? {
        val target=permittedSourceUri(input.toASCIIString(),hosts) ?: return null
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
