package com.lxpure.music.core.karaoke

import com.lxpure.music.core.userapi.desktopSystemProxySelector
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class PymssAddonStatus(
    val installed: Boolean,
    val pythonPath: Path?,
    val gpuName: String?,
    val cudaReady: Boolean,
    val diskBytes: Long,
)

/**
 * Manages the optional external `pymss` GPU add-on pack (isolated Python 3.12 + PyTorch cu128 + pymss)
 * tuned for NVIDIA RTX 5070 Laptop (8 GB VRAM) by default, without bloating the main desktop installer.
 */
object KaraokePymssRunner {
    private val UV_WINDOWS_ZIP_URLS = listOf(
        "https://gh-proxy.org/https://github.com/astral-sh/uv/releases/latest/download/uv-x86_64-pc-windows-msvc.zip",
        "https://github.com/astral-sh/uv/releases/latest/download/uv-x86_64-pc-windows-msvc.zip",
    )

    private const val BRIDGE_SCRIPT_NAME = "pymss_bridge.py"
    private const val READY_MARKER = "pymss-cu128.ready"

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(desktopSystemProxySelector)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    fun venvDir(addonDir: Path): Path = addonDir.resolve(".venv")

    fun pythonExecutable(addonDir: Path): Path {
        val win = venvDir(addonDir).resolve("Scripts").resolve("python.exe")
        if (Files.isRegularFile(win)) return win
        return venvDir(addonDir).resolve("bin").resolve("python")
    }

    fun isInstalled(addonDir: Path): Boolean {
        val python = pythonExecutable(addonDir)
        if (!Files.isRegularFile(python)) return false
        val sitePackagesPymss = venvDir(addonDir)
            .resolve("Lib")
            .resolve("site-packages")
            .resolve("pymss")
        return Files.isRegularFile(addonDir.resolve(READY_MARKER)) || Files.isDirectory(sitePackagesPymss)
    }

    suspend fun probeStatus(addonDir: Path): PymssAddonStatus = withContext(Dispatchers.IO) {
        val installed = isInstalled(addonDir)
        val python = pythonExecutable(addonDir).takeIf { Files.isRegularFile(it) }
        val gpuName = detectNvidiaGpuName()
        val diskBytes = directoryBytes(addonDir)
        var cudaReady = false
        if (installed && python != null) {
            cudaReady = runCatching {
                val proc = ProcessBuilder(
                    python.toAbsolutePath().toString(),
                    "-c",
                    "import torch, pymss; print('CUDA_OK' if torch.cuda.is_available() else 'CPU_ONLY')",
                ).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
                proc.waitFor(15, TimeUnit.SECONDS)
                out.contains("CUDA_OK")
            }.getOrDefault(false)
        }
        PymssAddonStatus(
            installed = installed,
            pythonPath = python,
            gpuName = gpuName,
            cudaReady = cudaReady,
            diskBytes = diskBytes,
        )
    }

    fun detectNvidiaGpuName(): String? = runCatching {
        val proc = ProcessBuilder(
            "nvidia-smi",
            "--query-gpu=name,memory.total",
            "--format=csv,noheader",
        ).redirectErrorStream(true).start()
        val line = proc.inputStream.bufferedReader(Charsets.UTF_8).readLine()?.trim()
        val ok = proc.waitFor(4, TimeUnit.SECONDS) && proc.exitValue() == 0
        if (ok && !line.isNullOrBlank()) line else null
    }.getOrNull()

