package com.lxpure.music.core.karaoke

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.lxpure.music.core.userapi.desktopSystemProxySelector
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh
import kotlin.system.exitProcess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

private const val MDX_N_FFT = 6144
private const val MDX_DIM_F = 3072
private const val MDX_DIM_T = 256
private const val MDX_HOP = 1024
private const val MDX_OVERLAP_FRAMES = 32
private const val MDX_COMPENSATE = 1.035f
private const val MDX_EDGE_TRIM = MDX_N_FFT - MDX_HOP
private const val LIMIT_THRESHOLD = 0.88
private const val LIMIT_CEILING = 0.95
private const val STEREO_F32_FRAME_BYTES = 8
private const val FLUSH_BLOCK_FRAMES = 4096

/**
 * Mixed-radix Cooley-Tukey FFT for N = 6144 = 3 x 2048:
 * three radix-2 2048-point FFTs plus a 3-point DFT. Reuses scratch buffers.
 */
internal class Fft6144Plan {
    private val cosTbl = DoubleArray(1024) { cos(2.0 * PI * it / 2048.0) }
    private val sinTbl = DoubleArray(1024) { sin(2.0 * PI * it / 2048.0) }
    private val bitRev = IntArray(2048) { i ->
        var x = i
        var r = 0
        repeat(11) {
            r = (r shl 1) or (x and 1)
            x = x shr 1
        }
        r
    }
    private val twRe = Array(2) { DoubleArray(2048) }
    private val twIm = Array(2) { DoubleArray(2048) }
    private val w3Re = Array(3) { DoubleArray(3) }
    private val w3Im = Array(3) { DoubleArray(3) }
    private val workRe = Array(3) { DoubleArray(2048) }
    private val workIm = Array(3) { DoubleArray(2048) }
    private val bRe = DoubleArray(3)
    private val bIm = DoubleArray(3)

    init {
        for (n1 in 1..2) {
            for (k2 in 0 until 2048) {
                val angle = 2.0 * PI * n1 * k2 / MDX_N_FFT
                twRe[n1 - 1][k2] = cos(angle)
                twIm[n1 - 1][k2] = -sin(angle)
            }
        }
        for (k1 in 0 until 3) {
            for (n1 in 0 until 3) {
                val angle = 2.0 * PI * ((n1 * k1) % 3) / 3.0
                w3Re[k1][n1] = cos(angle)
                w3Im[k1][n1] = -sin(angle)
            }
        }
    }

    fun forward(real: DoubleArray, imag: DoubleArray) = transform(real, imag, inverse = false)

    fun inverse(real: DoubleArray, imag: DoubleArray) = transform(real, imag, inverse = true)

    private fun transform(real: DoubleArray, imag: DoubleArray, inverse: Boolean) {
        require(real.size == MDX_N_FFT && imag.size == MDX_N_FFT) {
            "FFT length must be $MDX_N_FFT"
        }
        for (n1 in 0 until 3) {
            val wr = workRe[n1]
            val wi = workIm[n1]
            var idx = n1
            for (n2 in 0 until 2048) {
                wr[n2] = real[idx]
                wi[n2] = imag[idx]
                idx += 3
            }
            fft2048(wr, wi, inverse)
        }
        // Forward tables store exp(-i*theta); inverse conjugates the twiddles.
        val twSign = if (inverse) -1.0 else 1.0
        for (k2 in 0 until 2048) {
            bRe[0] = workRe[0][k2]
            bIm[0] = workIm[0][k2]
            for (n in 1 until 3) {
                val ar = workRe[n][k2]
                val ai = workIm[n][k2]
                val wr = twRe[n - 1][k2]
                val wi = twIm[n - 1][k2] * twSign
                bRe[n] = ar * wr - ai * wi
                bIm[n] = ar * wi + ai * wr
            }
            for (k1 in 0 until 3) {
                var sr = 0.0
                var si = 0.0
                for (n in 0 until 3) {
                    val wr = w3Re[k1][n]
                    val wi = w3Im[k1][n] * twSign
                    val br = bRe[n]
                    val bi = bIm[n]
                    sr += br * wr - bi * wi
                    si += br * wi + bi * wr
                }
                real[k2 + 2048 * k1] = sr
                imag[k2 + 2048 * k1] = si
            }
        }
        if (inverse) {
            val scale = 1.0 / MDX_N_FFT
            for (i in 0 until MDX_N_FFT) {
                real[i] *= scale
                imag[i] *= scale
            }
        }
    }

