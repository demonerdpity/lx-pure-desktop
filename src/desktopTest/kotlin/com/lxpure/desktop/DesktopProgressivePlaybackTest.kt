package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopAudioRanges
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import kotlin.test.*

class DesktopProgressivePlaybackTest {
    @Test fun playsBeforeCompleteSeeksWithRangesAndRecoversTheSameTrack() = runBlocking {
        val root=Files.createTempDirectory("lx-range-playback")
        val fixture=waveFixture(10)
        val sent=AtomicInteger()
        val max=AtomicLong()
        val refuse=AtomicBoolean()
        val range=Regex("""bytes=(\d+)-(\d+)""")
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/synthetic") { call ->
            try {
                val groups=range.matchEntire(call.requestHeaders.getFirst("Range").orEmpty())?.groupValues
                if(groups==null || refuse.get()) {call.sendResponseHeaders(416,-1)}
                else {
                    val start=groups[1].toInt();val end=minOf(groups[2].toInt(),fixture.lastIndex)
                    if(start !in fixture.indices || end<start || end-start+1>65_536)call.sendResponseHeaders(416,-1)
                    else {
                        call.responseHeaders.add("Content-Type","audio/wav")
                        call.responseHeaders.add("ETag","\"synthetic-v1\"")
                        call.responseHeaders.add("Content-Range","bytes $start-$end/${fixture.size}")
                        call.sendResponseHeaders(206,(end-start+1).toLong())
                        max.accumulateAndGet(start.toLong(),::maxOf)
                        sent.addAndGet(end-start+1)
                        call.responseBody.use {it.write(fixture,start,end-start+1)}
                    }
                }
            } finally {call.close()}
        }
        server.start()
        val url="http://127.0.0.1:${server.address.port}/synthetic".toHttpUrl()
        val http=OkHttpClient()
        val first=source("合成流式一","one")
        val fallback=source("合成暂存二","two")
        val staged=AtomicInteger()
        val track=Track("wy-synthetic-range","合成曲","示例歌手",source=MusicSource.WY,songmid="synthetic-range")
        try {
            DesktopSession(silent=true,scripts={listOf(first,fallback)},
                fallback=DesktopSourceFallback(DesktopScriptRuntime()),range={request->
                    if(request.source.id==first.id)DesktopAudioRanges.probe(http,url) else null
                },
                stage={request->
                    staged.incrementAndGet()
                    assertEquals(fallback.id,request.source.id)
                    Files.write(root.resolve("fallback.wav"),fixture)
                },deleteStaged={Files.deleteIfExists(it)}).use { session->
                session.playRows(listOf(track),0).join()
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertEquals(first.name,session.state.value.activeProviderName)
                withTimeout(5000) {while(session.progress.value.positionMs<420)delay(35)}
                assertEquals(0,staged.get())
                val early=sent.get()
                assertTrue(early in 1 until fixture.size,"Before first playback: $early/${fixture.size}")
                session.seek(5850).join()
                withTimeout(5000) {while(session.progress.value.positionMs<6010)delay(35)}
                assertTrue(max.get()>fixture.size/2)
                // Break the later read without changing track. Recovery must retain the queue/identity.
                refuse.set(true)
                session.seek(9250).join()
                withTimeout(7_000) {while(session.state.value.activeProviderName!=fallback.name)delay(40)}
                assertEquals(track.id,session.state.value.currentTrack?.id)
                assertEquals(1,staged.get())
                assertTrue(session.state.value.isPlaying)
                println("PASS real desktop range startup before full synthetic file ($early/${fixture.size} B), seek, and same-song failover")
            }
        } finally {
            server.stop(0)
            http.connectionPool.evictAll()
            root.toFile().deleteRecursively()
        }
        Unit
    }

    @Test fun advancesTwoAuthorizedRangeStreamsWithoutFullStagingOrDuplicateResolution()=runBlocking {
        val encoded=waveFixture(31)
        val first=Track("wy_gapless_stream_first","合成在线北","演示",source=MusicSource.WY,songmid="1001",durationMs=31_000L)
        val next=Track("wy_gapless_stream_next","合成在线南","演示",source=MusicSource.WY,songmid="1002",durationMs=31_000L)
        val transport=source("批准的合成源","gapless")
        val requested=java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>()
        val observed=java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        val workers=java.util.concurrent.Executors.newFixedThreadPool(2)
        server.executor=workers
        for(id in listOf("first","next"))server.createContext("/$id") { call->
            try {
                val pos=Regex("""bytes=(\d+)-(\d+)""").matchEntire(call.requestHeaders.getFirst("Range").orEmpty())
                if(pos==null) {call.sendResponseHeaders(400,-1);return@createContext}
                val start=pos.groupValues[1].toInt()
                val end=minOf(pos.groupValues[2].toInt(),encoded.lastIndex)
                if(start !in encoded.indices || end<start || end-start+1>65_536) {
                    call.sendResponseHeaders(416,-1);return@createContext
                }
                call.responseHeaders.add("Content-Type","audio/wav")
                call.responseHeaders.add("ETag","\"gapless-$id\"")
                call.responseHeaders.add("Content-Range","bytes $start-$end/${encoded.size}")
                call.sendResponseHeaders(206,(end-start+1).toLong())
                observed.computeIfAbsent(id){AtomicInteger()}.addAndGet(end-start+1)
                call.responseBody.use { it.write(encoded,start,end-start+1) }
            } finally {call.close()}
        }
        server.start()
        val client=OkHttpClient()
        try {
            DesktopSession(silent=true,scripts={listOf(transport)},fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                range={candidate->
                    val id=if(candidate.track.id==first.id)"first" else "next"
                    requested.computeIfAbsent(id){AtomicInteger()}.incrementAndGet()
                    DesktopAudioRanges.probe(client,"http://127.0.0.1:${server.address.port}/$id".toHttpUrl())
                },
                stage={error("A gapless preload must never stage an entire remote song.")}).use { session ->
                session.playRows(listOf(first,next),0).join()
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertTrue(session.playingFromRanges())
                withTimeout(4500){while(session.progress.value.positionMs<260)delay(25)}
                assertNull(requested["next"])
                session.seek(25900L).join()
                withTimeout(10_000L){while(session.queuedGaplessTrack()!=next.id)delay(50)}
                assertEquals(first.id,session.state.value.currentTrack?.id)
                assertEquals(1,requested.getValue("next").get())
                assertTrue(observed.getValue("next").get() in 1 until encoded.size)
                withTimeout(10_000L) {
                    while(session.state.value.currentTrack?.id!=next.id || session.progress.value.positionMs<160)delay(50)
                }
                assertTrue(session.state.value.isPlaying && session.playingFromRanges())
                assertEquals(transport.id,session.state.value.activeStreamSourceId)
                assertEquals(1,requested.getValue("first").get())
                assertEquals(1,requested.getValue("next").get())
            }
        } finally {server.stop(0);workers.shutdownNow();client.connectionPool.evictAll()}
    }

    @Test fun slowFirstSourceCannotStarveTheNextAuthorizedSource()=runBlocking {
        val room=Files.createTempDirectory("lx-stalled-source-proof")
        val first=source("合成超时源","timeout")
        val second=source("合成后备源","backup")
        val cancelled=AtomicBoolean()
        val called=CopyOnWriteArrayList<String>()
        try {
            val track=Track("wy-synthetic-timeout","合成超时","合成作者",source=MusicSource.WY,songmid="synthetic-timeout")
            DesktopSession(silent=true,scripts={listOf(first,second)},sourceCandidateTimeoutMs=1_100,
                fallback=DesktopSourceFallback(DesktopScriptRuntime()),stage={candidate ->
                    called.add(candidate.source.name)
                    if(candidate.source.id==first.id) {
                        try {delay(15_000);null} finally {cancelled.set(true)}
                    } else Files.write(room.resolve("fixture.wav"),waveFixture(4))
                },deleteStaged={Files.deleteIfExists(it)}).use {session->
                withTimeout(5_000){session.playRows(listOf(track),0).join()}
                assertEquals(listOf(first.name,second.name),called.toList())
                assertTrue(cancelled.get())
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertEquals(track.id,session.state.value.currentTrack?.id)
                assertEquals(second.name,session.state.value.activeProviderName)
            }
        } finally {room.toFile().deleteRecursively()}
    }

    @Test fun aTransientStreamRecoversTheSameSourceButAnExplicitRefusalDoesNotRetryIt()=runBlocking {
        val root=Files.createTempDirectory("lx-transient-range")
        val fixture=waveFixture(20)
        val first=source("合成当前源","live")
        val secondary=source("合成已授权备用","fallback")
        val nextStatus=AtomicInteger()
        val actualFaults=CopyOnWriteArrayList<Int>()
        val probes=AtomicInteger()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/synthetic") {call->
            try {
                val parts=Regex("bytes=(\\d+)-(\\d+)").matchEntire(call.requestHeaders.getFirst("Range").orEmpty())
                if(parts==null) {call.sendResponseHeaders(400,-1);return@createContext}
                val begin=parts.groupValues[1].toInt()
                val end=minOf(parts.groupValues[2].toInt(),fixture.lastIndex)
                val fault=if(begin>0)nextStatus.getAndSet(0) else 0
                if(fault>0) {
                    actualFaults+=fault
                    call.sendResponseHeaders(fault,-1);return@createContext
                }
                if(begin !in fixture.indices || end<begin) {call.sendResponseHeaders(416,-1);return@createContext}
                call.responseHeaders.add("Content-Type","audio/wav")
                call.responseHeaders.add("ETag","\"synthetic-v1\"")
                call.responseHeaders.add("Content-Range","bytes $begin-$end/${fixture.size}")
                call.sendResponseHeaders(206,(end-begin+1).toLong())
                call.responseBody.use{it.write(fixture,begin,end-begin+1)}
            } finally {call.close()}
        }
        server.start()
        val client=OkHttpClient()
        try {
            val target="http://127.0.0.1:${server.address.port}/synthetic".toHttpUrl()
            val track=Track("wy_transient_synthetic","合成网络恢复","合成歌手",songmid="654")
            val staged=AtomicInteger()
            DesktopSession(silent=true,scripts={listOf(first,secondary)},fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                range={candidate->if(candidate.source.id!=first.id)null else {
                    probes.incrementAndGet();DesktopAudioRanges.probe(client,target)
                }},
                stage={candidate->
                    assertEquals(secondary.id,candidate.source.id)
                    staged.incrementAndGet()
                    Files.write(Files.createTempFile(root,"backup-",".wav"),fixture)
                },deleteStaged={Files.deleteIfExists(it)}).use {session ->
                session.playRows(listOf(track),0).join()
                assertTrue(session.state.value.isPlaying)
                assertEquals(first.id,session.state.value.activeStreamSourceId)
                nextStatus.set(503)
                session.seek(10_000).join()
                withTimeout(8_000) {
                    while(probes.get()<2 || !session.state.value.isPlaying ||
                        session.state.value.activeStreamSourceId!=first.id)delay(25)
                }
                assertEquals(0,staged.get())
                assertEquals(listOf(503),actualFaults.toList())
                nextStatus.set(403)
                session.seek(17_000).join()
                withTimeout(8_000) {
                    while(session.state.value.activeStreamSourceId!=secondary.id || !session.state.value.isPlaying)delay(25)
                }
                assertEquals(2,probes.get(), "An explicit refusal cannot redial the current source.")
                assertEquals(listOf(503,403),actualFaults.toList())
                assertEquals(track.id,session.state.value.currentTrack?.id)
                assertEquals(1,staged.get())
            }
        } finally {
            server.stop(0);client.connectionPool.evictAll();root.toFile().deleteRecursively()
        }
    }

    @Test fun offlineRecoveryResumesOnlySameSongAndSameOutputWhilePlaybackStillWanted()=runBlocking {
        val root=Files.createTempDirectory("lx-offline-range")
        val fixture=waveFixture(20)
        val initial=source("合成离线恢复","resume")
        val online=AtomicBoolean(true)
        val output=java.util.concurrent.atomic.AtomicReference("synthetic-headphones")
        val probes=AtomicInteger()
        val info=object:DesktopConnectivity {
            override fun hasInternet():Boolean=online.get()
            override fun outputFingerprint():String?=output.get()
        }
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/synthetic") {call->
            try {
                if(!online.get()){call.sendResponseHeaders(503,-1);return@createContext}
                val match=Regex("bytes=(\\d+)-(\\d+)").matchEntire(call.requestHeaders.getFirst("Range").orEmpty())
                if(match==null){call.sendResponseHeaders(400,-1);return@createContext}
                val start=match.groupValues[1].toInt()
                val end=minOf(match.groupValues[2].toInt(),fixture.lastIndex)
                if(start !in fixture.indices || end<start){call.sendResponseHeaders(416,-1);return@createContext}
                call.responseHeaders.add("ETag","\"synthetic-offline\"")
                call.responseHeaders.add("Content-Type","audio/wav")
                call.responseHeaders.add("Content-Range","bytes "+start+"-"+end+"/"+fixture.size)
                call.sendResponseHeaders(206,(end-start+1).toLong())
                call.responseBody.use{it.write(fixture,start,end-start+1)}
            } finally {call.close()}
        }
        server.start()
        val client=OkHttpClient()
        try {
            val address=("http://127.0.0.1:"+server.address.port+"/synthetic").toHttpUrl()
            val song=Track("wy_offline_synthetic","合成离线切换","合成乐手",songmid="333")
            suspend fun scenario(action:String) {
                output.set("synthetic-headphones");online.set(true);probes.set(0)
                DesktopSession(silent=true,scripts={listOf(initial)},fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                    connectivity=info,networkCheckMs=75,networkWindowMs=1_500,
                    range={probes.incrementAndGet();DesktopAudioRanges.probe(client,address)}).use {session ->
                    session.playRows(listOf(song),0).join()
                    assertTrue(session.state.value.isPlaying,session.notice.value)
                    online.set(false)
                    session.seek(11_000).join()
                    withTimeout(5_000){
                        while(!session.notice.value.orEmpty().contains("网络连接已中断"))delay(20)
                    }
                    assertFalse(session.state.value.isPlaying)
                    assertEquals(1,probes.get())
                    when(action) {
                        "same" -> {
                            val before=session.progress.value.positionMs
                            session.seek(5500).join()
                            online.set(true)
                            withTimeout(6_000){
                                while(!session.state.value.isPlaying || probes.get()<2)delay(20)
                            }
                            assertEquals(song.id,session.state.value.currentTrack?.id)
                            assertTrue(session.progress.value.positionMs>=5500)
                            assertTrue(before>=0L)
                            assertEquals(2,probes.get())
                        }
                        "device" -> {
                            output.set("synthetic-speakers");online.set(true)
                            withTimeout(5_000){
                                while(!session.notice.value.orEmpty().contains("声音输出设备已改变"))delay(20)
                            }
                            assertFalse(session.state.value.isPlaying)
                            assertEquals(1,probes.get())
                        }
                        "pause" -> {
                            session.toggle().join();online.set(true)
                            delay(350)
                            assertFalse(session.state.value.isPlaying)
                            assertEquals(1,probes.get())
                        }
                    }
                }
            }
            scenario("same")
            scenario("device")
            scenario("pause")
        } finally {server.stop(0);client.connectionPool.evictAll();root.toFile().deleteRecursively()}
    }

    private fun source(name:String,tag:String) = DesktopScript(name,"""
        /** @name $name */
        lx.on(lx.EVENT_NAMES.request, function() { return 'https://audio.synthetic.example/$tag.wav'; });
        lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
    """.trimIndent(),setOf("audio.synthetic.example"))
    private fun waveFixture(seconds:Int):ByteArray {
        val hz=48000;val pcmBytes=seconds*hz*4
        return ByteBuffer.allocate(44+pcmBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+pcmBytes);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(2);putInt(hz);putInt(hz*4);putShort(4);putShort(16)
            put("data".toByteArray());putInt(pcmBytes)
        }.array()
    }
}
