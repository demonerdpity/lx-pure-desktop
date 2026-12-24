package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.Track
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.test.*

class DesktopDownloadProgressTest {
    @Test fun actualOfflineTransferReportsBytesAndDeleteCancelsPartialAudio()=runBlocking {
        val folder=Files.createTempDirectory("lx-download-progress")
        val hz=16_000
        val bytes=10*hz*2
        val fixture=ByteBuffer.allocate(44+bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+bytes);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(1);putInt(hz);putInt(hz*2);putShort(2);putShort(16)
            put("data".toByteArray());putInt(bytes)
        }.array()
        val interruption=AtomicInteger()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/synthetic") {call->
            call.responseHeaders.add("Content-Type","audio/wav")
            try {
                val length=if(call.requestURI.query=="known")fixture.size.toLong() else 0L
                call.sendResponseHeaders(200,length)
                call.responseBody.use { output ->
                    for(start in fixture.indices step 8192) {
                        output.write(fixture,start,minOf(8192,fixture.size-start))
                        output.flush()
                        Thread.sleep(36)
                    }
                }
            } catch(_:java.io.IOException){interruption.incrementAndGet()}
            finally {call.close()}
        }
        server.start()
        val client=OkHttpClient()
        try {
            val script=DesktopScript("合成进度","""
                /** @name 合成进度 */
                lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/wav';});
                lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
            """.trimIndent(),setOf("audio.synthetic.example"))
            val known=Track("wy_progress_known","合成进度","合成歌手",songmid="3201")
            val unknown=Track("wy_progress_unknown","合成未知大小","合成歌手",songmid="3202")
            DesktopDownloads(folder,scripts={listOf(script)},resolver=DesktopSourceFallback(DesktopScriptRuntime()),
                fetch={candidate,cache,onBytes->
                    val variant=if(candidate.track.id==known.id)"known" else "unknown"
                    val url="http://127.0.0.1:"+server.address.port+"/synthetic?"+variant
                    val request=Request.Builder().url(url).build()
                    DesktopSourceHttp.receiveAuthorizedAudio(client.newCall(request),cache,onBytes)
                }).use { downloads ->
                val downloading=downloads.enqueue(known,AudioQuality.FLAC)
                val mid=withTimeout(5000) { downloads.records.first { rows->
                    rows.any{it.trackId==known.id && it.status==DownloadStatus.DOWNLOADING && it.progress>0 && it.progress<1f}
                }.first{it.trackId==known.id}}
                assertTrue(mid.transferredBytes in 1 until fixture.size.toLong())
                assertEquals(fixture.size.toLong(),mid.totalBytes)
                assertNull(downloads.available(known))
                downloading.join()
                assertEquals(DownloadStatus.COMPLETED,downloads.records.value.first{it.trackId==known.id}.status)
                assertNotNull(downloads.available(known))
                val cancel=downloads.enqueue(unknown,AudioQuality.FLAC)
                val partial=withTimeout(5000){downloads.records.first{rows->
                    rows.any{it.trackId==unknown.id && it.transferredBytes>0 && it.status==DownloadStatus.DOWNLOADING}
                }.first{it.trackId==unknown.id}}
                assertEquals(0L,partial.totalBytes)
                assertEquals(0f,partial.progress)
                downloads.remove(unknown.id,false).join()
                assertTrue(cancel.isCancelled)
                assertNull(downloads.available(unknown))
                assertFalse(downloads.records.value.any{it.trackId==unknown.id})
                withTimeout(4000){
                    while(Files.newDirectoryStream(folder.resolve("audio"),"playing-*").use{it.iterator().hasNext()})delay(25)
                }
                assertTrue(Files.isRegularFile(downloads.available(known)))
            }
        } finally {server.stop(0);client.connectionPool.evictAll();folder.toFile().deleteRecursively()}
    }

    @Test fun batchDownloadFallsBackToLowerQualityAndUpgradesExistingLowerQuality()=runBlocking {
        val folder=Files.createTempDirectory("lx-download-batch")
        val hz=16_000
        val bytes=10*hz*2
        val fixture=ByteBuffer.allocate(44+bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+bytes);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(1);putInt(hz);putInt(hz*2);putShort(2);putShort(16)
            put("data".toByteArray());putInt(bytes)
        }.array()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/audio") { call ->
            call.responseHeaders.add("Content-Type","audio/wav")
            call.sendResponseHeaders(200,fixture.size.toLong())
            call.responseBody.use { it.write(fixture) }
            call.close()
        }
        server.start()
        val client=OkHttpClient()
        try {
            // Script only supports 320k & 128k (no flac24bit / flac)
            val script=DesktopScript("降级测试","""
                /** @name 降级测试 */
                lx.on(lx.EVENT_NAMES.request,function(o){
                    if(o.info.type==='320k' || o.info.type==='128k') return 'https://audio.fallback.example/wav';
                    return Promise.reject(new Error('unsupported quality'));
                });
                lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["128k","320k","flac","flac24bit"]}}});
            """.trimIndent(),setOf("audio.fallback.example"))
            val t1=Track("wy_batch_1","降级曲一","测试歌手",songmid="4001")
            val t2=Track("wy_batch_2","降级曲二","测试歌手",songmid="4002")
            val local=Track("local_skip","本地歌","本地歌手",source=com.lxpure.music.domain.model.MusicSource.LOCAL,localUri="C:\\dummy.mp3")
            DesktopDownloads(folder,scripts={listOf(script)},resolver=DesktopSourceFallback(DesktopScriptRuntime()),
                fetch={_,cache,onBytes->
                    val url="http://127.0.0.1:"+server.address.port+"/audio"
                    val request=Request.Builder().url(url).build()
                    DesktopSourceHttp.receiveAuthorizedAudio(client.newCall(request),cache,onBytes)
                }).use { downloads ->
                // 1) Request FLAC24 -> should fall back to 320k and record Q320K
                val r1=downloads.enqueueBatch(listOf(t1,t2,local),AudioQuality.FLAC24)
                assertEquals(2,r1.queued)
                assertEquals(0,r1.skippedExisting)
                assertEquals(1,r1.skippedUnsupported)
                withTimeout(8000) {
                    downloads.records.first { rows ->
                        rows.count { it.status==DownloadStatus.COMPLETED } == 2
                    }
                }
                assertEquals(AudioQuality.Q320K,downloads.completedQuality(t1))
                assertEquals(AudioQuality.Q320K,downloads.completedQuality(t2))
                assertEquals("320k",AudioQuality.Q320K.downloadedLabel)
                assertEquals("Hi-Res",AudioQuality.FLAC24.downloadedLabel)
                assertEquals("FLAC",AudioQuality.FLAC.downloadedLabel)
                assertEquals("128k",AudioQuality.Q128K.downloadedLabel)

                // 2) Re-requesting 128k or 320k should skip already-downloaded tracks
                val r2=downloads.enqueueBatch(listOf(t1,t2),AudioQuality.Q320K)
                assertEquals(0,r2.queued)
                assertEquals(2,r2.skippedExisting)
            }
        } finally {server.stop(0);client.connectionPool.evictAll();folder.toFile().deleteRecursively()}
    }
}
