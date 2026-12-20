package com.lxpure.desktop

import com.lxpure.music.core.userapi.desktopSystemProxySelector
import java.io.IOException
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private val DOWNLOAD_REDIRECT_CODES=setOf(301,302,303,307,308)
private const val DOWNLOAD_MAX_REDIRECTS=5

internal fun isValidInstallerMetadata(installer:ReleaseInstaller):Boolean =
    isOfficialInstallerUrl(installer.tag,installer.name,installer.url) &&
    installer.size in 1..MAX_INSTALLER_BYTES &&
    installer.sha256.length==64 && isValidSha256Hex(installer.sha256)

internal interface UpdateDownloadTransport {
    suspend fun <T> get(
        url:String,
        block:suspend (status:Int,location:String?,contentLength:Long?,body:InputStream?)->T
    ):T
}

internal class DesktopUpdateDownloader(
    private val transport:UpdateDownloadTransport=OkHttpUpdateDownloadTransport(),
    private val createTempDir:()->Path={Files.createTempDirectory("lx-update-")}
) {
    suspend fun download(installer:ReleaseInstaller,onProgress:(Long,Long)->Unit={_,_->}):Path {
        require(isValidInstallerMetadata(installer)) { "安装包信息无效，已拒绝下载。" }
        val directory=createTempDir()
        val part=directory.resolve(installer.name+".part")
        val target=directory.resolve(installer.name)
        try {
            var current=installer.url
            var redirects=0
            val digest=MessageDigest.getInstance("SHA-256")
            var total=0L
            while(true) {
                val step=transport.get(current){status,location,contentLength,body->
                    when {
                        status in DOWNLOAD_REDIRECT_CODES -> {
                            val next=resolveOfficialAssetRedirect(current,location,installer.tag,installer.name)
                                ?: throw IOException("更新下载跳转地址未通过 GitHub 官方校验。")
                            DownloadStep.Redirect(next)
                        }
                        status!=200 -> throw IOException("下载失败（HTTP $status）。")
                        body==null -> throw IOException("下载响应为空。")
                        else -> {
                            if(contentLength!=null && contentLength!=installer.size)
                                throw IOException("安装包大小与官方信息不一致。")
                            val buffer=ByteArray(64*1024)
                            Files.newOutputStream(part,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE).use{output->
                                while(true) {
                                    currentCoroutineContext().ensureActive()
                                    val read=body.read(buffer)
                                    if(read<0) break
                                    if(read==0) continue
                                    total+=read
                                    if(total>installer.size || total>MAX_INSTALLER_BYTES)
                                        throw IOException("安装包大小超过官方信息限制。")
                                    digest.update(buffer,0,read)
                                    output.write(buffer,0,read)
                                    onProgress(total,installer.size)
                                }
                            }
                            if(total!=installer.size) throw IOException("安装包大小与官方信息不一致。")
                            DownloadStep.Done
                        }
                    }
                }
                if(step is DownloadStep.Redirect) {
                    if(++redirects>DOWNLOAD_MAX_REDIRECTS) throw IOException("更新下载跳转次数过多。")
                    current=step.url
                    continue
                }
                break
            }
            currentCoroutineContext().ensureActive()
            val actualSha=sha256Hex(digest.digest())
            if(!actualSha.equals(installer.sha256,ignoreCase=true))
                throw IOException("安装包 SHA-256 校验失败。")
            try { Files.move(part,target,StandardCopyOption.ATOMIC_MOVE) }
            catch(_:AtomicMoveNotSupportedException) { Files.move(part,target) }
            return target
        } catch(t:Throwable) {
            runCatching{Files.deleteIfExists(part)}
            runCatching{Files.deleteIfExists(target)}
            runCatching{Files.deleteIfExists(directory)}
            if(t is CancellationException) throw t
            if(!currentCoroutineContext().isActive) throw CancellationException("已取消下载。")
            throw t
        }
    }
}

private sealed interface DownloadStep {
    data class Redirect(val url:String):DownloadStep
    data object Done:DownloadStep
}

internal fun sha256Hex(bytes:ByteArray):String=bytes.joinToString(""){byte->
    (byte.toInt() and 0xff).toString(16).padStart(2,'0')
}

