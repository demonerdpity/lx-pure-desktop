package com.lxpure.music.core.userapi

import com.sun.jna.Memory
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import kotlin.test.*

class DesktopAudioRangeCacheTest {
    @Test fun playbackReusesVerifiedPagesAcrossOpenButDoesNotBypassFreshAuthorizationOrNoStore()=runBlocking {
        val folder=Files.createTempDirectory("lx-range-disk-proof")
        val file=ByteArray(180000){(it%251).toByte()}
        file[0]='f'.code.toByte();file[1]='L'.code.toByte();file[2]='a'.code.toByte();file[3]='C'.code.toByte()
        val requests=CopyOnWriteArrayList<Int>()
        val deny=AtomicBoolean()
        val etag=AtomicReference("\"fixture-1\"")
        val private=AtomicBoolean()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/fixture") {call->
            try {
                val range=Regex("bytes=(\\d+)-(\\d+)").matchEntire(call.requestHeaders.getFirst("Range").orEmpty())
                    ?:error("Expected range")
                val start=range.groupValues[1].toInt()
                val end=minOf(range.groupValues[2].toInt(),file.lastIndex)
                requests+=start
                if(deny.get()) {call.sendResponseHeaders(403,-1);return@createContext}
                if(private.get())call.responseHeaders.add("Cache-Control","no-store")
                call.responseHeaders.add("ETag",etag.get())
                call.responseHeaders.add("Content-Type","audio/flac")
                call.responseHeaders.add("Content-Range","bytes "+start+"-"+end+"/"+file.size)
                call.sendResponseHeaders(206,(end-start+1).toLong())
                call.responseBody.use{it.write(file,start,end-start+1)}
            } finally {call.close()}
        }
        server.start()
        val client=OkHttpClient.Builder().followRedirects(false).build()
        try {
            val uri=("http://127.0.0.1:"+server.address.port+"/fixture").toHttpUrl()
            val cache=DesktopAudioRangeCache(folder,150_000)
            suspend fun read(c:DesktopAudioRangeCache) {
                val stream=assertNotNull(DesktopAudioRanges.probe(client,uri,c,"authorized-script"))
                stream.use {
                    Memory(1024).use {buffer ->
                        assertEquals(1024,stream.callback.invoke(null,65536L,buffer,1024))
                        assertContentEquals(file.copyOfRange(65536,66560),buffer.getByteArray(0,1024))
                    }
                }
            }
            read(cache)
            assertEquals(listOf(0,65536),requests.toList())
            assertTrue(cache.bytes() in 130_000L..150_000L)
            read(DesktopAudioRangeCache(folder,150_000))
            assertEquals(listOf(0,65536,0),requests.toList(),"A fresh prefix is revalidated but no network fetch for the stored second page.")
            deny.set(true)
            assertNull(DesktopAudioRanges.probe(client,uri,cache,"authorized-script"))
            assertEquals(0,requests.last())
            deny.set(false)
            etag.set("\"fixture-2\"")
            read(cache)
            assertEquals(listOf(0,65536),requests.takeLast(2))
            assertTrue(cache.bytes()<=150_000L)
            cache.clear()
            assertEquals(0L,cache.bytes())
            private.set(true)
            read(cache)
            assertEquals(0L,cache.bytes())
            assertEquals(listOf(0,65536),requests.takeLast(2))
        } finally {server.stop(0);client.connectionPool.evictAll();folder.toFile().deleteRecursively()}
    }

    @Test fun leastRecentlyUsedAndCorruptPagesAreHandledUnderTheDiskCap() {
        val folder=Files.createTempDirectory("lx-cache-lru-proof")
        try {
            val cache=DesktopAudioRangeCache(folder,105_000)
            val uri="https://audio.synthetic.example/file".toHttpUrl()
            val a=cache.verifiedEntity(uri,"strong",345000,"authorized")
            val data=ByteArray(50_000){(it%251).toByte()}
            a.put(0,data)
            a.put(65_536,data)
            assertContentEquals(data,a.get(0,data.size))
            a.put(131_072,data)
            assertNull(a.get(65_536,data.size))
            assertContentEquals(data,a.get(131_072,data.size))
            assertTrue(cache.bytes()<105_000)
            val file=Files.newDirectoryStream(folder,"*-20000.lxpage").use{it.single()}
            val corrupt=Files.readAllBytes(file).also{it[98]=(it[98]+1).toByte()}
            Files.write(file,corrupt)
            assertNull(a.get(131_072,data.size))
            assertTrue(cache.clear()>0L)
            a.put(0,data) // stale open stream handle cannot repopulate cache after user clears it
            assertEquals(0L,cache.bytes())
        } finally {folder.toFile().deleteRecursively()}
    }
}
