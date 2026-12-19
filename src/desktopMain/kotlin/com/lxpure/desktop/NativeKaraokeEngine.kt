package com.lxpure.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString

internal interface NativeKaraokeApi : Library {
    fun lx_karaoke_decode_to_pcm(inputPath: String, outPcmPath: String, targetSampleRate: Int, targetChannels: Int): Int
    fun lx_karaoke_open(accPcmPath: String, vocPcmPath: String, recOutPcmPath: String, enableMic: Int, silent: Int): Pointer?
    fun lx_karaoke_open_review(accPcmPath: String, recMonoPcmPath: String, silent: Int): Pointer?
    fun lx_karaoke_play(handle: Pointer): Int
    fun lx_karaoke_pause(handle: Pointer): Int
    fun lx_karaoke_seek_ms(handle: Pointer, ms: Long): Int
    fun lx_karaoke_position_ms(handle: Pointer): Long
    fun lx_karaoke_duration_ms(handle: Pointer): Long
    fun lx_karaoke_is_playing(handle: Pointer): Int
    fun lx_karaoke_set_gains(handle: Pointer, accGain: Float, vocGain: Float)
    fun lx_karaoke_set_review_mix(handle: Pointer, accGain: Float, recGain: Float, offsetMs: Int, reverbWet: Float)
    fun lx_karaoke_poll_mic(handle: Pointer, outBuf: FloatArray, maxFrames: Int): Int
    fun lx_karaoke_get_output_latency_ms(handle: Pointer): Int
    fun lx_karaoke_default_output_device(outName: ByteArray, capacity: Int): Int
    fun lx_karaoke_close(handle: Pointer)
}

internal object NativeKaraokeRuntime {
    private val libraryPath: Path by lazy {
        val library = System.mapLibraryName("lxaudio")
        val fromPackage = System.getProperty("compose.application.resources.dir")
            ?.let { Path.of(it).resolve(library) }
        val fromBuild = Path.of("build", "native", library)
        sequenceOf(fromPackage, fromBuild).filterNotNull().firstOrNull { Files.isRegularFile(it) }
            ?: error("找不到本机音频组件")
    }
    val api: NativeKaraokeApi by lazy {
        Native.load(libraryPath.absolutePathString(), NativeKaraokeApi::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
    }
}

internal object NativeKaraokeEngine {
    const val SAMPLE_RATE = 44100
    const val CHANNELS = 2

    private val api: NativeKaraokeApi get() = NativeKaraokeRuntime.api

    fun decodeToPcm(input: Path, outPcm: Path, targetSampleRate: Int = SAMPLE_RATE, targetChannels: Int = CHANNELS) {
        require(Files.isRegularFile(input)) { "音频文件不存在" }
        val code = api.lx_karaoke_decode_to_pcm(
            input.absolutePathString(), outPcm.absolutePathString(), targetSampleRate, targetChannels)
        check(code == 0) { "无法将音频解码为 PCM（错误码 $code）" }
    }

    fun open(
        accPcm: Path,
        vocPcm: Path? = null,
        recOutPcm: Path? = null,
        enableMic: Boolean = false,
        silent: Boolean = false,
    ): NativeKaraokeSession {
        val handle = api.lx_karaoke_open(
            accPcm.absolutePathString(),
            vocPcm?.absolutePathString() ?: "",
            recOutPcm?.absolutePathString() ?: "",
            if (enableMic) 1 else 0,
            if (silent) 1 else 0,
        ) ?: error("无法打开 K 歌双轨播放设备")
        return NativeKaraokeSession(api, handle)
    }

    fun openReview(accPcm: Path, recMonoPcm: Path? = null, silent: Boolean = false): NativeKaraokeReviewSession {
        val handle = api.lx_karaoke_open_review(
            accPcm.absolutePathString(),
            recMonoPcm?.absolutePathString() ?: "",
            if (silent) 1 else 0,
        ) ?: error("无法打开试听混音引擎")
        return NativeKaraokeReviewSession(api, handle)
    }