    suspend fun installAddon(
        addonDir: Path,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        withContext(Dispatchers.IO) { Files.createDirectories(addonDir) }
        onProgress("检查 uv 安装工具…", 0.05f)
        val uvExe = ensureUvExecutable(addonDir) { msg, frac ->
            onProgress(msg, 0.05f + frac.coerceIn(0f, 1f) * 0.10f)
        }

        val venv = venvDir(addonDir)
        onProgress("创建隔离 Python 3.12 环境…", 0.16f)
        runLoggedCommand(
            command = listOf(uvExe.toAbsolutePath().toString(), "venv", "--python", "3.12", venv.toAbsolutePath().toString()),
            baseProgress = 0.16f,
            maxProgress = 0.24f,
            stageLabel = "准备 Python 3.12 运行时…",
            onProgress = onProgress,
        )

        val python = pythonExecutable(addonDir)
        require(Files.isRegularFile(python)) { "虚拟环境创建失败，未找到 Python：$python" }

        onProgress("安装 PyTorch CUDA 12.8（支持 RTX 5070，约 2.5 GB）…", 0.25f)
        runLoggedCommand(
            command = listOf(
                uvExe.toAbsolutePath().toString(),
                "pip",
                "install",
                "--python",
                python.toAbsolutePath().toString(),
                "torch",
                "torchvision",
                "--index-url",
                "https://download.pytorch.org/whl/cu128",
            ),
            baseProgress = 0.25f,
            maxProgress = 0.72f,
            stageLabel = "下载并安装 PyTorch cu128…",
            onProgress = onProgress,
        )

        onProgress("安装 pymss 音频分离引擎…", 0.74f)
        runLoggedCommand(
            command = listOf(
                uvExe.toAbsolutePath().toString(),
                "pip",
                "install",
                "--python",
                python.toAbsolutePath().toString(),
                "pymss",
            ),
            baseProgress = 0.74f,
            maxProgress = 0.92f,
            stageLabel = "安装 pymss 及依赖…",
            onProgress = onProgress,
        )

        onProgress("校验 GPU 与 pymss 环境…", 0.94f)
        ensureBridgeScript(addonDir)
        runLoggedCommand(
            command = listOf(
                python.toAbsolutePath().toString(),
                "-c",
                "import torch, pymss; print('OK', torch.__version__, torch.cuda.is_available())",
            ),
            baseProgress = 0.94f,
            maxProgress = 0.99f,
            stageLabel = "验证 pymss 选装包…",
            onProgress = onProgress,
        )
        withContext(Dispatchers.IO) {
            Files.writeString(addonDir.resolve(READY_MARKER), "pymss-cu128-ok", Charsets.UTF_8)
        }
        onProgress("pymss GPU 选装包已就绪", 1f)
    }

    suspend fun uninstallAddon(addonDir: Path) = withContext(Dispatchers.IO) {
        if (!Files.exists(addonDir)) return@withContext
        Files.walk(addonDir).use { stream ->
            stream.sorted(Comparator.reverseOrder()).forEach { path ->
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }

    suspend fun separateInSubprocess(
        origPcm: Path,
        accOut: Path,
        vocOut: Path,
        addonDir: Path,
        modelsDir: Path,
        model: KaraokePymssModel,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        require(Files.isRegularFile(origPcm)) { "原始 PCM 文件不存在：$origPcm" }
        val python = pythonExecutable(addonDir)
        require(Files.isRegularFile(python)) { "pymss GPU 选装包未安装，请先在「设置 → K 歌服务」安装。" }
        withContext(Dispatchers.IO) {
            accOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            vocOut.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            Files.createDirectories(modelsDir)
        }
        val bridge = ensureBridgeScript(addonDir)
        val command = listOf(
            python.toAbsolutePath().toString(),
            "-u",
            bridge.toAbsolutePath().toString(),
            origPcm.toAbsolutePath().toString(),
            accOut.toAbsolutePath().toString(),
            vocOut.toAbsolutePath().toString(),
            modelsDir.toAbsolutePath().toString(),
            model.catalogName,
            if (model.keepsBackingVocals) "kara2_keep_backing" else "standard_2stem",
        )
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        pb.environment()["PYTHONUTF8"] = "1"
        pb.environment()["PYTHONIOENCODING"] = "utf-8"
        val process = pb.start()
        val parentJob = currentCoroutineContext()[Job]
        val cancelHandle = parentJob?.invokeOnCompletion { cause ->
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
                                if (tail.size > 25) tail.removeFirst()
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
                    val detail = tail.joinToString(" | ").take(420)
                    throw IllegalStateException("pymss GPU 分离失败（代码 $exitCode）${if (detail.isBlank()) "" else "：$detail"}")
                }
            }
            listOf(accOut, vocOut).forEach { file ->
                if (!Files.isRegularFile(file) || Files.size(file) <= 0L) {
                    throw IllegalStateException("pymss GPU 分离未生成输出：$file")
                }
            }
        } catch (cancel: CancellationException) {
            process.destroyForcibly()
            throw cancel
        } finally {
            cancelHandle?.dispose()
            if (process.isAlive) process.destroyForcibly()
        }
    }

