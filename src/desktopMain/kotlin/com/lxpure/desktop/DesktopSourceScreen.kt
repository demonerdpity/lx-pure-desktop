package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.userapi.DesktopSourceLibrary
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.LxScriptParser
import com.lxpure.music.core.userapi.PendingSource
import com.lxpure.music.core.userapi.StoredSource
import com.lxpure.music.ui.theme.LocalLxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DesktopSourceScreen(library:DesktopSourceLibrary,onBack:()->Unit) {
    val colors=LocalLxColors.current
    val entries by library.sources.collectAsState()
    val scope=rememberCoroutineScope()
    var pending by remember { mutableStateOf<List<PendingSource>?>(null) }
    var removing by remember { mutableStateOf<StoredSource?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf("") }
    var showUrl by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf("") }
    var export by remember { mutableStateOf<Set<String>?>(null) }
    var allowed by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun action(fn:()->Unit) {
        scope.launch {
            if(saving) return@launch
            saving=true
            try { withContext(Dispatchers.IO) { fn() } } catch (error:Exception) {
                message=error.message ?: "音源资料无法保存。"
            } finally { saving=false }
        }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回设置") }
            Text("自定义音源",style=MaterialTheme.typography.headlineMedium)
        }
        Surface(shape=RoundedCornerShape(18.dp), color=colors.surface) {
            Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("音源导入",style=MaterialTheme.typography.titleMedium)
                Text("兼容洛雪 .js 和手机轻雪导出的音源包。不预装第三方音源；按下方排序，前一个源失败时自动接着试。",color=colors.textSecondary)
                FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    TextButton({
                        val path=FileDialog(null as Frame?,"选择音源文件",FileDialog.LOAD).apply { isVisible=true }
                            .files.firstOrNull()?.toPath()
                        if(path!=null) scope.launch {
                            val result=withContext(Dispatchers.IO) { runCatching { library.read(path) } }
                            result.onSuccess { allowed="";pending=it }.onFailure { message=it.message ?: "文件解析失败。" }
                        }
                    },enabled=!saving) { Icon(Icons.Rounded.FolderOpen,null);Spacer(Modifier.width(8.dp));Text("从文件导入") }
                    TextButton({paste="";showPaste=true},enabled=!saving) {
                        Icon(Icons.Rounded.Code,null);Spacer(Modifier.width(8.dp));Text("粘贴脚本")
                    }
                    TextButton({remote="";showUrl=true},enabled=!saving) {
                        Icon(Icons.Rounded.Link,null);Spacer(Modifier.width(8.dp));Text("链接导入")
                    }
                    TextButton({export=emptySet()},enabled=entries.isNotEmpty() && !saving) {
                        Icon(Icons.Rounded.IosShare,null);Spacer(Modifier.width(8.dp));Text("导出")
                    }
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            if(entries.isEmpty()) item {
                Text("还没有自定义音源",Modifier.padding(12.dp),style=MaterialTheme.typography.titleMedium)
            }
            itemsIndexed(entries,key={_,o->o.script.id}) { i,source ->
                Surface(shape=RoundedCornerShape(18.dp),color=colors.surface) {
                    Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("${i+1} · ${source.name}",maxLines=1,overflow=TextOverflow.Ellipsis,
                                    style=MaterialTheme.typography.titleMedium)
                                Text(source.hosts.joinToString("、"),color=colors.textSecondary,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                            Switch(source.enabled,{active->action { library.enabled(source.script.id,active) }},enabled=!saving)
                        }
                        FlowRow {
                            IconButton({action { library.order(source.script.id,-1) }},enabled=!saving && i>0) {
                                Icon(Icons.Rounded.ArrowUpward,"提高优先级")
                            }
                            IconButton({action { library.order(source.script.id,1) }},enabled=!saving && i<entries.lastIndex) {
                                Icon(Icons.Rounded.ArrowDownward,"降低优先级")
                            }
                            IconButton({removing=source},enabled=!saving) { Icon(Icons.Rounded.DeleteOutline,"移除音源") }
                        }
                    }
                }
            }
        }
    }
    if(showPaste) AlertDialog(
        onDismissRequest={showPaste=false},title={Text("粘贴洛雪音源脚本")},
        text={OutlinedTextField(paste,{if(it.length<=1_048_576)paste=it},label={Text("脚本内容")},minLines=5,maxLines=9)},
        confirmButton={TextButton({
            val raw=paste
            scope.launch {
                val result=withContext(Dispatchers.IO) { runCatching { library.parse(raw) } }
                result.onSuccess { allowed="";pending=it;showPaste=false;paste="" }
                    .onFailure { message=it.message ?: "脚本解析失败。" }
            }
        },enabled=paste.isNotBlank()){Text("下一步")}},
        dismissButton={TextButton({showPaste=false}){Text("取消")}}
    )
    if(showUrl) AlertDialog(onDismissRequest={if(!saving)showUrl=false},title={Text("从链接导入音源")},
        text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("只读取你填写的 HTTPS 链接。不会自动跟随跳转，也不会立即运行脚本。")
            OutlinedTextField(remote,{if(it.length<=2048)remote=it},singleLine=true,label={Text("HTTPS 脚本链接")})
        }},confirmButton={TextButton({
            val url=remote
            scope.launch {
                saving=true
                val result=withContext(Dispatchers.IO) {runCatching {
                    library.parse(DesktopSourceHttp.readUserChosenScript(url))
                }}
                saving=false
                result.onSuccess {items->showUrl=false;allowed="";pending=items}
                    .onFailure {message=it.message?:"未读到音源。"}
            }
        },enabled=!saving && remote.isNotBlank()){Text(if(saving)"读取中" else "下一步")}},
        dismissButton={TextButton({showUrl=false},enabled=!saving){Text("取消")}})
    export?.let { checked ->
        AlertDialog(onDismissRequest={if(!saving)export=null},title={Text("导出音源包")},
            text={Column(Modifier.heightIn(max=380.dp).verticalScroll(rememberScrollState())) {
                Text("导出的 JSON 可导入手机。脚本原文外流可能泄露你写入的访问凭据，请只在信任的设备之间使用。")
                entries.forEach { item ->
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Checkbox(item.script.id in checked,{active-> export=if(active) checked+item.script.id else checked-item.script.id})
                        Text(item.name)
                    }
                }
            }},confirmButton={TextButton({
                val chosen=FileDialog(null as Frame?,"保存音源包",FileDialog.SAVE).apply {
                    file=LxScriptParser.defaultExportFileName()
                    isVisible=true
                }.files.firstOrNull()?.toPath()
                if(chosen!=null) scope.launch {
                    saving=true
                    val result=withContext(Dispatchers.IO) {runCatching {library.writeExport(chosen,checked)}}
                    saving=false
                    result.onSuccess { export=null;message="已保存 $it 个音源。" }
                        .onFailure { message=it.message ?: "未能保存此文件。" }
                }
            },enabled=checked.isNotEmpty()&&!saving){Text("另存为")}},
            dismissButton={TextButton({export=null},enabled=!saving){Text("取消")}})
    }
    pending?.let { items ->
        val suggested=remember(items){DesktopSourceLibrary.suggestHosts(items)}
        AlertDialog(onDismissRequest={if(!saving)pending=null},title={Text("确认音源访问范围")},
            text={Column(Modifier.heightIn(max=386.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(items.take(5).joinToString("、") { it.name }+(if(items.size>5)" 等 ${items.size} 个音源" else ""))
                Text("只授权你信任且有权使用的域名。脚本不能访问本地文件、局域网、其他域名，或自动跟随跳转。域名权限会用于本次导入的每份脚本。")
                if(suggested.isNotEmpty()) TextButton({
                    allowed=suggested.joinToString(", ")
                }){Text("填入脚本内检测到的候选域名")}
                OutlinedTextField(allowed,{if(it.length<=4000)allowed=it},label={
                    Text("HTTPS 域名（用逗号或换行分隔）")
                },leadingIcon={Icon(Icons.Rounded.Link,null)},maxLines=4)
            }},
            confirmButton={TextButton({
                scope.launch {
                    saving=true
                    val result=withContext(Dispatchers.IO) { runCatching { library.import(items,DesktopSourceLibrary.parseHosts(allowed)) } }
                    saving=false
                    result.onSuccess { imported -> pending=null;message=if(imported==0)"这些音源已经导入。" else "已导入 $imported 个音源。" }
                        .onFailure { message=it.message ?: "没有保存音源。" }
                }
            },enabled=!saving && allowed.isNotBlank()){Text("授权并导入")}},
            dismissButton={TextButton({pending=null},enabled=!saving){Text("取消")}}
        )
    }
    removing?.let { entry ->
        AlertDialog(onDismissRequest={removing=null},title={Text("移除音源？")},
            text={Text("将从此电脑移除「${entry.name}」。不会删除歌单。")},
            confirmButton={TextButton({removing=null;action { library.remove(entry.script.id) }}){Text("移除")}},
            dismissButton={TextButton({removing=null}){Text("取消")}})
    }
    message?.let { text ->
        AlertDialog(onDismissRequest={message=null},text={Text(text)},confirmButton={TextButton({message=null}){Text("知道了")}})
    }
}