    fun defaultOutputDeviceName(): String? {
        val buffer = ByteArray(512)
        if (api.lx_karaoke_default_output_device(buffer, buffer.size) != 0) return null
        val end = buffer.indexOf(0.toByte())
        val length = if (end < 0) buffer.size else end
        return String(buffer, 0, length, Charsets.UTF_8)
    }
}

internal class NativeKaraokeSession internal constructor(
    private val api: NativeKaraokeApi,
    handle: Pointer,
) : AutoCloseable {
    private var handle: Pointer? = handle

    @Synchronized fun durationMs(): Long = handle?.let(api::lx_karaoke_duration_ms) ?: 0L
    @Synchronized fun positionMs(): Long = handle?.let(api::lx_karaoke_position_ms) ?: 0L
    @Synchronized fun isPlaying(): Boolean = handle?.let { api.lx_karaoke_is_playing(it) != 0 } ?: false
    @Synchronized fun outputLatencyMs(): Int = handle?.let(api::lx_karaoke_get_output_latency_ms) ?: 0
    @Synchronized fun play(): Boolean = handle?.let { api.lx_karaoke_play(it) == 0 } ?: false
    @Synchronized fun pause(): Boolean = handle?.let { api.lx_karaoke_pause(it) == 0 } ?: false
    @Synchronized fun seekMs(ms: Long): Boolean = handle?.let { api.lx_karaoke_seek_ms(it, ms.coerceAtLeast(0L)) == 0 } ?: false

    @Synchronized fun setGains(accGain: Float, vocalGain: Float) {
        handle?.let { api.lx_karaoke_set_gains(it, accGain, vocalGain) }
    }

    @Synchronized fun pollMic(out: FloatArray, maxFrames: Int = out.size): Int {
        val current = handle ?: return 0
        if (maxFrames <= 0) return 0
        return api.lx_karaoke_poll_mic(current, out, maxFrames.coerceAtMost(out.size))
    }

    @Synchronized fun pollMic(maxFrames: Int): FloatArray {
        if (maxFrames <= 0) return FloatArray(0)
        val buffer = FloatArray(maxFrames)
        val read = pollMic(buffer, maxFrames)
        return if (read > 0) buffer.copyOf(read) else FloatArray(0)
    }

    @Synchronized override fun close() {
        val current = handle ?: return
        handle = null
        api.lx_karaoke_close(current)
    }
}

internal class NativeKaraokeReviewSession internal constructor(
    private val api: NativeKaraokeApi,
    handle: Pointer,
) : AutoCloseable {
    private var handle: Pointer? = handle

    @Synchronized fun durationMs(): Long = handle?.let(api::lx_karaoke_duration_ms) ?: 0L
    @Synchronized fun positionMs(): Long = handle?.let(api::lx_karaoke_position_ms) ?: 0L
    @Synchronized fun isPlaying(): Boolean = handle?.let { api.lx_karaoke_is_playing(it) != 0 } ?: false
    @Synchronized fun play(): Boolean = handle?.let { api.lx_karaoke_play(it) == 0 } ?: false
    @Synchronized fun pause(): Boolean = handle?.let { api.lx_karaoke_pause(it) == 0 } ?: false
    @Synchronized fun seekMs(ms: Long): Boolean = handle?.let { api.lx_karaoke_seek_ms(it, ms.coerceAtLeast(0L)) == 0 } ?: false

    @Synchronized fun setMix(accGain: Float, recGain: Float, offsetMs: Int = 0, reverbWet: Float = 0f) {
        handle?.let { api.lx_karaoke_set_review_mix(it, accGain, recGain, offsetMs, reverbWet) }
    }

    @Synchronized override fun close() {
        val current = handle ?: return
        handle = null
        api.lx_karaoke_close(current)
    }
}