    private fun fft2048(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until 2048) {
            val j = bitRev[i]
            if (j > i) {
                val tr = re[i]
                re[i] = re[j]
                re[j] = tr
                val ti = im[i]
                im[i] = im[j]
                im[j] = ti
            }
        }
        val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= 2048) {
            val half = len ushr 1
            val step = 2048 / len
            var i = 0
            while (i < 2048) {
                var j = 0
                var k = 0
                while (j < half) {
                    val wr = cosTbl[k]
                    val wi = sinTbl[k] * sign
                    val a = i + j
                    val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    val ur = re[a]
                    val ui = im[a]
                    re[b] = ur - xr
                    im[b] = ui - xi
                    re[a] = ur + xr
                    im[a] = ui + xi
                    j++
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}

private val sharedFft6144Plan: ThreadLocal<Fft6144Plan> = ThreadLocal.withInitial { Fft6144Plan() }

internal fun fft6144(real: DoubleArray, imag: DoubleArray) {
    require(real.size == MDX_N_FFT && imag.size == MDX_N_FFT) { "fft6144 expects $MDX_N_FFT samples" }
    sharedFft6144Plan.get().forward(real, imag)
}

internal fun ifft6144(real: DoubleArray, imag: DoubleArray) {
    require(real.size == MDX_N_FFT && imag.size == MDX_N_FFT) { "ifft6144 expects $MDX_N_FFT samples" }
    sharedFft6144Plan.get().inverse(real, imag)
}

/**
 * Runs `UVR-MDX-NET-Inst_HQ_3.onnx` separation on interleaved stereo float32 PCM.
 * The model predicts the instrumental stem; vocals are computed as mix - acc.
 * Streams chunk-by-chunk so a full song is never resident in memory.
 */
internal fun runLocalMdxSeparation(
    origPcmFile: Path,
    accOutFile: Path,
    vocOutFile: Path,
    modelPath: Path,
    threads: Int,
    onProgress: (Int) -> Unit,
) {
    require(Files.isRegularFile(origPcmFile)) { "原始 PCM 文件不存在：$origPcmFile" }
    require(Files.isRegularFile(modelPath)) { "本机 AI 模型不存在：$modelPath" }
    val totalSamples = Files.size(origPcmFile) / STEREO_F32_FRAME_BYTES
    accOutFile.toAbsolutePath().parent?.let { Files.createDirectories(it) }
    vocOutFile.toAbsolutePath().parent?.let { Files.createDirectories(it) }

    val pad = MDX_N_FFT / 2
    val hop = MDX_HOP
    val dimT = MDX_DIM_T
    val overlapFrames = min(MDX_OVERLAP_FRAMES, dimT / 4)
    val step = maxOf(1, dimT - overlapFrames)
    val fadeLen = ((overlapFrames - 1) * hop + MDX_N_FFT - 2 * MDX_EDGE_TRIM).coerceAtLeast(1)
    val maxSpan = (dimT - 1) * hop + MDX_N_FFT
    val totalFrames = 1L + totalSamples / hop

    val window = DoubleArray(MDX_N_FFT) { 0.5 - 0.5 * cos(2.0 * PI * it / MDX_N_FFT) }
    val windowSq = DoubleArray(MDX_N_FFT) { window[it] * window[it] }
    val fft = Fft6144Plan()

    val env = OrtEnvironment.getEnvironment()
    val options = OrtSession.SessionOptions()
    val session = try {
        options.setIntraOpNumThreads(threads.coerceAtLeast(1))
        options.setInterOpNumThreads(1)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        options.setCPUArenaAllocator(false)
        options.setMemoryPatternOptimization(false)
        env.createSession(modelPath.toAbsolutePath().toString(), options)
    } finally {
        runCatching { options.close() }
    }
    try {
        val inputName = session.inputNames.first()
        val tensorData = FloatArray(4 * MDX_DIM_F * MDX_DIM_T)
        val frameRe = DoubleArray(MDX_N_FFT)
        val frameIm = DoubleArray(MDX_N_FFT)
        val fullRe = DoubleArray(MDX_N_FFT)
        val fullIm = DoubleArray(MDX_N_FFT)
        val left = FloatArray(maxSpan)
        val right = FloatArray(maxSpan)
        val localL = DoubleArray(maxSpan)
        val localR = DoubleArray(maxSpan)
        val norm = DoubleArray(maxSpan)
        val pendingL = DoubleArray(maxSpan)
        val pendingR = DoubleArray(maxSpan)
        val pendingW = DoubleArray(maxSpan)
        var pendingCount = 0
        var pendingAbsStart = 0L

        val readBytes = ByteArray(maxSpan * STEREO_F32_FRAME_BYTES)
        val readBuffer = ByteBuffer.wrap(readBytes).order(ByteOrder.LITTLE_ENDIAN)
        val flushOrigBytes = ByteArray(FLUSH_BLOCK_FRAMES * STEREO_F32_FRAME_BYTES)
        val flushOrigBuffer = ByteBuffer.wrap(flushOrigBytes).order(ByteOrder.LITTLE_ENDIAN)
        val flushAccBytes = ByteArray(FLUSH_BLOCK_FRAMES * STEREO_F32_FRAME_BYTES)
        val flushAccBuffer = ByteBuffer.wrap(flushAccBytes).order(ByteOrder.LITTLE_ENDIAN)
        val flushVocBytes = ByteArray(FLUSH_BLOCK_FRAMES * STEREO_F32_FRAME_BYTES)
        val flushVocBuffer = ByteBuffer.wrap(flushVocBytes).order(ByteOrder.LITTLE_ENDIAN)

        FileChannel.open(origPcmFile, StandardOpenOption.READ).use { origChannel ->
            FileOutputStream(accOutFile.toFile()).buffered(64 * 1024).use { accOut ->
                FileOutputStream(vocOutFile.toFile()).buffered(64 * 1024).use { vocOut ->
                    var f0 = 0L
                    var first = true
                    while (true) {
                        val fc = min(dimT.toLong(), totalFrames - f0).toInt().coerceAtLeast(1)
                        val last = f0 + fc >= totalFrames
                        val spanLen = (fc - 1) * hop + MDX_N_FFT
                        val origLo = f0 * hop - pad

                        java.util.Arrays.fill(left, 0, spanLen, 0f)
                        java.util.Arrays.fill(right, 0, spanLen, 0f)
                        val srcLo = maxOf(0L, origLo)
                        val srcHi = minOf(totalSamples, origLo + spanLen)
                        if (srcHi > srcLo) {
                            val framesToRead = (srcHi - srcLo).toInt()
                            val wantBytes = framesToRead * STEREO_F32_FRAME_BYTES
                            readBuffer.clear()
                            readBuffer.limit(wantBytes)
                            var pos = srcLo * STEREO_F32_FRAME_BYTES
                            while (readBuffer.hasRemaining()) {
                                val read = origChannel.read(readBuffer, pos)
                                if (read < 0) break
                                pos += read
                            }
                            val gotFrames = readBuffer.position() / STEREO_F32_FRAME_BYTES
                            readBuffer.position(0)
                            readBuffer.limit(gotFrames * STEREO_F32_FRAME_BYTES)
                            val dstOffset = (srcLo - origLo).toInt()
                            for (i in 0 until gotFrames) {
                                left[dstOffset + i] = readBuffer.float
                                right[dstOffset + i] = readBuffer.float
                            }
                        }

                        java.util.Arrays.fill(tensorData, 0f)
                        for (t in 0 until fc) {
                            val base = t * hop
                            for (ch in 0..1) {
                                val src = if (ch == 0) left else right
                                for (n in 0 until MDX_N_FFT) {
                                    frameRe[n] = src[base + n] * window[n]
                                    frameIm[n] = 0.0
                                }
                                fft.forward(frameRe, frameIm)
                                val realBase = (ch * 2) * MDX_DIM_F * MDX_DIM_T
                                val imagBase = (ch * 2 + 1) * MDX_DIM_F * MDX_DIM_T
                                for (k in 0 until MDX_DIM_F) {
                                    tensorData[realBase + k * MDX_DIM_T + t] = frameRe[k].toFloat()
                                    tensorData[imagBase + k * MDX_DIM_T + t] = frameIm[k].toFloat()
                                }
                            }
                        }
                        java.util.Arrays.fill(localL, 0, spanLen, 0.0)
                        java.util.Arrays.fill(localR, 0, spanLen, 0.0)
                        java.util.Arrays.fill(norm, 0, spanLen, 0.0)

                        OnnxTensor.createTensor(
                            env,
                            java.nio.FloatBuffer.wrap(tensorData),
                            longArrayOf(1, 4, MDX_DIM_F.toLong(), MDX_DIM_T.toLong()),
                        ).use { inputTensor ->
                            session.run(mapOf(inputName to inputTensor)).use { outputs ->
                                val outValue = outputs.get(0)
                                    ?: throw IllegalStateException("本机 AI 模型未返回输出")
                                val outTensor = outValue as OnnxTensor
                                val outBuffer = outTensor.floatBuffer
                                for (t in 0 until fc) {
                                    val base = t * hop
                                    for (n in 0 until MDX_N_FFT) norm[base + n] += windowSq[n]
                                }
                                for (t in 0 until fc) {
                                    val base = t * hop
                                    for (ch in 0..1) {
                                        java.util.Arrays.fill(fullRe, 0.0)
                                        java.util.Arrays.fill(fullIm, 0.0)
                                        val realBase = (ch * 2) * MDX_DIM_F * MDX_DIM_T
                                        val imagBase = (ch * 2 + 1) * MDX_DIM_F * MDX_DIM_T
                                        for (k in 0 until MDX_DIM_F) {
                                            val vr = outBuffer.get(realBase + k * MDX_DIM_T + t) * MDX_COMPENSATE
                                            val vi = outBuffer.get(imagBase + k * MDX_DIM_T + t) * MDX_COMPENSATE
                                            fullRe[k] = vr.toDouble()
                                            fullIm[k] = vi.toDouble()
                                            if (k > 0) {
                                                fullRe[MDX_N_FFT - k] = vr.toDouble()
                                                fullIm[MDX_N_FFT - k] = -vi.toDouble()
                                            }
                                        }
                                        fft.inverse(fullRe, fullIm)
                                        val dst = if (ch == 0) localL else localR
                                        for (n in 0 until MDX_N_FFT) {
                                            dst[base + n] += fullRe[n] * window[n]
                                        }
                                    }
                                }
                            }
                        }
                        var steadyNorm = 0.0
                        for (i in 0 until spanLen) {
                            if (norm[i] > steadyNorm) steadyNorm = norm[i]
                        }
                        if (steadyNorm <= 0.0) steadyNorm = 1.0
                        for (i in 0 until spanLen) {
                            val divisor = if (norm[i] >= steadyNorm * 0.5) norm[i] else maxOf(steadyNorm, 1e-8)
                            localL[i] /= divisor
                            localR[i] /= divisor
                        }

                        val trimStart = if (first) 0 else MDX_EDGE_TRIM
                        val trimEnd = if (last) 0 else MDX_EDGE_TRIM
                        val localLo = maxOf(0L, -origLo, trimStart.toLong()).toInt()
                        val localHi = minOf(
                            spanLen.toLong(),
                            totalSamples - origLo,
                            (spanLen - trimEnd).toLong(),
                        )
                            .coerceAtLeast(0L)
                            .toInt()
                        val chunkAbsStart = origLo + localLo
                        val chunkAbsEnd = origLo + localHi
                        if (chunkAbsEnd > chunkAbsStart) {
                            if (pendingCount > 0 && chunkAbsStart > pendingAbsStart) {
                                val flushCount = minOf(
                                    chunkAbsStart - pendingAbsStart,
                                    pendingCount.toLong(),
                                ).toInt()
                                flushPendingOutputs(
                                    origChannel,
                                    accOut,
                                    vocOut,
                                    pendingL,
                                    pendingR,
                                    pendingW,
                                    pendingAbsStart,
                                    flushCount,
                                    flushOrigBuffer,
                                    flushAccBuffer,
                                    flushVocBuffer,
                                    flushAccBytes,
                                    flushVocBytes,
                                )
                                val remain = pendingCount - flushCount
                                if (remain > 0) {
                                    System.arraycopy(pendingL, flushCount, pendingL, 0, remain)
                                    System.arraycopy(pendingR, flushCount, pendingR, 0, remain)
                                    System.arraycopy(pendingW, flushCount, pendingW, 0, remain)
                                }
                                pendingCount = remain
                                pendingAbsStart += flushCount
                            }
                            if (pendingCount == 0) pendingAbsStart = chunkAbsStart
                            val newNeeded = (chunkAbsEnd - pendingAbsStart).toInt()
                            if (newNeeded > pendingCount) {
                                java.util.Arrays.fill(pendingL, pendingCount, newNeeded, 0.0)
                                java.util.Arrays.fill(pendingR, pendingCount, newNeeded, 0.0)
                                java.util.Arrays.fill(pendingW, pendingCount, newNeeded, 0.0)
                                pendingCount = newNeeded
                            }
                            val validEnd = spanLen - trimEnd
                            val fadeOutStart = validEnd - fadeLen
                            for (i in localLo until localHi) {
                                var weight = 1.0
                                if (!first && i < trimStart + fadeLen) {
                                    val j = i - trimStart
                                    weight *= 0.5 - 0.5 * cos(PI * (j + 0.5) / fadeLen)
                                }
                                if (!last && i >= fadeOutStart) {
                                    val j = i - fadeOutStart
                                    weight *= 0.5 + 0.5 * cos(PI * (j + 0.5) / fadeLen)
                                }
                                val p = i - localLo
                                pendingL[p] += localL[i] * weight
                                pendingR[p] += localR[i] * weight
                                pendingW[p] += weight
                            }
                        }
                        if (last && pendingCount > 0) {
                            flushPendingOutputs(
                                origChannel,
                                accOut,
                                vocOut,
                                pendingL,
                                pendingR,
                                pendingW,
                                pendingAbsStart,
                                pendingCount,
                                flushOrigBuffer,
                                flushAccBuffer,
                                flushVocBuffer,
                                flushAccBytes,
                                flushVocBytes,
                            )
                            pendingCount = 0
                        }

                        val fraction = if (last) 1.0 else min(1.0, (f0 + fc) / totalFrames.toDouble())
                        onProgress((fraction * 90.0).roundToInt().coerceIn(0, 90))
                        first = false
                        if (last) break
                        f0 += step
                    }
                }
            }
        }
    } finally {
        runCatching { session.close() }
    }
}

private fun flushPendingOutputs(
    origChannel: FileChannel,
    accOut: java.io.OutputStream,
    vocOut: java.io.OutputStream,
    pendingL: DoubleArray,
    pendingR: DoubleArray,
    pendingW: DoubleArray,
    startAbs: Long,
    count: Int,
    origBuffer: ByteBuffer,
    accBuffer: ByteBuffer,
    vocBuffer: ByteBuffer,
    accBytes: ByteArray,
    vocBytes: ByteArray,
) {
    var done = 0
    while (done < count) {
        val n = min(FLUSH_BLOCK_FRAMES, count - done)
        val wantBytes = n * STEREO_F32_FRAME_BYTES
        origBuffer.clear()
        origBuffer.limit(wantBytes)
        var pos = (startAbs + done) * STEREO_F32_FRAME_BYTES
        while (origBuffer.hasRemaining()) {
            val read = origChannel.read(origBuffer, pos)
            if (read < 0) break
            pos += read
        }
        val gotFrames = origBuffer.position() / STEREO_F32_FRAME_BYTES
        origBuffer.position(0)
        origBuffer.limit(gotFrames * STEREO_F32_FRAME_BYTES)
        accBuffer.clear()
        vocBuffer.clear()
        for (i in 0 until n) {
            val origLeft = if (i < gotFrames) origBuffer.float else 0f
            val origRight = if (i < gotFrames) origBuffer.float else 0f
            val p = done + i
            val weight = pendingW[p]
            val rawAccLeft = if (weight > 1e-8) pendingL[p] / weight else 0.0
            val rawAccRight = if (weight > 1e-8) pendingR[p] / weight else 0.0
            accBuffer.putFloat(softLimit(rawAccLeft))
            accBuffer.putFloat(softLimit(rawAccRight))
            vocBuffer.putFloat(softLimit(origLeft.toDouble() - rawAccLeft))
            vocBuffer.putFloat(softLimit(origRight.toDouble() - rawAccRight))
        }
        accOut.write(accBytes, 0, wantBytes)
        vocOut.write(vocBytes, 0, wantBytes)
        done += n
    }
}

private fun softLimit(sample: Double): Float {
    if (!sample.isFinite()) return 0f
    val magnitude = abs(sample)
    if (magnitude <= LIMIT_THRESHOLD) return sample.toFloat()
    val headroom = LIMIT_CEILING - LIMIT_THRESHOLD
    val limited = LIMIT_THRESHOLD + headroom * tanh((magnitude - LIMIT_THRESHOLD) / headroom)
    return (if (sample < 0.0) -limited else limited).toFloat()
}

// ---------------- Independent subprocess entry point ----------------

private val workerJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * Child-process entry point invoked by [KaraokeLocalAiRunner.separateInSubprocess]:
 * args = origPcmPath accOutPath vocOutPath pitchJsonOutPath modelPath threads.
 */
fun main(args: Array<String>) {
    runKaraokeAiWorkerCli(args)
}

internal fun runKaraokeAiWorkerCli(args: Array<String>) {
    val stdout = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")
    val stderr = PrintStream(FileOutputStream(FileDescriptor.err), true, "UTF-8")
    fun emitProgress(percent: Int, message: String) {
        stdout.println("PROGRESS ${percent.coerceIn(0, 100)} $message")
        stdout.flush()
    }
    try {
        require(args.size >= 6) {
            "用法：KaraokeLocalAiWorkerKt <origPcm> <accOut> <vocOut> <pitchJsonOut> <modelPath> <threads>"
        }
        val origPcm = Path.of(args[0])
        val accOut = Path.of(args[1])
        val vocOut = Path.of(args[2])
        val pitchJsonOut = Path.of(args[3])
        val modelPath = Path.of(args[4])
        val threads = args[5].toIntOrNull()?.coerceAtLeast(1)
            ?: KaraokeLocalAiRunner.recommendedThreads()
        accOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        vocOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        pitchJsonOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        runLocalMdxSeparation(origPcm, accOut, vocOut, modelPath, threads) { percent ->
            emitProgress(percent.coerceIn(0, 90), "AI 人声分离中…")
        }
        val pitchTrack = extractLocalPitchTrack(vocOut, channels = 2)
        Files.writeString(pitchJsonOut, workerJson.encodeToString(pitchTrack), Charsets.UTF_8)
        emitProgress(100, "就绪")
        exitProcess(0)
    } catch (error: Throwable) {
        stderr.println("ERROR ${error.message ?: error.javaClass.simpleName}")
        error.printStackTrace(stderr)
        stderr.flush()
        exitProcess(1)
    }
}

object KaraokeLocalAiRunner {
    val MODEL_DOWNLOAD_URLS = listOf(
        "https://hf-mirror.com/seanghay/uvr_models/resolve/main/UVR-MDX-NET-Inst_HQ_3.onnx",
        "https://huggingface.co/seanghay/uvr_models/resolve/main/UVR-MDX-NET-Inst_HQ_3.onnx",
    )

    private const val MIN_MODEL_SIZE_BYTES = 50L * 1024L * 1024L
    private const val MODEL_PART_SUFFIX = ".part"

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(desktopSystemProxySelector)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.MINUTES)
            .build()
    }

    fun recommendedThreads(): Int =
        (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 12)

    fun hardwareEstimateText(): String {
        val cores = Runtime.getRuntime().availableProcessors()
        val threads = recommendedThreads()
        val lowSeconds = ceil(210.0 / threads).toInt().coerceAtLeast(10)
        val highSeconds = ceil(330.0 / threads).toInt().coerceAtLeast(lowSeconds + 5)
        return "检测到本机 $cores 逻辑核（默认使用 $threads 线程）· 约 $lowSeconds–$highSeconds 秒/首 · " +
            "按需下载约 64MB 模型，独立子进程运行，算完即释放内存"
    }

    fun isModelReady(modelPath: Path): Boolean =
        runCatching {
            Files.isRegularFile(modelPath) && Files.size(modelPath) >= MIN_MODEL_SIZE_BYTES
        }.getOrDefault(false)

    suspend fun ensureModelDownloaded(
        modelPath: Path,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        if (isModelReady(modelPath)) return
        val parentJob = currentCoroutineContext()[Job]
        withContext(Dispatchers.IO) {
            Files.createDirectories(modelPath.toAbsolutePath().parent)
            val partPath = modelPath.resolveSibling(modelPath.fileName.toString() + MODEL_PART_SUFFIX)
            var lastError: Throwable? = null
            for (url in MODEL_DOWNLOAD_URLS) {
                runCatching { Files.deleteIfExists(partPath) }
                try {
                    downloadModelFile(url, partPath, parentJob, onProgress)
                    parentJob?.ensureActive()
                    val size = Files.size(partPath)
                    if (size < MIN_MODEL_SIZE_BYTES) {
                        throw IllegalStateException("本机 AI 模型文件不完整（${size / 1024 / 1024} MB）")
                    }
                    val head = Files.newInputStream(partPath).use { it.readNBytes(128) }
                    val headText = String(head, Charsets.UTF_8).trimStart()
                    if (headText.startsWith("<")) {
                        throw IllegalStateException("本机 AI 模型下载返回了 HTML 页面")
                    }
                    try {
                        Files.move(
                            partPath,
                            modelPath,
                            StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING,
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(partPath, modelPath, StandardCopyOption.REPLACE_EXISTING)
                    }
                    lastError = null
                    break
                } catch (cancel: CancellationException) {
                    runCatching { Files.deleteIfExists(partPath) }
                    throw cancel
                } catch (error: Throwable) {
                    runCatching { Files.deleteIfExists(partPath) }
                    lastError = error
                }
            }
            lastError?.let { throw it }
        }
    }

    private suspend fun downloadModelFile(
        url: String,
        partPath: Path,
        parentJob: Job?,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        val request = Request.Builder()
            .url(url)
            .build()
        var lastPercent = -1
        downloadClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("本机 AI 模型下载失败（HTTP ${response.code}）")
            }
            val body = response.body ?: throw IllegalStateException("本机 AI 模型下载响应为空")
            val totalBytes = body.contentLength().takeIf { it > 0L } ?: 66_000_000L
            var downloaded = 0L
            body.byteStream().use { input ->
                FileOutputStream(partPath.toFile()).buffered(64 * 1024).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        parentJob?.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val fraction = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                        val percent = (fraction * 100).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            onProgress("下载本机 AI 模型…", fraction)
                        }
                    }
                }
            }
        }
    }

    suspend fun separateInSubprocess(
        origPcm: Path,
        accOut: Path,
        vocOut: Path,
        pitchJsonOut: Path,
        modelPath: Path,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        require(Files.isRegularFile(origPcm)) { "原始 PCM 文件不存在：$origPcm" }
        require(Files.isRegularFile(modelPath)) { "本机 AI 模型不存在：$modelPath" }
        accOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        vocOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        pitchJsonOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }

        val workerArgs = listOf(
            origPcm.toAbsolutePath().toString(),
            accOut.toAbsolutePath().toString(),
            vocOut.toAbsolutePath().toString(),
            pitchJsonOut.toAbsolutePath().toString(),
            modelPath.toAbsolutePath().toString(),
            recommendedThreads().toString(),
        )
        val javaExe = resolveJavaExecutable()
        val command = if (javaExe != null) {
            val classPath = System.getProperty("java.class.path").orEmpty()
            require(classPath.isNotBlank()) { "无法获取运行类路径" }
            listOf(
                javaExe,
                "-Xmx640m",
                "-cp",
                classPath,
                "com.lxpure.music.core.karaoke.KaraokeLocalAiWorkerKt",
            ) + workerArgs
        } else {
            val currentExe = ProcessHandle.current().info().command().orElse(null)
            require(!currentExe.isNullOrBlank()) { "无法定位本机 AI 子进程可执行文件" }
            listOf(currentExe, "--karaoke-ai-worker") + workerArgs
        }
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val parentJob = currentCoroutineContext()[Job]
        val cancellationHandle = parentJob?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { process.destroyForcibly() }
        }
        try {
            withContext(Dispatchers.IO) {
                val tail = ArrayDeque<String>()
                try {
                    process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.startsWith("PROGRESS ")) {
                                val rest = line.removePrefix("PROGRESS ").trim()
                                val space = rest.indexOf(' ')
                                val percent = if (space > 0) rest.substring(0, space).toIntOrNull() else null
                                val message = if (space > 0) rest.substring(space + 1) else rest
                                if (percent != null) {
                                    onProgress(message, (percent / 100f).coerceIn(0f, 1f))
                                }
                            } else if (line.isNotBlank()) {
                                tail.addLast(line)
                                if (tail.size > 20) tail.removeFirst()
                            }
                        }
                    }
                } catch (io: IOException) {
                    ensureActive()
                    throw io
                }
                val exitCode = process.waitFor()
                ensureActive()
                if (exitCode != 0) {
                    val detail = tail.joinToString(" | ").take(400)
                    throw IllegalStateException("本机 AI 子进程异常退出（代码 $exitCode）${if (detail.isBlank()) "" else "：$detail"}")
                }
            }
            listOf(accOut, vocOut, pitchJsonOut).forEach { file ->
                if (!Files.isRegularFile(file) || Files.size(file) <= 0L) {
                    throw IllegalStateException("本机 AI 子进程未生成输出：$file")
                }
            }
        } catch (cancel: CancellationException) {
            process.destroyForcibly()
            throw cancel
        } finally {
            cancellationHandle?.dispose()
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun resolveJavaExecutable(): String? {
        val javaHome = System.getProperty("java.home").orEmpty()
        if (javaHome.isNotBlank()) {
            val candidate = Path.of(javaHome, "bin", "java.exe")
            if (Files.isRegularFile(candidate)) return candidate.toString()
        }
        return null
    }
}
