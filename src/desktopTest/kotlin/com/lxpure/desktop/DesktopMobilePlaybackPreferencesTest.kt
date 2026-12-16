package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DesktopMobilePlaybackPreferencesTest {
    @Test fun disablingCrossPlatformKeepsSamePlatformFailoverAndReenablingAllowsVerifiedAlternates() {
        val directory=Files.createTempDirectory("lx-source-choice")
        try {
            val fixture=Path.of("build/native/24-bit-fixture.flac")
            val primary=Track("wy_main","相同合成曲","同一乐手",source=MusicSource.WY,songmid="1001")
            val alternate=Track("tx_alt","相同合成曲","同一乐手",source=MusicSource.TX,songmid="txalt")
            fun script(name:String,site:String,tag:String) = DesktopScript(name,"""
                /** @name $name */
                lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/$tag.flac';});
                lx.send(lx.EVENT_NAMES.inited,{sources:{$site:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
            """.trimIndent(),setOf("audio.synthetic.example"))
            val failing=script("同平台不可用","wy","lead")
            val same=script("同平台备用","wy","same")
            val other=script("跨平台备用","tx","alt")
            val calls=mutableListOf<String>()
            val lookup=AtomicInteger()
            val store=DesktopPlaybackStore(directory.resolve("profile"))
            var allowSame=true
            DesktopSession(silent=true,store=store,scripts={listOf(failing,same,other)},alternateLookup={
                lookup.incrementAndGet();listOf(alternate)
            },fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                stage={candidate->
                    calls.add(candidate.source.id)
                    if(candidate.source.id==failing.id || (!allowSame && candidate.source.id==same.id)) null
                    else Files.copy(fixture,Files.createTempFile(directory,"staging-",".audio"),java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                },deleteStaged={Files.deleteIfExists(it)}).use { session ->
                runBlocking {
                    session.setAutomaticCrossPlatform(false).join()
                    session.playRows(listOf(primary),0).join()
                    assertTrue(session.state.value.isPlaying,session.notice.value)
                    assertEquals(same.name,session.state.value.activeProviderName)
                    assertEquals(listOf(failing.id,same.id),calls)
                    assertEquals(0,lookup.get())
                    assertFalse(store.load().automaticCrossPlatform)
                    allowSame=false
                    session.playRows(listOf(primary),0).join()
                    assertFalse(session.state.value.isPlaying)
                    assertEquals(0,lookup.get())
                    session.setAutomaticCrossPlatform(true).join()
                    session.playRows(listOf(primary),0).join()
                    assertEquals(1,lookup.get())
                    assertTrue(session.state.value.isPlaying,session.notice.value)
                    assertEquals(other.name,session.state.value.activeProviderName)
                    assertEquals(primary.id,session.state.value.currentTrack?.id)
                    assertTrue(store.load().automaticCrossPlatform)
                }
            }
        } finally {directory.toFile().deleteRecursively()}
    }

    @Test fun startupIsSilentByDefaultAndOnlyExplicitOptInRestartsAtSavedPosition() {
        val directory=Files.createTempDirectory("lx-start-mode")
        try {
            val track=assertNotNull(LocalMusicReader.track(Path.of("build/native/24-bit-fixture.flac"))).copy(durationMs=8_000)
            val store=DesktopPlaybackStore(directory)
            store.save(DesktopPlaybackProfile(local=listOf(track),queue=listOf(track),queueIndex=0,resumeMs=1900,
                repeatMode=RepeatMode.SINGLE_LOOP))
            DesktopSession(silent=true,store=store).use { session ->
                runBlocking {
                    assertNull(session.applyStartupPlayback())
                    assertFalse(session.state.value.isPlaying)
                    assertEquals(1900L,session.progress.value.positionMs)
                    assertEquals(RepeatMode.SINGLE_LOOP,session.state.value.repeatMode)
                    session.repeat().join()
                    assertEquals(RepeatMode.LIST_LOOP,store.load().repeatMode)
                    session.setNoAutoStart(false).join()
                    assertFalse(session.state.value.isPlaying)
                }
            }
            DesktopSession(silent=true,store=store).use { restored ->
                runBlocking {
                    assertNotNull(restored.applyStartupPlayback()).join()
                    assertTrue(restored.state.value.isPlaying,restored.notice.value)
                    assertNull(restored.applyStartupPlayback())
                    assertEquals(RepeatMode.LIST_LOOP,restored.state.value.repeatMode)
                    withTimeout(4000) {while(restored.progress.value.positionMs<2200)delay(25)}
                }
            }
        } finally {directory.toFile().deleteRecursively()}
    }
}
