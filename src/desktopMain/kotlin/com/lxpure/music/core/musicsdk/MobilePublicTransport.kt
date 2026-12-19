package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.userapi.desktopSystemProxySelector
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

/** No login, client impersonation, cookies, signature cloning or retry after a refusal. */
internal class MobilePublicTransport(private val fixture:(suspend(String,String?)->String?)?=null) {
    private data class HostGate(val mutex:Mutex=Mutex(),var lastCall:Long=0L)
    private val gates=ConcurrentHashMap<String,HostGate>()
    suspend fun read(url:String,body:String?=null,stopOnRefusal:Boolean=false):String? {
        val endpoint=url.toHttpUrlOrNull()?:return null
        if(!endpoint.isHttps || endpoint.port!=443 || endpoint.username.isNotEmpty() ||
            endpoint.password.isNotEmpty() || endpoint.fragment!=null || url.length>2048 || (body?.length?:0)>8192)return null
        val valid=when(endpoint.host) {
            "u.y.qq.com" -> endpoint.encodedPath=="/cgi-bin/musicu.fcg" && endpoint.query==null && body!=null
            "c.y.qq.com" -> body==null && when(endpoint.encodedPath) {
                "/soso/fcgi-bin/client_search_cp" -> endpoint.queryParameterNames==setOf("w","format","p","n")
                "/lyric/fcgi-bin/fcg_query_lyric_new.fcg" -> endpoint.queryParameterNames==setOf("songmid","format","nobase64")
                "/v8/fcg-bin/fcg_v8_album_info_cp.fcg" ->
                    endpoint.queryParameterNames.isNotEmpty() &&
                        endpoint.queryParameterNames.all { it in setOf("albummid","format","g_tk","loginUin","hostUin","inCharset","outCharset") }
                else -> false
            }
            "search.kuwo.cn" -> endpoint.encodedPath=="/r.s" && body==null &&
                endpoint.queryParameterNames==setOf("client","all","pn","rn","uid","ver","vipver",
                    "show_copyright_off","newver","ft","cluster","strategy","encoding","rformat",
                    "vermerge","mobi","issubtitle")
            "songsearch.kugou.com" -> endpoint.encodedPath=="/song_search_v2" && body==null &&
                endpoint.queryParameterNames==setOf("keyword","page","pagesize","userid","clientver",
                    "platform","filter","iscorrection","privilege_filter","area_code")
            "music.163.com" -> body==null && when(endpoint.encodedPath) {
                "/api/song/lyric" -> endpoint.queryParameterNames==setOf("id","lv","kv","tv") ||
                    endpoint.queryParameterNames==setOf("id","lv","kv","tv","yv","ytv")
                "/api/search/get" -> endpoint.queryParameterNames==setOf("s","type","limit","offset","total")
                "/api/playlist/list" -> endpoint.queryParameterNames==setOf("cat","order","limit","offset","total")
                "/api/playlist/detail" -> endpoint.queryParameterNames==setOf("id")
                else -> endpoint.query==null && endpoint.encodedPath.matches(Regex("/api/album/[0-9]+"))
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
            val request=Request.Builder().url(endpoint).header("User-Agent",DESKTOP_BROWSER_UA)
                .header("Accept","application/json")
                .apply{refererFor(endpoint.host)?.let{header("Referer",it)}}
                .apply{if(body==null)get() else post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))}.build()
            try {
                client.newCall(request).awaitResponse().use{value->
                    if(stopOnRefusal && value.code in setOf(401,403,429)) throw PublicCatalogueRefused(value.code)
                    if(value.code!=200)return@use null
                    val reply=value.body?:return@use null
                    if(reply.contentLength()>1_500_000L || reply.contentType()?.subtype in setOf("html","xhtml+xml"))return@use null
                    val raw=reply.byteStream().use{it.readNBytes(1_500_001)}
                    if(raw.size !in 1..1_500_000)return@use null
                    raw.decodeToString(throwOnInvalidSequence=true)
                }
            } catch(cancel:CancellationException){throw cancel}
            catch(refusal:PublicCatalogueRefused){throw refusal}
            catch(_:Exception){null}
        } }
    }
    private companion object {
        const val DESKTOP_BROWSER_UA=
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        fun refererFor(host:String):String?=when {
            host.endsWith("qq.com") || host.endsWith("gtimg.cn") -> "https://y.qq.com/"
            host.endsWith("kuwo.cn") -> "https://www.kuwo.cn/"
            host.endsWith("kugou.com") -> "https://www.kugou.com/"
            host=="music.163.com" -> "https://music.163.com/"
            else -> null
        }
        val client=OkHttpClient.Builder().proxySelector(desktopSystemProxySelector).dns(Dns.SYSTEM)
            .connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS).callTimeout(15,TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true).build()
    }
}