    internal fun ensureBridgeScript(addonDir: Path): Path {
        Files.createDirectories(addonDir)
        val target = addonDir.resolve(BRIDGE_SCRIPT_NAME)
        val existing = runCatching { Files.readString(target, Charsets.UTF_8) }.getOrNull()
        if (existing != BRIDGE_SCRIPT_CONTENT) {
            Files.writeString(target, BRIDGE_SCRIPT_CONTENT, Charsets.UTF_8)
        }
        return target
    }

    private suspend fun ensureUvExecutable(
        addonDir: Path,
        onProgress: suspend (String, Float) -> Unit,
    ): Path {
        val home = System.getProperty("user.home").orEmpty()
        val candidates = listOfNotNull(
            addonDir.resolve("bin").resolve("uv.exe"),
            home.takeIf { it.isNotBlank() }?.let { Path.of(it, ".local", "bin", "uv.exe") },
            home.takeIf { it.isNotBlank() }?.let { Path.of(it, ".cargo", "bin", "uv.exe") },
        )
        candidates.firstOrNull { Files.isRegularFile(it) }?.let { return it }

        // Check system PATH
        val pathHit = withContext(Dispatchers.IO) {
            runCatching {
                val proc = ProcessBuilder("where", "uv").redirectErrorStream(true).start()
                val first = proc.inputStream.bufferedReader(Charsets.UTF_8).readLine()?.trim()
                if (proc.waitFor(4, TimeUnit.SECONDS) && proc.exitValue() == 0 && !first.isNullOrBlank()) {
                    Path.of(first).takeIf { Files.isRegularFile(it) }
                } else null
            }.getOrNull()
        }
        if (pathHit != null) return pathHit

        // Download standalone uv.exe into addonDir/bin/uv.exe
        val binDir = addonDir.resolve("bin")
        val targetUv = binDir.resolve("uv.exe")
        withContext(Dispatchers.IO) { Files.createDirectories(binDir) }
        var lastError: Throwable? = null
        for (url in UV_WINDOWS_ZIP_URLS) {
            try {
                onProgress("下载独立安装工具 uv…", 0.2f)
                val tempZip = binDir.resolve("uv.zip.part")
                try {
                    withContext(Dispatchers.IO) {
                        val req = Request.Builder().url(url).header("User-Agent", "LXPureDesktop/1.0").build()
                        httpClient.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) error("HTTP ${resp.code}")
                            val body = resp.body ?: error("空响应体")
                            body.byteStream().use { input ->
                                Files.newOutputStream(tempZip).use { output -> input.copyTo(output) }
                            }
                        }
                        ZipInputStream(Files.newInputStream(tempZip)).use { zis ->
                            while (true) {
                                val entry = zis.nextEntry ?: break
                                if (!entry.isDirectory && entry.name.endsWith("uv.exe", ignoreCase = true)) {
                                    Files.newOutputStream(targetUv).use { out -> zis.copyTo(out) }
                                    break
                                }
                            }
                        }
                    }
                    if (Files.isRegularFile(targetUv) && Files.size(targetUv) > 1_000_000L) {
                        onProgress("uv 工具已就绪", 1f)
                        return targetUv
                    }
                } finally {
                    runCatching { Files.deleteIfExists(tempZip) }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (err: Throwable) {
                lastError = err
            }
        }
        throw IllegalStateException("无法获取 uv 安装工具：${lastError?.message ?: "网络异常"}")
    }

