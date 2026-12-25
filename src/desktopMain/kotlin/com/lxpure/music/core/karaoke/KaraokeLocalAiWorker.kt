package com.lxpure.music.core.karaoke

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.lxpure.music.core.userapi.desktopSystemProxySelector
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.PrintStream
import java.nio.ByteBuffer
import java.nio.FloatBuffer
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
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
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

private const val MDX_N_FFT = 5120
private const val MDX_DIM_F = 2048
private const val MDX_DIM_T = 256
private const val MDX_HOP = 1024
private const val MDX_OVERLAP_FRAMES = 32
private const val MDX_COMPENSATE = 1.025f
private const val MDX_EDGE_TRIM = MDX_N_FFT - MDX_HOP
private const val LIMIT_THRESHOLD = 0.88
private const val LIMIT_CEILING = 0.95
private const val STEREO_F32_FRAME_BYTES = 8
private const val FLUSH_BLOCK_FRAMES = 4096

private const val CREPE_SAMPLE_RATE = 16000
private const val CREPE_FRAME_SIZE = 1024
private const val CREPE_BINS = 360
private const val CREPE_BATCH_SIZE = 256
private const val CREPE_MIN_FRAME_RMS = 0.012f
private const val CREPE_VOICING_THRESHOLD = 0.52f
private const val CREPE_MIN_HZ = 65.0
private const val CREPE_MAX_HZ = 1100.0
private const val CREPE_BIN_OFFSET = 1997.3794084376191

/**
 * Mixed-radix Cooley-Tukey FFT for N = 5120 = 5 x 1024:
 * five radix-2 1024-point FFTs plus a 5-point DFT. Reuses scratch buffers.
 */
internal class Fft5120Plan {
    private val cosTbl = DoubleArray(512) { cos(2.0 * PI * it / 1024.0) }
    private val sinTbl = DoubleArray(512) { sin(2.0 * PI * it / 1024.0) }
    private val bitRev = IntArray(1024) { i ->
        var x = i
        var r = 0
        repeat(10) {
            r = (r shl 1) or (x and 1)
            x = x shr 1
        }
        r
    }
    private val twRe = Array(4) { DoubleArray(1024) }
    private val twIm = Array(4) { DoubleArray(1024) }
    private val w5Re = Array(5) { DoubleArray(5) }
    private val w5Im = Array(5) { DoubleArray(5) }
    private val workRe = Array(5) { DoubleArray(1024) }
    private val workIm = Array(5) { DoubleArray(1024) }
    private val bRe = DoubleArray(5)
    private val bIm = DoubleArray(5)

    init {
        for (n1 in 1..4) {
            for (k2 in 0 until 1024) {
                val angle = 2.0 * PI * n1 * k2 / MDX_N_FFT
                twRe[n1 - 1][k2] = cos(angle)
                twIm[n1 - 1][k2] = -sin(angle)
            }
        }
        for (k1 in 0 until 5) {
            for (n1 in 0 until 5) {
                val angle = 2.0 * PI * ((n1 * k1) % 5) / 5.0
                w5Re[k1][n1] = cos(angle)
                w5Im[k1][n1] = -sin(angle)
            }
        }
    }

    fun forward(real: DoubleArray, imag: DoubleArray) = transform(real, imag, inverse = false)

    fun inverse(real: DoubleArray, imag: DoubleArray) = transform(real, imag, inverse = true)

