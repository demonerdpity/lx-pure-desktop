package com.lxpure.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class DesktopOutputRouteTest {
    @Test fun simulatedDeviceLossPausesRealLocalPlaybackUntilExplicitPlay()=runBlocking {
        val directory=Files.createTempDirectory("lx-route-parity")
        val samples=8*16000
        val wave=ByteBuffer.allocate(samples*2+44).order(LITTLE_ENDIAN)
        wave.put("RIFF".encodeToByteArray()).putInt(wave.capacity()-8)
            .put("WAVEfmt ".encodeToByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
            .put("data".encodeToByteArray()).putInt(samples*2)
        repeat(samples){wave.putShort((if(it%23<10)500 else -500).toShort())}
        val file=Files.write(directory.resolve("合成耳机音频.wav"),wave.array())
        val route=AtomicBoolean(false)
        try {
            DesktopSession(silent=true,routeFixture={route.getAndSet(false)}).use {session->
                session.open(listOf(file))
                assertTrue(session.state.value.isPlaying)
                withTimeout(4500){while(session.progress.value.positionMs<150)delay(30)}
                val current=session.state.value.currentTrack?.id
                val position=session.progress.value.positionMs
                route.set(true)
                withTimeout(4500){while(session.state.value.isPlaying)delay(30)}
                assertEquals(current,session.state.value.currentTrack?.id)
                assertTrue(session.progress.value.positionMs>=position)
                assertTrue(session.notice.value.orEmpty().contains("播放设备变化"))
                val paused=session.progress.value.positionMs
                delay(500)
                assertFalse(session.state.value.isPlaying)
                assertEquals(paused,session.progress.value.positionMs)
                session.setPlayingFromSystem(true).join()
                withTimeout(4500){while(session.progress.value.positionMs<paused+120)delay(40)}
                assertEquals(current,session.state.value.currentTrack?.id)
                assertTrue(session.state.value.isPlaying)
            }
        } finally {directory.toFile().deleteRecursively()}
    }
}