    private suspend fun runLoggedCommand(
        command: List<String>,
        baseProgress: Float,
        maxProgress: Float,
        stageLabel: String,
        onProgress: suspend (String, Float) -> Unit,
    ) {
        val pb = ProcessBuilder(command).redirectErrorStream(true)
        pb.environment()["PYTHONUTF8"] = "1"
        pb.environment()["PYTHONIOENCODING"] = "utf-8"
        val process = pb.start()
        val parentJob = currentCoroutineContext()[Job]
        val cancelHandle = parentJob?.invokeOnCompletion { cause ->
            if (cause != null) runCatching { process.destroyForcibly() }
        }
        try {
            withContext(Dispatchers.IO) {
                val tail = ArrayDeque<String>()
                var seenLines = 0
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.isNotEmpty()) {
                            tail.addLast(trimmed)
                            if (tail.size > 20) tail.removeFirst()
                            seenLines++
                            val frac = (seenLines / 40f).coerceIn(0f, 0.95f)
                            val progress = baseProgress + (maxProgress - baseProgress) * frac
                            val shortLine = trimmed.take(56)
                            onProgress("$stageLabel ($shortLine)", progress)
                        }
                    }
                }
                val exitCode = process.waitFor()
                ensureActive()
                if (exitCode != 0) {
                    val detail = tail.joinToString(" | ").take(360)
                    throw IllegalStateException("$stageLabel 失败（退出码 $exitCode）：$detail")
                }
            }
        } catch (cancel: CancellationException) {
            process.destroyForcibly()
            throw cancel
        } finally {
            cancelHandle?.dispose()
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun directoryBytes(dir: Path): Long {
        if (!Files.isDirectory(dir)) return 0L
        return runCatching {
            Files.walk(dir).use { walk ->
                walk.filter { Files.isRegularFile(it) }.mapToLong { f ->
                    runCatching { Files.size(f) }.getOrDefault(0L)
                }.sum()
            }
        }.getOrDefault(0L)
    }

    private val BRIDGE_SCRIPT_CONTENT = """
# -*- coding: utf-8 -*-
import gc
import os
import sys
import warnings

warnings.filterwarnings("ignore")

import numpy as np
import torch
from pymss import MSSeparator


def emit(pct: int, msg: str) -> None:
    pct = max(0, min(100, int(pct)))
    print(f"PROGRESS {pct} {msg}", flush=True)


def soft_limit(arr: np.ndarray, ceiling: float = 0.98) -> np.ndarray:
    peak = float(np.max(np.abs(arr))) if arr.size else 0.0
    if peak <= ceiling or peak <= 1e-8:
        return arr
    return np.tanh(arr * (1.0 / ceiling)) * ceiling


def pick_stem(stems: dict, candidates: list[str]) -> np.ndarray | None:
    lower_map = {k.lower(): v for k, v in stems.items()}
    for name in candidates:
        if name in lower_map:
            return lower_map[name]
    return None


def main() -> int:
    if len(sys.argv) < 7:
        print("Usage: pymss_bridge.py <orig_pcm> <acc_pcm> <voc_pcm> <models_dir> <catalog_model> <mode>", file=sys.stderr)
        return 2

    orig_pcm, acc_pcm, voc_pcm, models_dir, catalog_model, mode = sys.argv[1:7]

    # RTX 5070 Laptop (8 GB VRAM, Blackwell sm_120) optimized safe defaults
    use_cuda = torch.cuda.is_available()
    device = "cuda" if use_cuda else "cpu"
    if use_cuda:
        torch.backends.cuda.matmul.allow_tf32 = True
        torch.backends.cudnn.allow_tf32 = True
        try:
            torch.set_float32_matmul_precision("high")
        except Exception:
            pass

    emit(4, "读取音频数据…")
    raw = np.fromfile(orig_pcm, dtype="<f4")
    if raw.size < 4 or raw.size % 2 != 0:
        raise RuntimeError(f"Invalid stereo f32 PCM size: {raw.size}")
    mix = raw.reshape(-1, 2).T.copy()  # (2, samples)

    # RTX 5070 Laptop (8 GB VRAM, Blackwell sm_120) benchmarked defaults:
    # - duality_kara2 (cudnn, batch_size=2): ~1.26s / 60s (~5s / 4-min song), peak ~1.33 GB VRAM
    # - bs_roformer_voc_hyperacev2 (efficient SDPA, batch_size=2): ~2.93s / 60s (~11.7s / 4-min song), peak ~2.57 GB VRAM
    if "duality_kara2" in catalog_model:
        inference_params = {
            "batch_size": 2 if use_cuda else 1,
            "overlap_size": 24255,
            "normalize": False,
            "cuda_attention_backend": "cudnn",
        }
    else:
        inference_params = {
            "batch_size": 2 if use_cuda else 1,
            "overlap_size": 48000,
            "normalize": False,
            "cuda_attention_backend": "efficient",
        }

    def on_demix_progress(done_sec: float, total_sec: float, message: str = "") -> None:
        if total_sec and total_sec > 0:
            frac = max(0.0, min(1.0, float(done_sec) / float(total_sec)))
            pct = 18 + int(frac * 74)
            tag = "GPU" if use_cuda else "CPU"
            emit(pct, f"pymss {tag} 分离中… {int(frac * 100)}%")

    emit(10, "加载 pymss 模型（首次将自动从 ModelScope 下载）…")
    sep = None
    try:
        try:
            sep = MSSeparator.from_model_name(
                catalog_model,
                model_dir=models_dir,
                download=True,
                source="modelscope",
                device=device,
                use_tta=False,
                progress_callback=on_demix_progress,
                inference_params=inference_params,
            )
        except Exception:
            sep = MSSeparator.from_model_name(
                catalog_model,
                model_dir=models_dir,
                download=True,
                source="hf-mirror",
                device=device,
                use_tta=False,
                progress_callback=on_demix_progress,
                inference_params=inference_params,
            )

        emit(18, f"pymss {'GPU' if use_cuda else 'CPU'} 人声分离中…")
        stems = sep.separate(mix, pbar=False)
        if use_cuda:
            torch.cuda.synchronize()
    finally:
        if sep is not None:
            try:
                sep.close()
            except Exception:
                pass
        gc.collect()
        if use_cuda:
            torch.cuda.empty_cache()

    emit(94, "合成并写入伴奏与人声轨…")
    if mode == "kara2_keep_backing":
        lead = pick_stem(stems, ["lead", "vocals"])
        inst = pick_stem(stems, ["instrumental", "instrument", "other", "no_vocals"])
        backing = pick_stem(stems, ["backing"])
        if lead is None:
            raise RuntimeError(f"Model did not output lead/vocals stem: {list(stems.keys())}")
        voc = lead.astype(np.float32, copy=False)
        if inst is not None and backing is not None:
            acc = soft_limit(inst.astype(np.float32, copy=False) + backing.astype(np.float32, copy=False))
        elif inst is not None:
            acc = inst.astype(np.float32, copy=False)
        else:
            acc = soft_limit(mix - voc)
    else:
        voc = pick_stem(stems, ["vocals", "lead"])
        acc = pick_stem(stems, ["instrument", "instrumental", "other", "no_vocals", "accompaniment"])
        if voc is None and acc is None:
            raise RuntimeError(f"Unexpected stems from {catalog_model}: {list(stems.keys())}")
        if voc is None:
            voc = mix - acc.astype(np.float32, copy=False)
        if acc is None:
            acc = mix - voc.astype(np.float32, copy=False)
        voc = voc.astype(np.float32, copy=False)
        acc = acc.astype(np.float32, copy=False)

    # Ensure exact (2, N) shape matching input length
    target_len = mix.shape[1]
    def normalize_shape(arr: np.ndarray) -> np.ndarray:
        if arr.ndim == 1:
            arr = np.stack([arr, arr], axis=0)
        elif arr.shape[0] != 2 and arr.shape[1] == 2:
            arr = arr.T
        if arr.shape[1] > target_len:
            arr = arr[:, :target_len]
        elif arr.shape[1] < target_len:
            pad = np.zeros((2, target_len - arr.shape[1]), dtype=np.float32)
            arr = np.concatenate([arr, pad], axis=1)
        return np.ascontiguousarray(soft_limit(arr, 0.99).T, dtype="<f4")

    os.makedirs(os.path.dirname(os.path.abspath(acc_pcm)), exist_ok=True)
    os.makedirs(os.path.dirname(os.path.abspath(voc_pcm)), exist_ok=True)
    normalize_shape(acc).tofile(acc_pcm)
    normalize_shape(voc).tofile(voc_pcm)
    emit(100, "pymss 分离完成")
    return 0


if __name__ == "__main__":
    sys.exit(main())
""".trimIndent()
}
