package com.lxpure.music.core.catalog

import com.lxpure.music.core.musicsdk.awaitResponse
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.domain.model.MusicSource
import java.net.Proxy
import java.net.Inet4Address
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.io.InterruptedIOException
import javax.net.ssl.SSLException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Same share entry point as mobile, but only known HTTPS share origins are contacted. */
internal class MobileShareResolver(
    private val readRedirect:suspend (HttpUrl)->ShareRedirect=::readPublicShareRedirect
) {
    suspend fun resolve(raw:String):RecognizedPlaylistShare? {
        val input=raw.trim().takeIf{it.length in 1..2048}?:return null
        if(input.matches(Regex("[1-9][0-9]{0,18}")) && input.toLongOrNull()!=null)
            return recognizePlaylistShare("https://music.163.com/#/playlist?id=$input")
        val choices=playlistShareTokens(input).mapNotNull{value->
            val direct=recognizePlaylistShare(value)
            val short=firstPartyShortShare(value)
            if(direct==null && short==null)null else direct to short
        }.distinct()
        val (direct,short)=choices.singleOrNull()?:return null
        if(direct!=null)return direct
        if(short==null)return null
        var address=short.url
        val seen=hashSetOf<HttpUrl>()
        repeat(3) {
            if(!seen.add(address))return null
            val response=readRedirect(address)
            if(response.status in setOf(401,403,429))
                error("平台拒绝读取此分享链接（HTTP ${response.status}），没有自动重试。")
            if(response.status !in setOf(301,302,303,307,308))return null
            val target=response.location?.takeIf{it.length in 1..2048 && it.none(Char::isISOControl)}
                ?.let(address::resolve)?.takeIf(::isPublicShareUrl)?:return null
            val canonical=recognizePlaylistShare(target.toString())
            if(canonical!=null)return canonical.takeIf{it.site==short.platform}
            val next=firstPartyShortShare(target.toString())?.takeIf{it.platform==short.platform}?:return null
            address=next.url
        }
        return null
    }
}
internal data class ShareRedirect(val status:Int,val location:String?)
private data class ShortShare(val platform:MusicSource,val url:HttpUrl)
private val shortToken=Regex("[A-Za-z0-9_-]{4,64}")
private fun isPublicShareUrl(url:HttpUrl)=url.isHttps && url.port==443 &&
    url.username.isEmpty() && url.password.isEmpty()

private fun firstPartyShortShare(raw:String):ShortShare? {
    val from=raw.toHttpUrlOrNull()?:return null
    if(from.username.isNotEmpty() || from.password.isNotEmpty() || from.fragment!=null)return null
    // The NetEase app may write HTTP links, but the desktop never sends an HTTP request.
    val url=if(!from.isHttps && from.host=="163cn.tv" && from.port==80)
        from.newBuilder().scheme("https").port(443).build() else from
    if(!isPublicShareUrl(url))return null
    return when(url.host) {
        "163cn.tv" -> if(url.pathSegments.size==1 && shortToken.matches(url.pathSegments.single()))
            ShortShare(MusicSource.WY,url.newBuilder().query(null).build()) else null
        "c6.y.qq.com" -> if(url.encodedPath=="/base/fcgi-bin/u") {
            val value=url.queryParameterValues("__").singleOrNull()?.takeIf(shortToken::matches)?:return null
            ShortShare(MusicSource.TX,url.newBuilder().query(null).addQueryParameter("__",value).build())
        } else null
        else -> null
    }
}

private object PublicShareHttp {
    val client=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(object:Dns {
        override fun lookup(hostname:String)=DesktopSourceHttp.requirePublicSourceAddresses(Dns.SYSTEM.lookup(hostname))
            .sortedByDescending { it is Inet4Address }
    }).connectTimeout(5000L,TimeUnit.MILLISECONDS).callTimeout(12000L,TimeUnit.MILLISECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
}
private suspend fun readPublicShareRedirect(address:HttpUrl):ShareRedirect=withContext(Dispatchers.IO) {
    require(firstPartyShortShare(address.toString())?.url==address)
    val req=Request.Builder().url(address).header("User-Agent","LXPureDesk")
        .header("Accept","*/*").get().build()
    // One same-host retry for a connection failure only. Never retry an HTTP refusal,
    // invalid certificate or nonpublic resolution, or switch to another transport.
    for(attempt in 0..1) {
        try {
            return@withContext PublicShareHttp.client.newCall(req).awaitResponse()
                .use{ShareRedirect(it.code,it.header("Location"))}
        } catch(cancel:CancellationException){throw cancel}
        catch(_:UnknownHostException){error("短链域名未解析到可用的公网地址。")}
        catch(_:SSLException){error("无法验证短链的 HTTPS 安全连接。")}
        catch(error:Exception){
            val transient=error is SocketTimeoutException || error is ConnectException ||
                error is InterruptedIOException
            if(attempt!=0 || !transient)
                throw IllegalStateException(if(transient)"读取分享短链连接超时。" else "无法读取分享短链。")
            delay(250L)
        }
    }
    error("无法读取分享短链。")
}
