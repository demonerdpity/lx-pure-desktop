package com.lxpure.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.musicsdk.FormatUtils
import com.lxpure.music.ui.theme.LocalLxColors
import java.net.URI
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class UpdateDownloadUi(
    val downloading:Boolean=false,
    val downloaded:Long=0,
    val total:Long=0,
    val ready:Boolean=false,
    val message:String?=null,
    val cancelled:Boolean=false
)

@Composable
internal fun DesktopUpdateDialog(
    result:DesktopReleaseLookup.Result,
    onDismiss:()->Unit,
    onOpenPage:(URI)->Unit,
    onAlert:(String)->Unit
) {
    val available=result as? DesktopReleaseLookup.Result.Available
    val pending=result as? DesktopReleaseLookup.Result.AssetsPending
    if(available==null && pending==null) return
    val tag=available?.tag ?: pending!!.tag
    val page=available?.page ?: pending!!.page
    val lx=LocalLxColors.current
    val scope=rememberCoroutineScope()
    var downloadJob by remember(result){mutableStateOf<Job?>(null)}
    val downloadFlow=remember(result){MutableStateFlow<UpdateDownloadUi?>(null)}
    val downloadUi by downloadFlow.collectAsState()
    val heldFile=remember(result){mutableStateOf<Path?>(null)}
    var launching by remember(result){mutableStateOf(false)}
    val portable=remember(result){isPortableRuntime()}

    fun cleanupDownload() {
        downloadJob?.cancel()
        downloadJob=null
        heldFile.value?.let{cleanupDownloadFile(it)}
        heldFile.value=null
        downloadFlow.value=null
    }
    fun dismiss() {
        cleanupDownload()
        onDismiss()
    }
    DisposableEffect(result) {
        onDispose {
            downloadJob?.cancel()
            heldFile.value?.let{cleanupDownloadFile(it)}
        }
    }

    fun startDownload(release:DesktopReleaseLookup.Result.Available) {
        downloadJob?.cancel()
        heldFile.value?.let{cleanupDownloadFile(it)}
        heldFile.value=null
        val installer=release.installer
        downloadFlow.value=UpdateDownloadUi(downloading=true,total=installer.size)
        downloadJob=scope.launch {
            try {
                val saved=DesktopUpdateDownloader().download(installer){done,total->
                    downloadFlow.value=UpdateDownloadUi(downloading=true,downloaded=done,total=total)
                }
                heldFile.value=saved
                downloadFlow.value=UpdateDownloadUi(ready=true,downloaded=installer.size,total=installer.size)
            } catch(cancelled:CancellationException) {
                downloadFlow.value=UpdateDownloadUi(cancelled=true,message="已取消下载，可以重试。")
                throw cancelled
            } catch(error:Throwable) {
                downloadFlow.value=UpdateDownloadUi(message=error.message ?: "下载失败，请重试。")
            }
        }
    }

    fun installDownloaded(release:DesktopReleaseLookup.Result.Available) {
        val file=heldFile.value ?: return
        if(launching) return
        launching=true
        scope.launch {
            val outcome=withContext(Dispatchers.IO){runCatching{
                launchInstaller(file,release.installer,portable=portable)
            }}
            launching=false
            outcome.onSuccess {
                onAlert("已启动安装程序。请按安装向导操作；请先保存正在进行的录音，当前应用不会自动退出。")
            }.onFailure { error ->
                val message=error.message ?: "无法启动安装程序。"
                if("校验失败" in message) {
                    heldFile.value?.let{cleanupDownloadFile(it)}
                    heldFile.value=null
                    downloadFlow.value=UpdateDownloadUi(message=message)
                }
                onAlert(message)
            }
        }
    }

    AlertDialog(
        onDismissRequest={dismiss()},
        icon={Icon(Icons.Rounded.DownloadDone,null,Modifier.size(28.dp),tint=lx.accent)},
        title={Text("发现新版本 $tag",style=MaterialTheme.typography.titleLarge)},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(lx.accentSoft).padding(horizontal=12.dp,vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Rounded.DownloadDone,null,Modifier.size(18.dp),tint=lx.accent)
                    Spacer(Modifier.width(8.dp))
                    Text(tag,style=MaterialTheme.typography.titleMedium,
                        color=lx.textPrimary,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                when(result) {
                    is DesktopReleaseLookup.Result.AssetsPending -> {
                        Text(result.detail,style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                        Text("请打开官方 GitHub Release 页面手动查看并下载。",
                            style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                    }
                    is DesktopReleaseLookup.Result.Available -> {
                        val installer=result.installer
                        Text("安装包：${installer.name} · ${FormatUtils.formatSize(installer.size)}",
                            style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                        Text("下载完成后会核对文件大小与 GitHub 提供的 SHA-256；不会自动安装。",
                            style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                        val ui=downloadUi
                        when {
                            ui?.downloading==true -> {
                                val fraction=if(ui.total>0)(ui.downloaded.toFloat()/ui.total).coerceIn(0f,1f) else 0f
                                LinearProgressIndicator(progress={fraction},modifier=Modifier.fillMaxWidth(),
                                    color=lx.accent,trackColor=lx.accentSoft)
                                Text("正在下载：${FormatUtils.formatSize(ui.downloaded)} / ${FormatUtils.formatSize(ui.total)}",
                                    style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                            }
                            ui?.ready==true -> {
                                Text("安装包已下载并通过大小与 SHA-256 校验。",
                                    style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                                if(portable) Text("当前为便携版，不会自动运行安装程序；请打开官方发布页手动选择便携包或安装包。",
                                    style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                                else Text("点击“安装更新”后才会再次校验并启动安装程序；请先保存正在进行的录音，应用不会自动退出。",
                                    style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                            }
                            ui?.cancelled==true -> Text(ui.message ?: "已取消下载。",
                                style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                            ui?.message!=null -> Text(ui.message,style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                            else -> Text("可直接从 GitHub 官方 Release 下载安装包。",
                                style=MaterialTheme.typography.bodyMedium,color=lx.textSecondary)
                        }
                        TextButton({onOpenPage(result.page)},contentPadding=PaddingValues(0.dp)) {
                            Text("打开官方发布页手动下载")
                        }
                    }
                    else -> Unit
                }
            }
        },
        confirmButton={
            when(result) {
                is DesktopReleaseLookup.Result.AssetsPending -> Button({onOpenPage(result.page)}){Text("打开官方发布页")}
                is DesktopReleaseLookup.Result.Available -> {
                    val ui=downloadUi
                    when {
                        ui?.downloading==true -> OutlinedButton({downloadJob?.cancel()}){Text("取消下载")}
                        ui?.ready==true && !portable -> Button({installDownloaded(result)}){
                            Text(if(launching) "正在校验…" else "安装更新")
                        }
                        ui?.ready==true && portable -> Button({onOpenPage(result.page)}){Text("打开官方发布页")}
                        else -> Button({startDownload(result)}){Text(if(ui==null) "直接下载" else "重试下载")}
                    }
                }
                else -> Unit
            }
        },
        dismissButton={TextButton({dismiss()}){Text("稍后")}}
    )
}
