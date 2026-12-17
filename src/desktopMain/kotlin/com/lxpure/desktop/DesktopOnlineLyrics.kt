package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.LrcParser
import com.lxpure.music.core.musicsdk.LxTrackMatch
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Optional public lyrics lookup. Never called for local tracks, nor enabled by default.
 * API reference: https://lrclib.net/docs.txt
 * Only title, artist, optional album and duration are sent, and only one request at a time.
 */
internal class DesktopOnlineLyrics(private val fetch: (HttpUrl)->Reply? = ::getOfficial) {
    internal data class Reply(val code:Int,val body:String?,val retrySeconds:Long?=null)
    private val gate=Mutex()
    private val cache=LinkedHashMap<HttpUrl,ParsedLyrics?>(12,.75f,true)
    private var lastRequest=0L
    private var pauseUntil=0L
    suspend fun lookup(song:Track):ParsedLyrics?=withContext(Dispatchers.IO) {
        val uri=signature(song) ?: return@withContext null
        gate.withLock {
            if(cache.containsKey(uri))return@withLock cache[uri]
            val now=System.nanoTime()
            if(now<pauseUntil)return@withLock null
            val afterMs=(400L-(now-lastRequest)/1_000_000L).coerceAtLeast(0)
            if(afterMs>0)delay(afterMs)
            val response=fetch(uri)
            lastRequest=System.nanoTime()
            val result=when(response?.code) {
                200 -> parse(song,response.body)
                404 -> null
                429,503 -> {
                    pauseUntil=System.nanoTime()+(response.retrySeconds?:60L).coerceIn(1L,900L)*1_000_000_000L
                    return@withLock null
                }
                else -> return@withLock null
            }
            cache[uri]=result
            while(cache.size>28) {
                cache.entries.iterator().also {it.next();it.remove()}
            }
            result
        }
    }

    companion object {
        private val client=OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(3_500,TimeUnit.MILLISECONDS)
            .connectTimeout(1_750,TimeUnit.MILLISECONDS).build()
        internal fun signature(song:Track):HttpUrl? {
            val seconds=(song.durationMs+500L)/1000L
            if(song.isLocal || song.source==MusicSource.HTTPS || song.title.isBlank() || song.artist.isBlank() || seconds !in 1..3_600)return null
            return "https://lrclib.net/api/get".toHttpUrl().newBuilder()
                .addQueryParameter("track_name",song.title.take(200))
                .addQueryParameter("artist_name",song.artist.take(200))
                .apply { if(song.album.isNotBlank())addQueryParameter("album_name",song.album.take(200)) }
                .addQueryParameter("duration",seconds.toString()).build()
        }
        private fun getOfficial(uri:HttpUrl):Reply?=runCatching {
            val req=Request.Builder().url(uri).get()
                .header("User-Agent","LX Pure Desk 0.4.0 (https://github.com/demonerdpity/lx-pure-desktop)")
                .header("Accept","application/json").build()
            client.newCall(req).execute().use { r->
                if(!r.isSuccessful)return@use Reply(r.code,null,r.header("Retry-After")?.trim()?.toLongOrNull())
                val body=r.body ?: return@use null
                if(body.contentType()?.subtype!="json" || body.contentLength()>160_000)return@use null
                val bytes=body.byteStream().use {it.readNBytes(160_001)}
                if(bytes.size>160_000)return@use null
                Reply(r.code,bytes.decodeToString(throwOnInvalidSequence=true))
            }
        }.getOrNull()
        internal fun parse(original:Track,raw:String?):ParsedLyrics? {
            val obj=runCatching {Json.parseToJsonElement(raw?.takeIf {it.length<=160_000} ?: return null) as? JsonObject}
                .getOrNull() ?:return null
            fun field(key:String)=(obj[key] as? JsonPrimitive)?.contentOrNull
            val title=field("trackName") ?:return null
            val name=field("artistName") ?:return null
            val length=(obj["duration"] as? JsonPrimitive)?.doubleOrNull?.takeIf {it.isFinite()}?:return null
            if(length !in 1.0..3_600.0 || abs(original.durationMs/1000.0-length)>2.6)return null
            if(field("instrumental")=="true" || LxTrackMatch.normalizeText(title)!=LxTrackMatch.normalizeText(original.title)
                || LxTrackMatch.artistTokens(name).isEmpty() || LxTrackMatch.artistTokens(original.artist).isEmpty())return null
            if(!LxTrackMatch.isTrackMatch(original,original.copy(title=title,artist=name,durationMs=(length*1000).toLong())))return null
            val synced=field("syncedLyrics")?.takeIf {it.length in 1..54_000} ?:return null
            return LrcParser.parse(synced).takeIf {it.lines.isNotEmpty()}
        }
    }
}
