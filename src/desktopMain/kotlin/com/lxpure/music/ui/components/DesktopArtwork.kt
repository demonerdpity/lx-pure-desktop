package com.lxpure.music.ui.components

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.validHttpUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import com.lxpure.desktop.LocalMusicTags
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

internal fun interface ArtworkAccess { suspend fun image(uri:String,thumbnail:Boolean):ImageBitmap? }
internal val LocalDesktopArtwork=staticCompositionLocalOf<ArtworkAccess?> {null}

/** Local audio files and ordinary http/https cover URLs can supply images. */
internal fun optimizeArtworkUrl(uri:String,thumbnail:Boolean):String {
    var url=uri
    if(url.contains("music.126.net",ignoreCase=true) && !url.contains("param=")) {
        val size=if(thumbnail) "240y240" else "640y640"
        url+=(if('?' in url) "&" else "?")+"param=$size"
    }
    if(thumbnail && url.contains("y.gtimg.cn",ignoreCase=true))
        url=url.replace("T002R500x500M000","T002R300x300M000")
    return url
}

internal class DesktopArtworkCache(
    private val allowedHostsProvider: () -> Set<String>,
    private val publicDomains: Set<String> = emptySet(),
    private val publicTransport: okhttp3.OkHttpClient? = null,
    private val localFileProvider: (String) -> Path? = { null }
) : ArtworkAccess {
    constructor(domains: Set<String>, publicDomains: Set<String> = emptySet(),
        publicTransport: okhttp3.OkHttpClient? = null,
        localFile: (String) -> Path? = { null }) : this(
        allowedHostsProvider = { domains },
        publicDomains = publicDomains,
        publicTransport = publicTransport,
        localFileProvider = localFile
    )

    private data class Key(val value:String,val pixels:Int)
    private val cache=LinkedHashMap<Key,ImageBitmap>(12,0.75f,true)
    private var cachedBytes=0
    private var epoch=0L
    fun estimatedCacheBytes():Int=synchronized(cache){cachedBytes}
    fun clearCache()=synchronized(cache){epoch++;cache.clear();cachedBytes=0}
    private val loading=Semaphore(6)
    private val inFlight=ConcurrentHashMap<Key,CompletableDeferred<ImageBitmap?>>()
    override suspend fun image(uri:String, thumbnail:Boolean):ImageBitmap? {
        val keyLocal=uri.takeIf{it.matches(Regex("local-audio:local_[a-f0-9]{20}"))}?.removePrefix("local-audio:")
        val local=keyLocal?.let(localFileProvider)
        if(keyLocal!=null && local==null || keyLocal==null && validHttpUri(uri)==null)return null
        val remoteUrl=if(keyLocal==null) optimizeArtworkUrl(uri,thumbnail) else uri
        val key=Key(remoteUrl,if(thumbnail) 144 else 520)
        synchronized(cache){cache[key]?.let{return it}}
        val mine=CompletableDeferred<ImageBitmap?>()
        val shared=inFlight.putIfAbsent(key,mine)
        if(shared!=null) {
            val result=shared.await()
            if(result!=null)return result
            synchronized(cache){cache[key]?.let{return it}}
            return null
        }
        try {
            val image=load(key,local,remoteUrl)
            mine.complete(image)
            return image
        } catch(error:Throwable) {
            mine.complete(null)
            throw error
        } finally {
            inFlight.remove(key,mine)
        }
    }
    private suspend fun load(key:Key,local:Path?,remoteUrl:String):ImageBitmap? = loading.withPermit {
        val requestedEpoch=synchronized(cache) {
            cache[key]?.let { return@withPermit it }
            epoch
        }
        val image=withContext(Dispatchers.IO) {
            val bytes=(if(local!=null)LocalMusicTags.cover(local,local.extension)
                else DesktopSourceHttp.readApprovedImage(remoteUrl,allowedHostsProvider(),publicDomains,publicTransport))
                ?:return@withContext null
            runCatching { decodeThumbnail(bytes,key.pixels) }.getOrNull()
        } ?: return@withPermit null
        synchronized(cache) {
            cache[key]?.let{return@withPermit it}
            if(requestedEpoch!=epoch) return@withPermit image
            cache[key]=image
            cachedBytes+=image.width*image.height*4
            while(cachedBytes>16_000_000 || cache.size>40) {
                val first=cache.entries.iterator()
                val old=first.next().value
                cachedBytes-=old.width*old.height*4
                first.remove()
            }
        }
        image
    }
    companion object {
        internal fun decodeThumbnail(raw:ByteArray,maxPx:Int):ImageBitmap? {
            if(raw.size !in 12..10_000_000 || maxPx !in 48..1024) return null
            val decoded=runCatching {
                Image.makeFromEncoded(raw).use { source ->
                    val w=source.width
                    val h=source.height
                    if(w !in 1..4096 || h !in 1..4096 || w.toLong()*h>4_000_000L) null
                    else {
                        val scale=(maxPx.toFloat()/maxOf(w,h)).coerceAtMost(1f)
                        val boundsW=(w*scale).toInt().coerceAtLeast(1)
                        val boundsH=(h*scale).toInt().coerceAtLeast(1)
                        Surface.makeRasterN32Premul(boundsW,boundsH).use { target->
                            target.canvas.scale(boundsW.toFloat()/w,boundsH.toFloat()/h)
                            target.canvas.drawImage(source,0f,0f)
                            target.makeImageSnapshot().use { it.toComposeImageBitmap() }
                        }
                    }
                }
            }.getOrNull()
            if(decoded!=null)return decoded
            val small=MemoryCacheImageInputStream(ByteArrayInputStream(raw)).use{ input->
                val readers=ImageIO.getImageReaders(input)
                if(!readers.hasNext()) return null
                val decoder=readers.next()
                try {
                    if(decoder.formatName.lowercase() !in listOf("png","jpeg","gif")) return null
                    decoder.setInput(input,true,true)
                    val w=decoder.getWidth(0)
                    val h=decoder.getHeight(0)
                    if(w !in 1..8192 || h !in 1..8192 || w.toLong()*h>18_000_000L) return null
                    val factor=((maxOf(w,h)+maxPx-1)/maxPx).coerceAtLeast(1)
                    decoder.read(0,decoder.defaultReadParam.apply{setSourceSubsampling(factor,factor,0,0)})
                } finally {decoder.dispose()}
            }
            val transformed=ByteArrayOutputStream().use { out->
                if(!ImageIO.write(small,"png",out))return null
                out.toByteArray()
            }
            return Image.makeFromEncoded(transformed).use { it.toComposeImageBitmap() }
        }
    }
}
