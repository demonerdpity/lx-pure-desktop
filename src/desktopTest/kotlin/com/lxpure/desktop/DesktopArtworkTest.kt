package com.lxpure.desktop

import com.lxpure.music.ui.components.DesktopArtworkCache
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.imageio.ImageIO
import kotlin.test.*

class DesktopArtworkTest {
    @Test fun decodesAndDownsamplesOnlySmallImagesInMemory() {
        val fixture=BufferedImage(1000,640,BufferedImage.TYPE_INT_RGB)
        fixture.createGraphics().let { canvas ->
            try {canvas.color=Color(0x38bdf8);canvas.fillRect(0,0,1000,640)}
            finally {canvas.dispose()}
        }
        val bytes=ByteArrayOutputStream().also {ImageIO.write(fixture,"png",it)}.toByteArray()
        val decoded=assertNotNull(DesktopArtworkCache.decodeThumbnail(bytes,144))
        assertTrue(decoded.width<=144 && decoded.height<=144)
        assertNull(DesktopArtworkCache.decodeThumbnail(ByteArray(2_000_001),144))
        assertNull(DesktopArtworkCache.decodeThumbnail("not-an-encoded-cloud-art-image".toByteArray(),144))
    }
    @Test fun onlyPublicArtworkIsCachedAndNoStoreOrCookieResponsesAreNeverStored() {
        val folder=Files.createTempDirectory("lx-artwork-disk-proof")
        val fixture=BufferedImage(4,4,BufferedImage.TYPE_INT_RGB)
        val bytes=ByteArrayOutputStream().also{ImageIO.write(fixture,"png",it)}.toByteArray()
        val requests=ConcurrentHashMap<String,AtomicInteger>()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/") {call->
            try {
                val path=call.requestURI.path
                requests.computeIfAbsent(path){AtomicInteger()}.incrementAndGet()
                call.responseHeaders.add("Content-Type","image/png")
                call.responseHeaders.add("Cache-Control",if(path=="/no-store")"no-store" else "public, max-age=3600")
                if(path=="/cookie")call.responseHeaders.add("Set-Cookie","synthetic=1")
                call.sendResponseHeaders(200,bytes.size.toLong())
                call.responseBody.use{it.write(bytes)}
            } finally {call.close()}
        }
        server.start()
        val allowed=setOf("images.synthetic.example")
        assertTrue(DesktopSourceHttp.eligiblePublicArtwork(URI("https://images.synthetic.example/cd.png"),allowed))
        assertFalse(DesktopSourceHttp.eligiblePublicArtwork(URI("https://images.synthetic.example/private.png?secret=synthetic-only"),allowed))
        assertFalse(DesktopSourceHttp.eligiblePublicArtwork(URI("https://unapproved.synthetic.example/cd.png"),allowed))
        assertFalse(DesktopSourceHttp.eligiblePublicArtwork(URI("http://images.synthetic.example/cd.png"),allowed))
        try {
            Cache(folder.toFile(),65536L).use{disk->
                val client=DesktopSourceHttp.artworkCacheTransport(disk,OkHttpClient())
                fun get(path:String) {
                    val request=Request.Builder().url("http://127.0.0.1:"+server.address.port+path).build()
                    client.newCall(request).execute().use{reply->
                        assertContentEquals(bytes,reply.body?.bytes())
                    }
                }
                listOf("/public","/no-store","/cookie").forEach{key->get(key);get(key)}
                assertEquals(1,requests["/public"]?.get())
                assertEquals(2,requests["/no-store"]?.get())
                assertEquals(2,requests["/cookie"]?.get())
                assertTrue(disk.size()>0)
                disk.evictAll()
                assertEquals(0L,disk.size())
                client.connectionPool.evictAll()
            }
        } finally {server.stop(0);folder.toFile().deleteRecursively()}
    }
}