    private fun transform(real: DoubleArray, imag: DoubleArray, inverse: Boolean) {
        require(real.size == MDX_N_FFT && imag.size == MDX_N_FFT) {
            "FFT length must be $MDX_N_FFT"
        }
        for (n1 in 0 until 5) {
            val wr = workRe[n1]
            val wi = workIm[n1]
            var idx = n1
            for (n2 in 0 until 1024) {
                wr[n2] = real[idx]
                wi[n2] = imag[idx]
                idx += 5
            }
            fft1024(wr, wi, inverse)
        }
        // Forward tables store exp(-i*theta); inverse conjugates the twiddles.
        val twSign = if (inverse) -1.0 else 1.0
        for (k2 in 0 until 1024) {
            bRe[0] = workRe[0][k2]
            bIm[0] = workIm[0][k2]
            for (n in 1 until 5) {
                val ar = workRe[n][k2]
                val ai = workIm[n][k2]
                val wr = twRe[n - 1][k2]
                val wi = twIm[n - 1][k2] * twSign
                bRe[n] = ar * wr - ai * wi
                bIm[n] = ar * wi + ai * wr
            }
            for (k1 in 0 until 5) {
                var sr = 0.0
                var si = 0.0
                for (n in 0 until 5) {
                    val wr = w5Re[k1][n]
                    val wi = w5Im[k1][n] * twSign
                    val br = bRe[n]
                    val bi = bIm[n]
                    sr += br * wr - bi * wi
                    si += br * wi + bi * wr
                }
                real[k2 + 1024 * k1] = sr
                imag[k2 + 1024 * k1] = si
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

    private fun fft1024(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        for (i in 0 until 1024) {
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
        while (len <= 1024) {
            val half = len ushr 1
            val step = 1024 / len
            var i = 0
            while (i < 1024) {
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

private val sharedFft5120Plan: ThreadLocal<Fft5120Plan> = ThreadLocal.withInitial { Fft5120Plan() }

internal fun fft5120(real: DoubleArray, imag: DoubleArray) {
    require(real.size == MDX_N_FFT && imag.size == MDX_N_FFT) { "fft5120 expects $MDX_N_FFT samples" }
    sharedFft5120Plan.get().forward(real, imag)
}

internal fun ifft5120(real: DoubleArray, imag: DoubleArray) {
    require(real.size == MDX_N_FFT && imag.size == MDX_N_FFT) { "ifft5120 expects $MDX_N_FFT samples" }
    sharedFft5120Plan.get().inverse(real, imag)
}

internal interface MdxSpectralModel {
    fun infer(input: FloatArray, consume: (FloatBuffer) -> Unit)
}

/**
 * 覆盖 [0, totalSamples) 全部样本所需的最大帧下标 + 1。
 * 帧 k 的窗支撑为 [k*hop - nFft/2, k*hop + nFft/2]（k>=0），
 * 最后一个与信号相交的帧满足 k*hop - pad < totalSamples，
 * 因此帧数 = ceil((totalSamples + pad) / hop)。
 */
internal fun mdxTotalFrames(
    totalSamples: Long,
    nFft: Int = MDX_N_FFT,
    hop: Int = MDX_HOP,
): Long {
    if (totalSamples <= 0L || nFft <= 0 || hop <= 0) return 0L
    val pad = nFft / 2
    return (totalSamples + pad + hop - 1L) / hop
}

internal class OrtMdxSpectralModel(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
    private val inputName: String,
    private val dimF: Int = MDX_DIM_F,
    private val dimT: Int = MDX_DIM_T,
) : MdxSpectralModel {
    override fun infer(input: FloatArray, consume: (FloatBuffer) -> Unit) {
        OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(input),
            longArrayOf(1, 4, dimF.toLong(), dimT.toLong()),
        ).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { outputs ->
                val outValue = outputs.get(0)
                    ?: throw IllegalStateException("本机 AI 模型未返回输出")
                val outTensor = outValue as OnnxTensor
                consume(outTensor.floatBuffer)
            }
        }
    }
}

/**
 * Runs `UVR-MDX-NET-Inst_Main.onnx` separation on interleaved stereo float32 PCM.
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
    if (totalSamples <= 0L) {
        FileOutputStream(accOutFile.toFile()).close()
        FileOutputStream(vocOutFile.toFile()).close()
        onProgress(90)
        return
    }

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
        val model = OrtMdxSpectralModel(env, session, inputName)
        runMdxSeparationPipeline(
            origPcmFile = origPcmFile,
            accOutFile = accOutFile,
            vocOutFile = vocOutFile,
            totalSamples = totalSamples,
            model = model,
            onProgress = onProgress,
        )
    } finally {
        runCatching { session.close() }
    }
}

internal fun runMdxSeparationPipeline(
    origPcmFile: Path,
    accOutFile: Path,
    vocOutFile: Path,
    totalSamples: Long,
    model: MdxSpectralModel,
    compensate: Float = MDX_COMPENSATE,
    onProgress: (Int) -> Unit,
) {
    accOutFile.toAbsolutePath().parent?.let { Files.createDirectories(it) }
    vocOutFile.toAbsolutePath().parent?.let { Files.createDirectories(it) }
    if (totalSamples <= 0L) {
        FileOutputStream(accOutFile.toFile()).close()
        FileOutputStream(vocOutFile.toFile()).close()
        onProgress(90)
        return
    }
    val pad = MDX_N_FFT / 2
    val hop = MDX_HOP
    val dimT = MDX_DIM_T
    val overlapFrames = min(MDX_OVERLAP_FRAMES, dimT / 4)
    val step = maxOf(1, dimT - overlapFrames)
    val fadeLen = ((overlapFrames - 1) * hop + MDX_N_FFT - 2 * MDX_EDGE_TRIM).coerceAtLeast(1)
    val maxSpan = (dimT - 1) * hop + MDX_N_FFT
    val totalFrames = mdxTotalFrames(totalSamples)

    val window = DoubleArray(MDX_N_FFT) { 0.5 - 0.5 * cos(2.0 * PI * it / MDX_N_FFT) }
    val windowSq = DoubleArray(MDX_N_FFT) { window[it] * window[it] }
    val fft = Fft5120Plan()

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

                    model.infer(tensorData) { outBuffer ->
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
                                    val vr = outBuffer.get(realBase + k * MDX_DIM_T + t) * compensate
                                    val vi = outBuffer.get(imagBase + k * MDX_DIM_T + t) * compensate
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

// ---------------- CREPE Small pitch track v3 ----------------

internal fun downmixAndResampleTo16k(vocPcmPath: Path, sampleRate: Int): FloatArray {
    val totalFrames = Files.size(vocPcmPath) / STEREO_F32_FRAME_BYTES
    if (totalFrames <= 0L) return FloatArray(0)
    val mono = FloatArray(totalFrames.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    val readBytes = ByteArray(FLUSH_BLOCK_FRAMES * STEREO_F32_FRAME_BYTES)
    val readBuffer = ByteBuffer.wrap(readBytes).order(ByteOrder.LITTLE_ENDIAN)
    var written = 0
    FileInputStream(vocPcmPath.toFile()).buffered(64 * 1024).use { input ->
        while (written < mono.size) {
            val wantFrames = min(FLUSH_BLOCK_FRAMES, mono.size - written)
            val wantBytes = wantFrames * STEREO_F32_FRAME_BYTES
            var total = 0
            while (total < wantBytes) {
                val read = input.read(readBytes, total, wantBytes - total)
                if (read < 0) break
                total += read
            }
            val frames = total / STEREO_F32_FRAME_BYTES
            if (frames <= 0) break
            readBuffer.clear()
            for (i in 0 until frames) {
                val left = readBuffer.float
                val right = readBuffer.float
                mono[written + i] = (left + right) * 0.5f
            }
            written += frames
            if (total < wantBytes) break
        }
    }
    if (written <= 0) return FloatArray(0)

    val taps = 31
    val half = taps / 2
    val cutoff = 0.45 * CREPE_SAMPLE_RATE / sampleRate
    val kernel = DoubleArray(taps) { index ->
        val n = index - half
        val sinc = if (n == 0) 2.0 * cutoff else sin(2.0 * PI * cutoff * n) / (PI * n)
        val window = 0.5 - 0.5 * cos(2.0 * PI * index / (taps - 1))
        sinc * window
    }
    val kernelSum = kernel.sum()
    if (kernelSum != 0.0) {
        for (i in kernel.indices) kernel[i] /= kernelSum
    }
    val filtered = FloatArray(written)
    for (i in 0 until written) {
        var sum = 0.0
        for (k in 0 until taps) {
            val source = i + k - half
            if (source in 0 until written) sum += mono[source] * kernel[k]
        }
        filtered[i] = sum.toFloat()
    }

    val ratio = sampleRate.toDouble() / CREPE_SAMPLE_RATE
    val outCount = if (written <= 1) written else ((written - 1) / ratio).toInt() + 1
    val down = FloatArray(outCount)
    for (j in 0 until outCount) {
        val position = j * ratio
        val index = position.toInt()
        if (index >= written) break
        val fraction = (position - index).toFloat()
        val first = filtered[index]
        val second = if (index + 1 < written) filtered[index + 1] else first
        down[j] = first + (second - first) * fraction
    }
    return down
}

private fun fillCrepeInputFrame(
    mono: FloatArray,
    frameIndex: Int,
    hopSamples: Int,
    halfFrame: Int,
    out: FloatArray,
    offset: Int,
) {
    val start = frameIndex * hopSamples - halfFrame
    var mean = 0.0
    for (n in 0 until CREPE_FRAME_SIZE) {
        val index = start + n
        val value = if (index in mono.indices) mono[index] else 0f
        out[offset + n] = value
        mean += value
    }
    val meanValue = (mean / CREPE_FRAME_SIZE).toFloat()
    var variance = 0.0
    for (n in 0 until CREPE_FRAME_SIZE) {
        val centered = out[offset + n] - meanValue
        out[offset + n] = centered
        variance += centered * centered
    }
    val std = sqrt(variance / CREPE_FRAME_SIZE).toFloat().coerceAtLeast(1e-6f)
    for (n in 0 until CREPE_FRAME_SIZE) {
        out[offset + n] = out[offset + n] / std
    }
}

private fun viterbiSaliencePath(
    rows: Array<FloatArray?>,
    startFrame: Int,
    endFrame: Int,
    validStart: Int,
    validEnd: Int,
): IntArray {
    val states = validEnd - validStart + 1
    val frameCount = endFrame - startFrame
    val backPointers = IntArray(frameCount * states)
    var previous = DoubleArray(states)
    var current = DoubleArray(states)
    val firstRow = rows[startFrame] ?: return IntArray(frameCount)
    for (state in 0 until states) {
        previous[state] = ln(firstRow[validStart + state].toDouble() + 1e-6)
    }
    val prefixMax = DoubleArray(states)
    val prefixArg = IntArray(states)
    val suffixMax = DoubleArray(states)
    val suffixArg = IntArray(states)
    for (frame in 1 until frameCount) {
        val row = rows[startFrame + frame] ?: continue
        prefixMax[0] = previous[0]
        prefixArg[0] = 0
        for (state in 1 until states) {
            if (previous[state] > prefixMax[state - 1]) {
                prefixMax[state] = previous[state]
                prefixArg[state] = state
            } else {
                prefixMax[state] = prefixMax[state - 1]
                prefixArg[state] = prefixArg[state - 1]
            }
        }
        suffixMax[states - 1] = previous[states - 1]
        suffixArg[states - 1] = states - 1
        for (state in states - 2 downTo 0) {
            if (previous[state] > suffixMax[state + 1]) {
                suffixMax[state] = previous[state]
                suffixArg[state] = state
            } else {
                suffixMax[state] = suffixMax[state + 1]
                suffixArg[state] = suffixArg[state + 1]
            }
        }
        val pointerOffset = frame * states
        for (state in 0 until states) {
            val low = maxOf(0, state - 12)
            val high = minOf(states - 1, state + 12)
            var bestScore = Double.NEGATIVE_INFINITY
            var bestPrevious = state
            for (candidate in low..high) {
                if (previous[candidate] > bestScore) {
                    bestScore = previous[candidate]
                    bestPrevious = candidate
                }
            }
            if (low > 0 && prefixMax[low - 1] - 4.0 > bestScore) {
                bestScore = prefixMax[low - 1] - 4.0
                bestPrevious = prefixArg[low - 1]
            }
            if (high < states - 1 && suffixMax[high + 1] - 4.0 > bestScore) {
                bestScore = suffixMax[high + 1] - 4.0
                bestPrevious = suffixArg[high + 1]
            }
            current[state] = ln(row[validStart + state].toDouble() + 1e-6) + bestScore
            backPointers[pointerOffset + state] = bestPrevious
        }
        val swap = previous
        previous = current
        current = swap
    }
    var best = 0
    for (state in 1 until states) {
        if (previous[state] > previous[best]) best = state
    }
    val path = IntArray(frameCount)
    path[frameCount - 1] = best
    for (frame in frameCount - 1 downTo 1) {
        best = backPointers[frame * states + best]
        path[frame - 1] = best
    }
    return path
}

// Match the server's 64 ms Hann window and 10 dB harmonic power margin.
// Goertzel avoids allocating an FFT or rounding the candidate to a bin.
internal fun rejectInstrumentBleed(
    notes: MutableList<Float?>, vocals: FloatArray, backing: FloatArray, hop: Int, offset: Int = 0,
) {
    val window = DoubleArray(1024) { 0.5 - 0.5 * cos(2 * PI * it / 1023) }
    val limit = min(vocals.size, backing.size)
    for (i in notes.indices) {
        val midi = notes[i] ?: continue
        val start = i * hop + offset - window.size / 2
        if (start < 0 || start + window.size > limit) continue
        val hz = 440.0 * 2.0.pow((midi - 69.0) / 12.0)
        var voicePower = 0.0
        var backingPower = 0.0
        for (h in 1..3) {
            val c = 2 * cos(2 * PI * hz * h / CREPE_SAMPLE_RATE)
            var v1 = 0.0
            var v2 = 0.0
            var a1 = 0.0
            var a2 = 0.0
            for (n in window.indices) {
                val v = vocals[start + n] * window[n] + c * v1 - v2
                val a = backing[start + n] * window[n] + c * a1 - a2
                v2 = v1
                v1 = v
                a2 = a1
                a1 = a
            }
            voicePower += v1 * v1 + v2 * v2 - c * v1 * v2
            backingPower += a1 * a1 + a2 * a2 - c * a1 * a2
        }
        if (backingPower > 10 * voicePower) notes[i] = null
    }
}

/** Extracts a pitch track from a stereo f32 vocal stem with CREPE Small ONNX. */
internal fun extractCrepePitchTrack(
    vocPcmPath: Path,
    crepeModelPath: Path,
    sampleRate: Int = 44100,
    hopMs: Int = 20,
    threads: Int = 2,
    accPcmPath: Path? = null,
): PitchTrack {
    val version = 5
    val mono16k = downmixAndResampleTo16k(vocPcmPath, sampleRate)
    val hopSamples = max(1, CREPE_SAMPLE_RATE * hopMs / 1000)
    if (mono16k.isEmpty()) {
        return PitchTrack(version = version, sampleRate = sampleRate, hopMs = hopMs, bars = emptyList())
    }
    val halfFrame = CREPE_FRAME_SIZE / 2
    val frameCount = ((mono16k.size.toLong() + halfFrame + hopSamples - 1) / hopSamples).toInt()
    val rawRms = FloatArray(frameCount)
    val candidateFrames = ArrayList<Int>()
    for (frame in 0 until frameCount) {
        val start = frame * hopSamples - halfFrame
        val from = maxOf(0, -start)
        val to = minOf(CREPE_FRAME_SIZE, mono16k.size - start)
        var energy = 0.0
        for (n in from until to) {
            val value = mono16k[start + n].toDouble()
            energy += value * value
        }
        val rms = sqrt(energy / CREPE_FRAME_SIZE).toFloat()
        rawRms[frame] = rms
        if (rms >= CREPE_MIN_FRAME_RMS) candidateFrames += frame
    }

    val rawMidi = MutableList<Float?>(frameCount) { null }
    val candidateRms = FloatArray(candidateFrames.size) { rawRms[candidateFrames[it]] }
    candidateRms.sort()
    val medianCandidateRms = if (candidateRms.isEmpty()) {
        0f
    } else if (candidateRms.size % 2 == 1) {
        candidateRms[candidateRms.size / 2]
    } else {
        (candidateRms[candidateRms.size / 2 - 1] + candidateRms[candidateRms.size / 2]) * 0.5f
    }
    val rmsGate = maxOf(CREPE_MIN_FRAME_RMS, medianCandidateRms * 0.10f)

    if (candidateFrames.isNotEmpty()) {
        val binHz = DoubleArray(CREPE_BINS) { bin ->
            10.0 * 2.0.pow((20.0 * bin + CREPE_BIN_OFFSET) / 1200.0)
        }
        val validStart = (0 until CREPE_BINS).first { binHz[it] >= CREPE_MIN_HZ }
        val validEnd = (0 until CREPE_BINS).last { binHz[it] <= CREPE_MAX_HZ }
        val salienceByFrame = arrayOfNulls<FloatArray>(frameCount)
        val voiced = BooleanArray(frameCount)

        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions()
        val session = try {
            options.setIntraOpNumThreads(threads.coerceIn(1, 2))
            options.setInterOpNumThreads(1)
            options.setCPUArenaAllocator(false)
            options.setMemoryPatternOptimization(false)
            env.createSession(crepeModelPath.toAbsolutePath().toString(), options)
        } finally {
            runCatching { options.close() }
        }
        try {
            val inputData = FloatArray(CREPE_BATCH_SIZE * CREPE_FRAME_SIZE)
            for (batchStart in candidateFrames.indices step CREPE_BATCH_SIZE) {
                val count = min(CREPE_BATCH_SIZE, candidateFrames.size - batchStart)
                for (rowIndex in 0 until count) {
                    fillCrepeInputFrame(
                        mono16k,
                        candidateFrames[batchStart + rowIndex],
                        hopSamples,
                        halfFrame,
                        inputData,
                        rowIndex * CREPE_FRAME_SIZE,
                    )
                }
                OnnxTensor.createTensor(
                    env,
                    FloatBuffer.wrap(inputData, 0, count * CREPE_FRAME_SIZE),
                    longArrayOf(count.toLong(), CREPE_FRAME_SIZE.toLong()),
                ).use { inputTensor ->
                    session.run(mapOf("frames" to inputTensor)).use { outputs ->
                        val salienceTensor =
                            (outputs.get("salience").orElse(null) ?: outputs.get(0)) as OnnxTensor
                        val salienceBuffer = salienceTensor.floatBuffer
                        for (rowIndex in 0 until count) {
                            val row = FloatArray(CREPE_BINS)
                            var peakSalience = 0f
                            val base = rowIndex * CREPE_BINS
                            for (bin in 0 until CREPE_BINS) {
                                val raw = if (bin in validStart..validEnd) {
                                    salienceBuffer.get(base + bin)
                                } else {
                                    0f
                                }
                                val value = if (raw.isFinite() && raw > 0f) raw else 0f
                                row[bin] = value
                                if (value > peakSalience) peakSalience = value
                            }
                            val frame = candidateFrames[batchStart + rowIndex]
                            if (peakSalience >= CREPE_VOICING_THRESHOLD && rawRms[frame] >= rmsGate) {
                                voiced[frame] = true
                                salienceByFrame[frame] = row
                            }
                        }
                    }
                }
            }
        } finally {
            runCatching { session.close() }
        }

        var frameIndex = 0
        while (frameIndex < frameCount) {
            if (!voiced[frameIndex]) {
                frameIndex++
                continue
            }
            var runEnd = frameIndex
            while (runEnd < frameCount && voiced[runEnd]) runEnd++
            val path = viterbiSaliencePath(salienceByFrame, frameIndex, runEnd, validStart, validEnd)
            for (frame in frameIndex until runEnd) {
                val row = salienceByFrame[frame] ?: continue
                val chosenBin = validStart + path[frame - frameIndex]
                val low = maxOf(validStart, chosenBin - 4)
                val high = minOf(validEnd, chosenBin + 4)
                var weightedBin = 0.0
                var totalWeight = 0.0
                for (bin in low..high) {
                    val weight = row[bin].toDouble()
                    weightedBin += bin * weight
                    totalWeight += weight
                }
                val continuousBin = if (totalWeight > 0.0) weightedBin / totalWeight else chosenBin.toDouble()
                val hz = 10.0 * 2.0.pow((20.0 * continuousBin + CREPE_BIN_OFFSET) / 1200.0)
                rawMidi[frame] = (69.0 + 12.0 * log2(hz / 440.0)).toFloat()
            }
            frameIndex = runEnd
        }
    }

    if (accPcmPath != null) {
        rejectInstrumentBleed(rawMidi, mono16k, downmixAndResampleTo16k(accPcmPath, sampleRate), hopSamples)
    }
    val bars = segmentPitchFramesToBars(
        rawMidis = rawMidi.toList(),
        rawRms = rawRms.toList(),
        hopMs = hopMs,
        medianRadius = 2,
        minBarMs = 120L,
    )
    return PitchTrack(version = version, sampleRate = sampleRate, hopMs = hopMs, bars = bars)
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
        if (args.isNotEmpty() && args[0] == "--pitch-only") {
            require(args.size >= 5) {
                "用法：KaraokeLocalAiWorkerKt --pitch-only <accPcm> <vocPcm> <pitchJsonOut> <crepeModelPath>"
            }
            val accOut = Path.of(args[1])
            val vocOut = Path.of(args[2])
            val pitchJsonOut = Path.of(args[3])
            val crepeModel = Path.of(args[4])
            pitchJsonOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            emitProgress(15, "提取人声音高曲线…")
            val pitchTrack = if (Files.isRegularFile(crepeModel)) {
                runCatching {
                    extractCrepePitchTrack(vocOut, crepeModel, accPcmPath = accOut)
                }.getOrElse { error ->
                    stderr.println("WARN CREPE 音高提取失败，回退 YIN：${error.message ?: error.javaClass.simpleName}")
                    extractLocalPitchTrack(vocOut, channels = 2, accPcmPath = accOut)
                }
            } else {
                extractLocalPitchTrack(vocOut, channels = 2, accPcmPath = accOut)
            }
            Files.writeString(pitchJsonOut, workerJson.encodeToString(pitchTrack), Charsets.UTF_8)
            emitProgress(100, "音高提取就绪")
            exitProcess(0)
        }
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
        val crepeModel = modelPath.parent?.resolve("crepe_small.onnx")
        val pitchTrack = if (crepeModel != null && Files.isRegularFile(crepeModel)) {
            runCatching {
                extractCrepePitchTrack(vocOut, crepeModel, accPcmPath = accOut)
            }.getOrElse { error ->
                stderr.println("WARN CREPE 音高提取失败，回退 YIN：${error.message ?: error.javaClass.simpleName}")
                extractLocalPitchTrack(vocOut, channels = 2, accPcmPath = accOut)
            }
        } else {
            extractLocalPitchTrack(vocOut, channels = 2, accPcmPath = accOut)
        }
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
        "https://hf-mirror.com/seanghay/uvr_models/resolve/main/UVR-MDX-NET-Inst_Main.onnx",
        "https://huggingface.co/seanghay/uvr_models/resolve/main/UVR-MDX-NET-Inst_Main.onnx",
    )

    private const val MODEL_SIZE_BYTES = 52_786_726L
    private const val MODEL_SHA = "8ab401dfe4a548b87deb64f975294bd56ff946aa32903f53b4b24bb13b2cce1e"

    private fun verified(path: Path): Boolean {
        if (!isModelReady(path)) return false
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        java.security.DigestInputStream(Files.newInputStream(path), digest).use {
            it.copyTo(java.io.OutputStream.nullOutputStream())
        }
        return java.util.HexFormat.of().formatHex(digest.digest()) == MODEL_SHA
    }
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
            "按需下载约 53MB 模型，独立子进程运行，算完即释放内存"
    }

    fun isModelReady(modelPath: Path): Boolean =
        runCatching {
            Files.isRegularFile(modelPath) && Files.size(modelPath) == MODEL_SIZE_BYTES
        }.getOrDefault(false)

    suspend fun ensureModelDownloaded(
        modelPath: Path,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        if (withContext(Dispatchers.IO) { verified(modelPath) }) return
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
                    if (!verified(partPath)) {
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
            val totalBytes = body.contentLength().takeIf { it > 0L } ?: MODEL_SIZE_BYTES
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
                        check(downloaded <= MODEL_SIZE_BYTES) { "模型大小不符" }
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

    suspend fun extractPitchInSubprocess(
        accPcm: Path,
        vocPcm: Path,
        pitchJsonOut: Path,
        crepeModelPath: Path,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        require(Files.isRegularFile(accPcm)) { "伴奏 PCM 文件不存在：$accPcm" }
        require(Files.isRegularFile(vocPcm)) { "人声 PCM 文件不存在：$vocPcm" }
        pitchJsonOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        val workerArgs = listOf(
            "--pitch-only",
            accPcm.toAbsolutePath().toString(),
            vocPcm.toAbsolutePath().toString(),
            pitchJsonOut.toAbsolutePath().toString(),
            crepeModelPath.toAbsolutePath().toString(),
        )
        runWorkerCommand(workerArgs, listOf(pitchJsonOut), onProgress)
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
        runWorkerCommand(workerArgs, listOf(accOut, vocOut, pitchJsonOut), onProgress)
    }

    private suspend fun runWorkerCommand(
        workerArgs: List<String>,
        expectedOutputs: List<Path>,
        onProgress: suspend (String, Float) -> Unit,
    ) {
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
            expectedOutputs.forEach { file ->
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
