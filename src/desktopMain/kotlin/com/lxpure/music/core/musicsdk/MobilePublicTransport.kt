package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.userapi.DesktopSourceHttp
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class PublicCatalogueRefused(val status:Int):IllegalStateException("公开目录拒绝请求（HTTP $status）。")
internal enum class PublicReadResult { HTTP, BODY_RULE, UTF8, TIMEOUT, DNS, TLS, NETWORK, READ }
internal data class PublicReadObservation(val result:PublicReadResult,val httpStatus:Int?=null)

/** No login, client impersonation, cookies, signature cloning or retry after a refusal. */
internal class MobilePublicTransport(private val fixture:(suspend(String,String?)->String?)?=null) {
    private data class HostGate(val mutex:Mutex=Mutex(),var lastCall:Long=0L)
    private val gates=ConcurrentHashMap<String,HostGate>()
    // Only an explicit caller may collect transient, non-content status. Regular listening is not logged.
    internal var readObserver:((PublicReadObservation)->Unit)?=null
    private fun observed(result:PublicReadResult,status:Int?=null) {
        readObserver?.invoke(PublicReadObservation(result,status))
    }
    suspend fun read(url:String,body:String?=null,stopOnRefusal:Boolean=false):String? {
        val endpoint=url.toHttpUrlOrNull()?:return null
        if(!endpoint.isHttps || endpoint.port!=443 || endpoint.username.isNotEmpty() ||
            endpoint.password.isNotEmpty() || endpoint.fragment!=null || url.length>2048 || (body?.length?:0)>8192)return null
        val valid=when(endpoint.host) {
            "u.y.qq.com" -> endpoint.encodedPath=="/cgi-bin/musicu.fcg" && endpoint.query==null && body!=null
            "c.y.qq.com" -> endpoint.encodedPath=="/soso/fcgi-bin/client_search_cp" && body==null &&
                endpoint.queryParameterNames==setOf("w","format","p","n")
            "music.163.com" -> body==null && when(endpoint.encodedPath) {
                "/api/song/lyric" -> endpoint.queryParameterNames==setOf("id","lv","kv","tv")
                "/api/search/get" -> endpoint.queryParameterNames==setOf("s","type","limit","offset","total")
                "/api/playlist/list" -> endpoint.queryParameterNames==setOf("cat","order","limit","offset","total")
                "/api/playlist/detail" -> endpoint.queryParameterNames==setOf("id")
                else -> false
            }
            "beta-luna.douyin.com" -> when(endpoint.encodedPath) {
                "/luna/discover/mix" -> body!=null && endpoint.query==null
                "/luna/h5/seo_track" -> body==null && endpoint.queryParameterNames==setOf("track_id","device_platform")
                else -> false
            }
            "www.kuwo.cn" -> endpoint.encodedPath=="/openapi/v1/www/lyric/getlyric" && body==null &&
                endpoint.queryParameterNames==setOf("musicId","httpsStatus")
            "m.kuwo.cn" -> endpoint.encodedPath=="/newh5/singles/songinfoandlrc" && body==null &&
                endpoint.queryParameterNames==setOf("musicId","httpsStatus")
            "wapi.kuwo.cn" -> endpoint.encodedPath=="/api/pc/classify/playlist/getRcmPlayList" && body==null &&
                endpoint.queryParameterNames==setOf("pn","rn","order")
            "kbangserver.kuwo.cn" -> endpoint.encodedPath=="/ksong.s" && body==null &&
                endpoint.queryParameterNames==setOf("from","fmt","pn","rn","type","data","id","pcmp4","isbang")
            "nplserver.kuwo.cn" -> endpoint.encodedPath=="/pl.svc" && body==null &&
                endpoint.queryParameterNames==setOf("op","pid","pn","rn","encode","keyset","newver")
            "krcs.kugou.com" -> endpoint.encodedPath=="/search" && body==null &&
                endpoint.queryParameterNames==setOf("ver","man","keyword","duration","hash")
            "lyrics.kugou.com" -> endpoint.encodedPath=="/download" && body==null &&
                endpoint.queryParameterNames==setOf("ver","id","accesskey","fmt","charset")
            "api.qishui.com" -> endpoint.query==null && (
                (endpoint.encodedPath=="/luna/playlist/detail" && body!=null) ||
                (body==null && endpoint.encodedPath.matches(Regex("/luna/pc/charts/[1-9][0-9]{0,18}")))
            )
            else -> false
        }
        if(!valid)return null
        fixture?.let{return it(endpoint.toString(),body)}
        val gate=gates.computeIfAbsent(endpoint.host){HostGate()}
        return withContext(Dispatchers.IO) { gate.mutex.withLock {
            val elapsed=(System.nanoTime()-gate.lastCall)/1_000_000L
            if(elapsed<300L)delay(300L-elapsed)
            gate.lastCall=System.nanoTime()
            val request=Request.Builder().url(endpoint).header("User-Agent","LXPureDesk/0.4.2")
                .header("Accept","application/json")
                .apply{if(body==null)get() else post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))}.build()
            try {
                client.newCall(request).awaitResponse().use{value->
                    if(value.code!=200) {
                        observed(PublicReadResult.HTTP,value.code)
                        if(stopOnRefusal && value.code in setOf(401,403,429))throw PublicCatalogueRefused(value.code)
                        return@use null
                    }
                    val reply=value.body
                    if(reply==null || reply.contentLength()>1_500_000L || reply.contentType()?.subtype in setOf("html","xhtml+xml")) {
                        observed(PublicReadResult.BODY_RULE,200);return@use null
                    }
                    val raw=reply.byteStream().use{it.readNBytes(1_500_001)}
                    if(raw.size !in 1..1_500_000){observed(PublicReadResult.BODY_RULE,200);return@use null}
                    val text=try {raw.decodeToString(throwOnInvalidSequence=true)} catch(_:java.nio.charset.CharacterCodingException) {
                        observed(PublicReadResult.UTF8,200);return@use null
                    }
                    observed(PublicReadResult.READ,200)
                    text
                }
            } catch(cancel:CancellationException){throw cancel}
            catch(refusal:PublicCatalogueRefused){throw refusal}
            catch(_:java.net.UnknownHostException){observed(PublicReadResult.DNS);null}
            catch(_:javax.net.ssl.SSLException){observed(PublicReadResult.TLS);null}
            catch(_:java.io.InterruptedIOException){observed(PublicReadResult.TIMEOUT);null}
            catch(_:Exception){observed(PublicReadResult.NETWORK);null}
        } }
    }
    private companion object {
        val client=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(object:Dns {
            override fun lookup(hostname:String)=DesktopSourceHttp.requirePublicSourceAddresses(Dns.SYSTEM.lookup(hostname))
        }).connectTimeout(3500,TimeUnit.MILLISECONDS).callTimeout(8500,TimeUnit.MILLISECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    }
}
