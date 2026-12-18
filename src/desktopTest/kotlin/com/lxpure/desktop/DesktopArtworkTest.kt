package com.lxpure.desktop

import com.lxpure.music.ui.components.DesktopArtworkCache
import com.lxpure.music.ui.components.optimizeArtworkUrl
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
        assertNull(DesktopArtworkCache.decodeThumbnail(ByteArray(10_000_001),144))
        assertNull(DesktopArtworkCache.decodeThumbnail("not-an-encoded-cloud-art-image".toByteArray(),144))
    }
    @Test fun acceptsRealWebpWithBoundedPixelSize() {
        val raw=java.util.Base64.getDecoder().decode("UklGRhoBAABXRUJQVlA4TA4BAAAv/8AdABcgEEhYU1h2NbFgAjKv/D16xIKJ/zuAlFKa/3hZBZBr243bAAuUgH5QAhZAE+lrrtMmvz4OlWkT0f8J6L/UKiKTXB7mHHlaU/SZDDFZjBmyXBNsLSbIZu28fl348sh2gk93hM5lO9lsL9h0T8hcgMlliOBShHAJtJgck0yGCSbFyEkEXDyOSh5DxTkUJTwCr1M4Lk9huDiF4uQuyYV1j/yK/BmxK+J/jF+RPyN9Rd0kvaBvkuHiFI7LUzSujqGwpjFUnMNRydOoIlJQH8QwweSYZGpMUSmkqQwRXI5IrlZAk9lesPlesrVuNb3tBF/v1ABbi564ViNsJXqmLvTUZzXGH2UPVhHpv8c=")
        val decoded=assertNotNull(DesktopArtworkCache.decodeThumbnail(raw,144))
        assertEquals(144,decoded.width)
        assertTrue(decoded.height in 60..80)
    }

    @Test fun optimizesKnownCoverThumbnailUrls() {
        assertEquals("https://p1.music.126.net/a.jpg?param=240y240",
            optimizeArtworkUrl("https://p1.music.126.net/a.jpg",true))
        assertEquals("https://p1.music.126.net/a.jpg?param=640y640",
            optimizeArtworkUrl("https://p1.music.126.net/a.jpg",false))
        assertEquals("https://p1.music.126.net/a.jpg?param=300y300",
            optimizeArtworkUrl("https://p1.music.126.net/a.jpg?param=300y300",true))
        assertEquals("https://y.gtimg.cn/music/photo/T002R300x300M000abc.jpg",
            optimizeArtworkUrl("https://y.gtimg.cn/music/photo/T002R500x500M000abc.jpg",true))
        assertEquals("https://y.gtimg.cn/music/photo/T002R500x500M000abc.jpg",
            optimizeArtworkUrl("https://y.gtimg.cn/music/photo/T002R500x500M000abc.jpg",false))
    }

    @Test fun coverRedirectAcceptsOrdinaryHttpTargetsAndRejectsInvalidLinks() {
        val known=setOf("img.synthetic.example","cdn.synthetic.example")
        val first=URI("https://img.synthetic.example/album.jpg")
        assertEquals("https://img.synthetic.example/redirected.webp",
            DesktopSourceHttp.approvedArtworkRedirect(first,"/redirected.webp",known,known).toString())
        val other="https://cdn.synthetic.example/album.webp"
        assertEquals(other,DesktopSourceHttp.approvedArtworkRedirect(first,other,known,known).toString())
        assertEquals(other+"?private=1",DesktopSourceHttp.approvedArtworkRedirect(first,other+"?private=1",known,known).toString())
        assertEquals("http://img.synthetic.example/album.jpg",
            DesktopSourceHttp.approvedArtworkRedirect(first,"http://img.synthetic.example/album.jpg",known,known).toString())
        assertEquals("https://127.0.0.1/album.jpg",
            DesktopSourceHttp.approvedArtworkRedirect(first,"https://127.0.0.1/album.jpg",known,known).toString())
        assertEquals("https://unknown.synthetic.example/album.jpg",
            DesktopSourceHttp.approvedArtworkRedirect(first,"https://unknown.synthetic.example/album.jpg",known,known).toString())
        assertNull(DesktopSourceHttp.approvedArtworkRedirect(first,"file:///tmp/cover.jpg",known,known))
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
        assertTrue(DesktopSourceHttp.eligiblePublicArtwork(URI("https://images.synthetic.example/private.png?secret=synthetic-only"),allowed))
        assertTrue(DesktopSourceHttp.eligiblePublicArtwork(URI("https://unapproved.synthetic.example/cd.png"),allowed))
        assertTrue(DesktopSourceHttp.eligiblePublicArtwork(URI("http://images.synthetic.example/cd.png"),allowed))
        assertFalse(DesktopSourceHttp.eligiblePublicArtwork(URI("file:///tmp/cd.png"),allowed))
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

    @Test fun readsOrdinaryHttpArtworkWithQueryRedirectAndNoHostWhitelist() {
        val folder=Files.createTempDirectory("lx-artwork-http-proof")
        val fixture=BufferedImage(4,4,BufferedImage.TYPE_INT_RGB)
        val bytes=ByteArrayOutputStream().also{ImageIO.write(fixture,"png",it)}.toByteArray()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/") {call->
            try {
                if(call.requestURI.path=="/redirect") {
                    call.responseHeaders.add("Location","http://127.0.0.1:"+server.address.port+"/cover.png?token=fixture")
                    call.sendResponseHeaders(302,-1)
                } else {
                    call.responseHeaders.add("Content-Type","application/octet-stream")
                    call.sendResponseHeaders(200,bytes.size.toLong())
                    call.responseBody.use{it.write(bytes)}
                }
            } finally {call.close()}
        }
        server.start()
        val client=OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build()
        try {
            val fetched=assertNotNull(DesktopSourceHttp.readApprovedImage(
                "http://127.0.0.1:"+server.address.port+"/redirect",emptySet(),emptySet(),client))
            assertContentEquals(bytes,fetched)
            val direct=assertNotNull(DesktopSourceHttp.readApprovedImage(
                "http://127.0.0.1:"+server.address.port+"/cover.png?token=fixture",emptySet(),emptySet(),client))
            assertContentEquals(bytes,direct)
        } finally {client.connectionPool.evictAll();server.stop(0);folder.toFile().deleteRecursively()}
    }
}
