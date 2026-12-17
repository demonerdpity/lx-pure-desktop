package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*
import kotlinx.coroutines.*

class DesktopManualSourceParityTest {
    @Test fun explicitSwitchStaysOnOldAudioUntilStrictlySelectedSourceDecodes()=runBlocking {
        val directory=Files.createTempDirectory("lx-manual-source-fixture")
        try {
            val fixture=Path.of("build/native/24-bit-fixture.flac")
            val track=Track("wy_manual","合成换源曲","合成歌手",source=MusicSource.WY,songmid="123")
            fun source(name:String,url:String)=DesktopScript(name,"""
                /** @name $name */
                lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/$url.flac';});
                lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
            """.trimIndent(),setOf("audio.synthetic.example"))
            val first=source("当前音源","a")
            val denied=source("准备失败","b")
            val alternate=source("后来可用","c")
            val attempts=CopyOnWriteArrayList<String>()
            val badStarted=CompletableDeferred<Unit>()
            val okayStarted=CompletableDeferred<Unit>()
            DesktopSession(silent=true,scripts={listOf(first,denied,alternate)},fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                stage={ item ->
                    attempts+=item.source.id
                    when(item.source.id) {
                        denied.id->{badStarted.complete(Unit);delay(1000);null}
                        alternate.id->{okayStarted.complete(Unit);delay(650);Files.copy(fixture,Files.createTempFile(directory,"swap-",".audio"),StandardCopyOption.REPLACE_EXISTING)}
                        else->Files.copy(fixture,Files.createTempFile(directory,"current-",".audio"),StandardCopyOption.REPLACE_EXISTING)
                    }
                },deleteStaged={Files.deleteIfExists(it)}).use { player ->
                player.playRows(listOf(track),0).join()
                assertTrue(player.state.value.isPlaying,player.notice.value)
                val before=player.progress.value.positionMs
                val failing=player.trySource(denied.id)
                withTimeout(3500){badStarted.await()}
                delay(400)
                assertTrue(player.state.value.isPlaying)
                assertEquals(first.id,player.state.value.activeStreamSourceId)
                assertTrue(player.progress.value.positionMs>before)
                failing.join()
                assertEquals(listOf(first.id,denied.id),attempts.toList())
                assertTrue(player.state.value.isPlaying)
                assertEquals(first.id,player.state.value.activeStreamSourceId)
                val oldPos=player.progress.value.positionMs
                val succeeding=player.trySource(alternate.id)
                withTimeout(3500){okayStarted.await()}
                assertEquals(first.id,player.state.value.activeStreamSourceId)
                succeeding.join()
                assertEquals(alternate.id,player.state.value.activeStreamSourceId)
                assertTrue(player.state.value.isPlaying)
                assertTrue(player.progress.value.positionMs>=oldPos)
                assertEquals(track.id,player.state.value.currentTrack?.id)
            }
        } finally {directory.toFile().deleteRecursively()}
    }

    @Test fun automaticSwapCanTryAnotherMatchedPlatformInTheSameAuthorizedScript()=runBlocking {
        val directory=Files.createTempDirectory("lx-same-script-platform")
        try {
            val fixture=Path.of("build/native/24-bit-fixture.flac")
            val alternate=Track("tx_alternate","相同合成歌曲","相同歌手",source=MusicSource.TX,songmid="syntheticAlt")
            val initial=Track("wy_main","相同合成歌曲","相同歌手",source=MusicSource.WY,songmid="499",alternates=listOf(alternate))
            val source=DesktopScript("同源多平台","""
                /** @name 同源多平台 */
                lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/test.flac';});
                lx.send(lx.EVENT_NAMES.inited,{sources:{
                  wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]},
                  tx:{type:"music",actions:["musicUrl"],qualitys:["flac"]}
                }});
            """.trimIndent(),setOf("audio.synthetic.example"))
            val attempts=CopyOnWriteArrayList<MusicSource>()
            DesktopSession(silent=true,scripts={listOf(source)},fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                stage={item->
                    attempts+=item.track.source
                    Files.copy(fixture,Files.createTempFile(directory,"swap-",".audio"),StandardCopyOption.REPLACE_EXISTING)
                },deleteStaged={Files.deleteIfExists(it)}).use { player ->
                player.playRows(listOf(initial),0).join()
                assertTrue(player.state.value.isPlaying)
                player.trySource(null).join()
                assertEquals(listOf(MusicSource.WY,MusicSource.TX),attempts.toList())
                assertEquals(initial.id,player.state.value.currentTrack?.id)
                assertTrue(player.state.value.isPlaying)
            }
        } finally {directory.toFile().deleteRecursively()}
    }
}