private fun sha256Hex(file:Path):String {
    val digest=MessageDigest.getInstance("SHA-256")
    Files.newInputStream(file).use{input->
        val buffer=ByteArray(64*1024)
        while(true) {
            val read=input.read(buffer)
            if(read<0) break
            if(read>0) digest.update(buffer,0,read)
        }
    }
    return sha256Hex(digest.digest())
}

internal fun verifyInstallerFile(file:Path,installer:ReleaseInstaller):Boolean {
    if(!isValidInstallerMetadata(installer)) return false
    return try {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return false
        if(Files.size(file)!=installer.size) return false
        sha256Hex(file).equals(installer.sha256,ignoreCase=true)
    } catch(_:Throwable) { false }
}

internal fun isWindowsRuntime():Boolean=
    System.getProperty("os.name").orEmpty().startsWith("Windows",ignoreCase=true)

internal fun isPortableRuntime(
    appPath:String?=System.getProperty("jpackage.app-path"),
    localAppData:String?=System.getenv("LOCALAPPDATA")
):Boolean {
    if(appPath.isNullOrBlank()) return true
    val executable=runCatching{Path.of(appPath).toAbsolutePath().normalize()}.getOrNull() ?: return true
    val parent=executable.parent ?: return true
    if(!localAppData.isNullOrBlank()) {
        val roots=listOf(
            Path.of(localAppData,"LXPureDeskKotlin"),
            Path.of(localAppData,"Programs","LXPureDeskKotlin")
        )
        if(roots.any{executable.startsWith(it.toAbsolutePath().normalize())}) return false
    }
    if(Files.exists(parent.resolve("unins000.exe")) || Files.exists(parent.resolve("unins000.dat"))) return false
    return true
}

internal fun launchInstaller(
    file:Path,
    installer:ReleaseInstaller,
    portable:Boolean=isPortableRuntime(),
    windows:Boolean=isWindowsRuntime(),
    start:(Path)->Unit={startInstallerProcess(it)}
) {
    if(portable) throw IllegalStateException(
        "当前为便携版，不会自动运行安装程序；请打开官方发布页手动下载便携包或安装包。")
    if(!windows) throw IllegalStateException("当前系统不支持直接启动 Windows 安装程序。")
    if(!verifyInstallerFile(file,installer)) throw IllegalStateException(
        "安装包大小或 SHA-256 校验失败，未启动安装程序。")
    start(file.toAbsolutePath().normalize())
}

private fun startInstallerProcess(file:Path) {
    ProcessBuilder(file.toString()).directory(file.parent.toFile()).start()
}

internal fun cleanupDownloadFile(file:Path) {
    runCatching{Files.deleteIfExists(file)}
    val directory=file.parent
    if(directory!=null && directory.fileName?.toString()?.startsWith("lx-update-")==true)
        runCatching{Files.deleteIfExists(directory)}
}

private class OkHttpUpdateDownloadTransport(
    private val client:OkHttpClient=OkHttpClient.Builder()
        .proxySelector(desktopSystemProxySelector)
        .connectTimeout(15,TimeUnit.SECONDS)
        .readTimeout(30,TimeUnit.SECONDS)
        .callTimeout(0,TimeUnit.MILLISECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(true).build()
) : UpdateDownloadTransport {
    override suspend fun <T> get(
        url:String,
        block:suspend (status:Int,location:String?,contentLength:Long?,body:InputStream?)->T
    ):T=coroutineScope {
        val call=client.newCall(Request.Builder().url(url).header("User-Agent","LXPureDeskUpdate").get().build())
        val response=suspendCancellableCoroutine<Response>{continuation->
            continuation.invokeOnCancellation{runCatching{call.cancel()}}
            call.enqueue(object:Callback{
                override fun onFailure(call:Call,e:IOException) {
                    if(continuation.isActive) continuation.resumeWithException(e)
                }
                override fun onResponse(call:Call,response:Response) {
                    if(continuation.isActive) continuation.resume(response,onCancellation={_,value,_->
                        runCatching{value.close()}
                    }) else response.close()
                }
            })
        }
        val cancelHandle=coroutineContext.job.invokeOnCompletion{cause->if(cause!=null)runCatching{call.cancel()}}
        try {
            withContext(Dispatchers.IO) {
                response.use{value->
                    block(value.code,value.header("Location"),
                        value.header("Content-Length")?.trim()?.toLongOrNull(),value.body?.byteStream())
                }
            }
        } finally {
            cancelHandle.dispose()
        }
    }
}
