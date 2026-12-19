package com.lxpure.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs
import kotlin.test.*

class NativeKaraokeEngineTest {
    @Test fun decodesSyntheticWavToStereoFloatPcmAt44100() {
        val room = Files.createTempDirectory("lx-karaoke-decode")
        try {
            val wav = room.resolve("合成 输入.wav")
            writeWav(wav, sampleRate = 22050, channels = 1, frames = 22050, sample = 8192.toShort())
            val pcm = room.resolve("输出.pcm")
            NativeKaraokeEngine.decodeToPcm(wav, pcm)
            val bytes = Files.readAllBytes(pcm)
            val frames = bytes.size / (NativeKaraokeEngine.CHANNELS * Float.SIZE_BYTES)
            assertTrue(frames in 44090..44110, "frames=$frames")
            val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            val mid = frames / 2
            for (i in mid until mid + 64) {
                val left = floats[i * 2]
                val right = floats[i * 2 + 1]
                assertEquals(0.25f, left, 0.02f)
                assertEquals(left, right, 0.0001f)
            }
            val mono = room.resolve("人声.pcm")
            NativeKaraokeEngine.decodeToPcm(wav, mono, NativeKaraokeEngine.SAMPLE_RATE, 1)
            assertEquals(frames * 4L, Files.size(mono))
        } finally {
            room.toFile().deleteRecursively()
        }
    }

    @Test fun silentSessionReportsDurationSeekGainsAndPlaybackPosition() {
        val room = Files.createTempDirectory("lx-karaoke-session")
        try {
            val acc = room.resolve("acc.pcm")
            val voc = room.resolve("voc.pcm")
            val frames = NativeKaraokeEngine.SAMPLE_RATE
            writePcm(acc, channels = 2, frames = frames, value = 0.2f)
            writePcm(voc, channels = 2, frames = frames, value = 0.1f)
            NativeKaraokeEngine.open(acc, voc, silent = true).use { session ->
                assertEquals(1000L, session.durationMs())
                assertEquals(0L, session.positionMs())
                assertFalse(session.isPlaying())
                assertTrue(session.seekMs(500))
                assertEquals(500L, session.positionMs())
                assertTrue(session.seekMs(9_999_999))
                assertEquals(1000L, session.positionMs())
                assertTrue(session.seekMs(-5))
                assertEquals(0L, session.positionMs())
                assertTrue(session.seekMs(0))
                session.setGains(0.8f, 0.2f)
                assertTrue(session.outputLatencyMs() >= 0)
                assertEquals(0, session.pollMic(64).size)
                assertTrue(session.play(), "silent playback should start")
                assertTrue(session.isPlaying())
                val deadline = System.nanoTime() + 3_000_000_000L
                while (session.positionMs() < 80 && System.nanoTime() < deadline) Thread.sleep(10)
                assertTrue(session.positionMs() >= 80, "position=${session.positionMs()}")
                assertTrue(session.pause())
                assertFalse(session.isPlaying())
                val paused = session.positionMs()
                Thread.sleep(120)
                assertTrue(abs(session.positionMs() - paused) <= 10)
            }
            NativeKaraokeEngine.open(acc, silent = true).use { session ->
                assertEquals(1000L, session.durationMs())
            }
            val recMono = room.resolve("rec.pcm")
            writePcm(recMono, channels = 1, frames = frames, value = 0.1f)
            NativeKaraokeEngine.openReview(acc, recMono, silent = true).use { review ->
                assertEquals(1000L, review.durationMs())
                review.setMix(0.7f, 1f, offsetMs = 120, reverbWet = 0.35f)
                review.setMix(0.7f, 1f, offsetMs = -80, reverbWet = 0.2f)
                assertTrue(review.seekMs(250))
                assertEquals(250L, review.positionMs())
                assertTrue(review.play())
                assertTrue(review.isPlaying())
                val deadline = System.nanoTime() + 3_000_000_000L
                while (review.positionMs() < 280 && System.nanoTime() < deadline) Thread.sleep(10)
                assertTrue(review.positionMs() >= 280, "position=${review.positionMs()}")
                assertTrue(review.pause())
            }
        } finally {
            room.toFile().deleteRecursively()
        }
    }

    @Test fun defaultOutputDeviceNameIsAvailable() {
        val name = NativeKaraokeEngine.defaultOutputDeviceName()
        println("默认输出设备: $name")
        val available = assertNotNull(name, "无法枚举默认输出设备")
        assertTrue(available.isNotBlank(), "默认播放设备名称不应为空")
    }

    private fun writePcm(path: Path, channels: Int, frames: Int, value: Float) {
        val buffer = ByteBuffer.allocate(frames * channels * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames * channels) { buffer.putFloat(value) }
        Files.write(path, buffer.array())
    }

    private fun writeWav(path: Path, sampleRate: Int, channels: Int, frames: Int, sample: Short) {
        val dataBytes = frames * channels * 2
        val buffer = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        buffer.putInt(36 + dataBytes)
        buffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        buffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        buffer.putInt(16)
        buffer.putShort(1.toShort())
        buffer.putShort(channels.toShort())
        buffer.putInt(sampleRate)
        buffer.putInt(sampleRate * channels * 2)
        buffer.putShort((channels * 2).toShort())
        buffer.putShort(16.toShort())
        buffer.put("data".toByteArray(Charsets.US_ASCII))
        buffer.putInt(dataBytes)
        repeat(frames * channels) { buffer.putShort(sample) }
        Files.write(path, buffer.array())
    }
}
