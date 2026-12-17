package com.lxpure.music.core.catalog

import com.lxpure.music.core.sync.DesktopProfileProtection
import com.lxpure.music.core.sync.privateRoot
import com.lxpure.music.core.sync.readBoundedFile
import com.lxpure.music.core.sync.writeAtomic
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Personal, opt-in metadata key, protected by the OS; never bundled, exported or given to playback scripts. */
internal class QqPersonalCatalogueSettings(path:Path) {
    private val profile=privateRoot(path)
    private val protect=DesktopProfileProtection(profile)
    private val file=profile.resolve("qq-personal-key.v1.protected")
    private val state=MutableStateFlow(Files.exists(file,NOFOLLOW_LINKS))
    val configured=state.asStateFlow()
    private val transport=OfficialQqPersonalTransport { withContext(Dispatchers.IO) { key() } }
    val catalog=QqPersonalCatalog(transport)
    private val keyFormat=Regex("qmk-[A-Za-z0-9_-]{6,160}")

    @Synchronized private fun key():String? {
        val verified=readBoundedFile(file,4096) ?: return null
        val raw=protect.protect(verified,false)
        try {
            return raw.decodeToString(throwOnInvalidSequence=true).takeIf(keyFormat::matches)
                ?: throw CatalogUnavailable("已保存的 QQ 音乐个人密钥无效。")
        } finally { raw.fill(0) }
    }
    @Synchronized fun save(value:String) {
        val fresh=value.trim()
        if(!keyFormat.matches(fresh)) throw CatalogUnavailable("请输入官方提供的 QQ 音乐个人 API Key。")
        val raw=fresh.encodeToByteArray()
        try { writeAtomic(file,protect.protect(raw,true));state.value=true }
        finally {raw.fill(0)}
    }
    @Synchronized fun forget() {
        Files.deleteIfExists(file);state.value=false
    }
}

/** Documented QQ personal metadata calls only: one in flight, no redirects, no cookies, no hidden retries. */
internal class OfficialQqPersonalTransport(
    private val execute:suspend (Request)->Reply = ::fetch,
    private val credential:suspend ()->String?
):QqCatalogTransport {
    internal data class Reply(val status:Int,val body:String?,val retryAfterSec:Long?=null)
    private val gate=Mutex()
    private var lastRequest=0L
    private var retryAt=0L

    override suspend fun query(action:QqCatalogAction,request:JsonObject):JsonObject=gate.withLock {
        val now=System.nanoTime()
        if(retryAt!=0L && now-retryAt<0L) throw CatalogUnavailable("QQ 音乐请求暂时受限，请稍后手动重试。")
        if(lastRequest!=0L) {
            val wait=(900L-(now-lastRequest)/1_000_000L).coerceIn(0,900L)
            if(wait>0L) delay(wait)
        }
        // Read after rate-limit wait, so clearing the credential takes effect for queued actions.
        val key=credential() ?: throw CatalogUnavailable("请先在应用内设置你自己的 QQ 音乐个人密钥。")
        if(!key.matches(Regex("qmk-[A-Za-z0-9_-]{6,160}"))) throw CatalogUnavailable("QQ 音乐个人密钥格式无效。")
        val url=base.newBuilder().encodedPath(action.path).build()
        val envelope=request.toString()
        val prepared=Request.Builder().url(url).post(envelope.toRequestBody(json))
            .header("Authorization","Bearer "+key)
            .header("Accept","application/json").build()
        lastRequest=System.nanoTime()
        val reply=try { execute(prepared) } catch (_:IOException) {
            throw CatalogUnavailable("没有连到 QQ 音乐官方服务，请稍后重试。")
        }
        when(reply.status) {
            401,403 -> throw CatalogUnavailable("QQ 音乐没有接受这个账号密钥，请到官方页面检查。")
            429,503 -> {
                retryAt=System.nanoTime()+(reply.retryAfterSec?:60L).coerceIn(1L,900L)*1_000_000_000L
                throw CatalogUnavailable("QQ 音乐请求暂时受限，请稍后手动重试。")
            }
            200 -> Unit
            else -> throw CatalogUnavailable("QQ 音乐暂时没有返回可用结果。")
        }
        val body=reply.body?.takeIf { it.length<=MAX_BYTES && reasonableShape(it) }
            ?: throw CatalogUnavailable("QQ 音乐结果不完整或太大。")
        try { Json.parseToJsonElement(body) as? JsonObject ?: throw CatalogUnavailable("QQ 音乐返回格式不支持。") }
        catch (_:IllegalArgumentException) {throw CatalogUnavailable("QQ 音乐返回格式不支持。")}
    }

    private companion object {
        private const val MAX_BYTES=750_000
        private val json="application/json; charset=utf-8".toMediaType()
        private val base="https://a.y.qq.com".toHttpUrl()
        private val client by lazy {
            OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(7,TimeUnit.SECONDS)
                .connectTimeout(3,TimeUnit.SECONDS).build()
        }
        private fun reasonableShape(body:String):Boolean {
            var depth=0
            var text=false
            var escaped=false
            for(c in body) when {
                escaped -> escaped=false
                text && c=='\\' -> escaped=true
                c=='"' -> text=!text
                !text && (c=='{'||c=='[') -> if(++depth>36)return false
                !text && (c=='}'||c==']') -> if(--depth<0)return false
            }
            return depth==0 && !text
        }
        private suspend fun fetch(request:Request):Reply=suspendCancellableCoroutine { continuation ->
            val call=client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object:Callback {
                override fun onFailure(call:Call,e:IOException) {
                    if(continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call:Call,response:Response) {
                    try {
                        val result=response.use { r ->
                            val retry=r.header("Retry-After")?.toLongOrNull()
                            if(!r.isSuccessful) return@use Reply(r.code,null,retry)
                            val body=r.body?:return@use Reply(r.code,null)
                            if(body.contentLength()>MAX_BYTES || body.contentType()?.subtype!="json")
                                return@use Reply(r.code,null)
                            val bytes=body.byteStream().use { it.readNBytes(MAX_BYTES+1) }
                            if(bytes.size>MAX_BYTES) Reply(r.code,null)
                            else Reply(r.code,bytes.decodeToString(throwOnInvalidSequence=true))
                        }
                        if(continuation.isActive) continuation.resume(result)
                    } catch(error:IOException) {
                        if(continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            })
        }
    }
}
