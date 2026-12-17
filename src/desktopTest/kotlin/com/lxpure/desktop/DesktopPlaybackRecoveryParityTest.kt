package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.*

class DesktopPlaybackRecoveryParityTest {
    @Test fun usesThePhoneThresholdsAndNeverRejectsProvidedLocalAudio() {
        val p=DesktopPlaybackRecoveryPolicy
        assertTrue(p.isSuspectedPreviewOrTruncatedDuration(180_000,30_000,false))
        assertFalse(p.isSuspectedPreviewOrTruncatedDuration(180_000,30_000,true))
        assertFalse(p.isSuspectedPreviewOrTruncatedDuration(70_000,30_000,false))
        assertFalse(p.isSuspectedPreviewOrTruncatedDuration(180_000,74_000+2_000,false))
        assertFalse(p.isSuspectedPreviewOrTruncatedDuration(180_000,0,false))
        assertTrue(p.isPrematureTruncatedEof(180_000,170_000,65_000,false))
        assertFalse(p.isPrematureTruncatedEof(180_000,170_000,169_000,false))
        assertFalse(p.isPrematureTruncatedEof(180_000,170_000,65_000,true))
        assertFalse(p.isPrematureTruncatedEof(40_000,45_000,20_000,false))
    }

    @Test fun realPlaybackAndOfflineDownloadRejectTrialClipAndUseOnlyAuthorizedFullAudio()=runBlocking {
        val root=Files.createTempDirectory("lx-preview-reject-proof")
        try {
            val song=Track("wy_synthetic_preview","合成全曲","合成乐手",source=MusicSource.WY,songmid="611",durationMs=110_000)
            val preview=source("只返回试听素材","short")
            val complete=source("授权完整合成音频","full")
            val attempted=mutableListOf<String>()
            fun staged(id:String,folder:Path):Path {
                attempted+=id
                return Files.write(Files.createTempFile(folder,"synthetic-",".audio"),
                    wave(if(id==preview.id) 6 else 110))
            }
            val resolver=DesktopSourceFallback(DesktopScriptRuntime())
            DesktopSession(silent=true,scripts={listOf(preview,complete)},fallback=resolver,
                stage={staged(it.source.id,root)},deleteStaged={Files.deleteIfExists(it)}).use {player ->
                player.playRows(listOf(song),0).join()
                assertTrue(player.state.value.isPlaying,player.notice.value)
                assertEquals(complete.id,player.state.value.activeStreamSourceId)
                assertEquals(song.id,player.state.value.currentTrack?.id)
                assertTrue(player.state.value.durationMs in 109_900..110_100)
                player.trySource(preview.id).join()
                assertEquals(complete.id,player.state.value.activeStreamSourceId)
                assertTrue(player.state.value.isPlaying)
            }
            assertEquals(listOf(preview.id,complete.id,preview.id),attempted)
            attempted.clear()
            DesktopDownloads(root.resolve("downloads"),scripts={listOf(preview,complete)},resolver=resolver,
                fetch={candidate,folder,_->staged(candidate.source.id,folder)}).use { download ->
                download.enqueue(song,AudioQuality.FLAC).join()
                assertEquals(listOf(preview.id,complete.id),attempted)
                assertEquals(DownloadStatus.COMPLETED,download.records.value.single().status)
                NativeSoundEngine(silent=true).use {device ->
                    val completeFile=assertNotNull(download.available(song))
                    assertTrue(device.open(completeFile) in 109_900..110_100)
                }
            }
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun naturalEndSkipsOneUnavailableOnlineTrackOnlyWithKnownAuthorizedSource()=runBlocking {
        val room=Files.createTempDirectory("lx-auto-skip-fixture")
        try {
            val script=source("已授权合成队列源","playable")
            val first=Track("wy_first","第一首","合成歌手",songmid="100")
            val missing=Track("wy_missing","不可播放","合成歌手",songmid="200")
            val next=Track("wy_next","下一首","合成歌手",songmid="300")
            val attempted=java.util.concurrent.CopyOnWriteArrayList<String>()
            val network=object:DesktopConnectivity {
                override fun hasInternet()=true
                override fun outputFingerprint()="synthetic"
            }
            DesktopSession(silent=true,connectivity=network,scripts={listOf(script)},
                fallback=DesktopSourceFallback(DesktopScriptRuntime()),stage={candidate->
                    attempted+=candidate.track.id
                    if(candidate.track.id==missing.id)null else
                        Files.write(Files.createTempFile(room,"auto-",".wav"),wave(if(candidate.track.id==first.id)1 else 5))
                },deleteStaged={Files.deleteIfExists(it)}).use {player ->
                player.playRows(listOf(first,missing,next),0).join()
                assertTrue(player.state.value.isPlaying)
                kotlinx.coroutines.withTimeout(7_000){
                    while(player.state.value.currentTrack?.id!=next.id || !player.state.value.isPlaying)
                        kotlinx.coroutines.delay(25)
                }
                assertEquals(listOf(first.id,missing.id,next.id),attempted.toList())
                assertEquals(3,player.state.value.queue.size)
            }
        } finally {room.toFile().deleteRecursively()}
    }

    @Test fun androidSleepDeadlineCancelsAnInFlightAuthorizedSourceBeforeItCanPlay()=runBlocking {
        val started=kotlinx.coroutines.CompletableDeferred<Unit>()
        val closed=kotlinx.coroutines.CompletableDeferred<Unit>()
        val fixture=source("只用合成授权解析","slow")
        val song=Track("wy_synthetic_slow","合成等待源","合成作者",songmid="801")
        DesktopSession(silent=true,scripts={listOf(fixture)},sleepMinuteMs=2_500L,
            fallback=DesktopSourceFallback(DesktopScriptRuntime()),stage={
                started.complete(Unit)
                try {kotlinx.coroutines.delay(20_000L);null}
                finally {closed.complete(Unit)}
            }).use{player->
            player.sleep(1).join()
            val opening=player.playRows(listOf(song),0)
            kotlinx.coroutines.withTimeout(7_000L){started.await()}
            kotlinx.coroutines.withTimeout(7_000L){closed.await();opening.join()}
            kotlinx.coroutines.withTimeout(7_000L) {
                player.notice.first {it=="睡眠定时已到，已暂停播放"}
            }
            assertTrue(opening.isCancelled)
            assertFalse(player.state.value.isPlaying)
            assertFalse(player.state.value.isBuffering)
            assertNull(player.progress.value.sleepTimerRemainingMs)
        }
    }

    private fun source(name:String,tag:String)=DesktopScript(name,"""
        /** @name $name */
        lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/$tag.wav';});
        lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
    """.trimIndent(),setOf("audio.synthetic.example"))

    private fun wave(seconds:Int):ByteArray {
        val hz=8000;val bytes=seconds*hz*2
        return ByteBuffer.allocate(44+bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray());putInt(36+bytes);put("WAVEfmt ".toByteArray());putInt(16)
            putShort(1);putShort(1);putInt(hz);putInt(hz*2);putShort(2);putShort(16)
            put("data".toByteArray());putInt(bytes)
        }.array()
    }
}
