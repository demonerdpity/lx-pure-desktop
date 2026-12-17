package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.userapi.DesktopSourceLibrary
import com.lxpure.music.core.userapi.DesktopSourceHealth
import com.lxpure.music.core.userapi.SourceHealth
import com.lxpure.music.core.musicsdk.MobilePublicCatalogue
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import com.lxpure.music.ui.settings.ImportActionTile
import com.lxpure.music.ui.settings.SourceItemCard
import com.lxpure.music.core.userapi.DesktopScriptLinkImport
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
    val linkImport=remember(library){DesktopScriptLinkImport(library)}
    val healthCheck=remember(library){
        val catalogue=MobilePublicCatalogue()
        DesktopSourceHealth(find={platform,query->catalogue.searchSinglePlatform(platform,query,1,3).firstOrNull()})
    }
    val health=remember { mutableStateMapOf<StoredSource,SourceHealth>() }
    val healthErrors=remember { mutableStateMapOf<StoredSource,String>() }
    var testing by remember {mutableStateOf<String?>(null)}
    var updating by remember {mutableStateOf<String?>(null)}
    LaunchedEffect(entries) {
        val present=entries.toHashSet()
        health.keys.toList().filterNot(present::contains).forEach(health::remove)
        healthErrors.keys.toList().filterNot(present::contains).forEach(healthErrors::remove)
    }
    val scope=rememberCoroutineScope()
    var pending by remember { mutableStateOf<List<PendingSource>?>(null) }
    var pendingAddress by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<StoredSource?>(null) }
    var showPaste by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf("") }
    var showUrl by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf<String?>(null) }
    var editing by remember {mutableStateOf<StoredSource?>(null)}
    var editHosts by remember {mutableStateOf("")}
    var export by remember { mutableStateOf<Set<String>?>(null) }
    var allowed by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    fun prepare(result:List<PendingSource>,address:String?=null) {
        pendingAddress=address
        allowed=DesktopSourceLibrary.suggestHosts(result).joinToString(", ")
        pending=result
    }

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
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回设置") }
            Text("自定义音源管理",style=MaterialTheme.typography.headlineMedium,
                maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
            IconButton({export=emptySet()},enabled=entries.isNotEmpty()&&!saving) {
                Icon(Icons.Rounded.IosShare,"导出音源")
            }
            TextButton({
                scope.launch {
                    saving=true
                    val result=withContext(Dispatchers.IO){runCatching{linkImport.refreshAll()}}
                    saving=false
                    result.onSuccess { summary->
                        message="更新 ${summary.updated} 个 · 已最新 ${summary.current} 个 · 失败 ${summary.failed} 个 · 跳过本地 ${summary.localOnly} 个。"
                    }.onFailure {message=it.message?:"无法检查更新。"}
                }
            },enabled=!saving && entries.any{it.sourceUrl!=null}) {
                Icon(Icons.Rounded.Refresh,null,modifier=Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp));Text("更新音源",maxLines=1)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp),
            contentPadding=PaddingValues(start=8.dp,end=8.dp,top=6.dp,bottom=16.dp)) {
            item {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                    horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    val tile=Modifier.weight(1f).fillMaxHeight().heightIn(min=88.dp)
                    ImportActionTile(Icons.Rounded.Link,"在线链接","粘贴 .js / .json",!saving,
                        {remote="";linkError=null;showUrl=true},tile)
                    ImportActionTile(Icons.Rounded.FolderOpen,"本地文件","选择 .js / .json",!saving,{
                        val paths=FileDialog(null as Frame?,"选择音源文件",FileDialog.LOAD).apply {
                            isMultipleMode=true;isVisible=true
                        }.files.take(30).map{it.toPath()}
                        if(paths.isNotEmpty())scope.launch {
                            saving=true
                            val result=withContext(Dispatchers.IO){runCatching{
                                paths.asSequence().flatMap{library.read(it)}.distinctBy(PendingSource::raw).take(30).toList()
                            }}
                            saving=false
                            result.onSuccess{prepare(it)}.onFailure{message=it.message?:"文件解析失败。"}
                        }
                    },tile)
                    ImportActionTile(Icons.Rounded.Code,"粘贴脚本","直接粘贴 JS",!saving,{paste="";showPaste=true},tile)
                }
            }
            if(entries.isEmpty())item {
                Text("尚未添加任何音源",Modifier.padding(12.dp),style=MaterialTheme.typography.titleMedium)
            }
            itemsIndexed(entries,key={_,item->item.script.id}){index,source->
                val info=remember(source){LxScriptParser.parse(source.code,source.name)}
                val result=health[source]
                val err=healthErrors[source]
                val meta=UserApiSource(source.script.id,source.name,info.description,info.version,info.author,
                    info.homepage,source.code,source.sourceUrl,source.enabled,index,
                    status=when {
                        !source.enabled -> UserApiRuntimeStatus.IDLE
                        testing==source.script.id -> UserApiRuntimeStatus.INITIALIZING
                        err!=null -> UserApiRuntimeStatus.ERROR
                        result!=null -> UserApiRuntimeStatus.READY
                        else -> UserApiRuntimeStatus.IDLE
                    },
                    supportedPlatforms=result?.supported.orEmpty(),latencyMs=result?.latencyMs,
                    errorMessage=err?:result?.warning)
                SourceItemCard(meta,isTopPriority=index==0,isTesting=testing==source.script.id,
                    isUpdating=updating==source.script.id,canUpdateOnline=source.sourceUrl!=null,
                    onToggleEnabled={active->
                        if(active && source.hosts.isEmpty()){editHosts="";editing=source}
                        else action{library.enabled(source.script.id,active)}
                    },
                    onMoveUp={action{library.order(source.script.id,-1)}},
                    onTestHealth={
                        scope.launch {
                            if(saving)return@launch
                            saving=true;testing=source.script.id
                            try {
                                val result=healthCheck.test(source)
                                health[source]=result;healthErrors.remove(source)
                                message=result.warning?:("测速通过 · "+result.latencyMs+" ms")
                            } catch(cancel:kotlinx.coroutines.CancellationException) {throw cancel}
                              catch(error:Exception) {healthErrors[source]=error.message?:"初始化失败"}
                            finally{saving=false;testing=null}
                        }
                    },
                    onUpdateSource={
                        scope.launch {
                            saving=true;updating=source.script.id
                            val result=withContext(Dispatchers.IO){runCatching{linkImport.refresh(source)}}
                            saving=false;updating=null
                            result.onSuccess{message=if(it)"已更新 ${source.name}。" else "已经是最新版本。"}
                                .onFailure{message=it.message?:"没有更新音源。"}
                        }
                    },
                    onDelete={removing=source},
                    onManageDomains={editHosts=source.hosts.joinToString(", ");editing=source},
                    busy=saving)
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
                result.onSuccess { prepare(it);showPaste=false;paste="" }
                    .onFailure { message=it.message ?: "脚本解析失败。" }
            }
        },enabled=paste.isNotBlank()){Text("下一步")}},
        dismissButton={TextButton({showPaste=false}){Text("取消")}}
    )
    if(showUrl) AlertDialog(onDismissRequest={if(!saving)showUrl=false},title={Text("从链接导入音源")},
        text={Column(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text("粘贴 HTTPS 脚本或音源包链接。轻雪会直接读取并保留链接，方便下次检查更新。")
            OutlinedTextField(remote,{if(it.length<=2048){remote=it;linkError=null}},singleLine=true,
                label={Text("HTTPS 音源链接")},modifier=Modifier.fillMaxWidth(),isError=linkError!=null,enabled=!saving)
            linkError?.let { Text(it,color=colors.danger) }
        }},confirmButton={TextButton({
            val url=remote
            scope.launch {
                if(saving)return@launch
                saving=true;linkError=null
                val result=withContext(Dispatchers.IO) {runCatching { linkImport.prepare(url) }}
                saving=false
                result.onSuccess { proposal ->
                    showUrl=false;remote=""
                    prepare(proposal.entries,proposal.address)
                }.onFailure {linkError=it.message?:"未读到音源。"}
            }
        },enabled=!saving && remote.isNotBlank()){Text(if(saving)"正在读取…" else "读取链接")}},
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
        fun commit(activate:Boolean) {
            val domains=allowed
            val originalAddress=pendingAddress
            scope.launch {
                saving=true
                val result=withContext(Dispatchers.IO) { runCatching {
                    library.import(items,if(activate)DesktopSourceLibrary.parseHosts(domains) else emptySet(),activate,originalAddress)
                } }
                saving=false
                result.onSuccess { imported ->
                    pending=null
                    message=when {
                        imported==0 -> "这些音源已经导入，可在音源列表编辑权限。"
                        activate -> "已导入并启用 $imported 个音源。"
                        else -> "已保存 $imported 个音源。它们目前已停用，配置域名后才能启用。"
                    }
                }.onFailure { message=it.message ?: "没有保存音源。" }
            }
        }
        AlertDialog(onDismissRequest={if(!saving)pending=null},title={Text("确认导入音源")},
            text={Column(Modifier.heightIn(max=386.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(items.take(5).joinToString("、") { it.name }+(if(items.size>5)" 等 ${items.size} 个音源" else ""))
                Text("可先保存为停用。要播放时，只授权你信任且有权使用的域名；脚本不能访问本地文件或未授权地址。")
                if(allowed.isNotBlank())Text("下方为脚本文本中的候选域名。请删除不信任的域名再授权。",color=colors.textSecondary)
                OutlinedTextField(allowed,{if(it.length<=4000)allowed=it},label={
                    Text("HTTPS 域名（用逗号或换行分隔）")
                },leadingIcon={Icon(Icons.Rounded.Link,null)},maxLines=4)
            }},
            confirmButton={FlowRow(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                TextButton({commit(activate=false)},enabled=!saving){Text("先保存为停用")}
                TextButton({commit(activate=true)},enabled=!saving && allowed.isNotBlank()){Text("导入并启用")}
            }},
            dismissButton={TextButton({pending=null},enabled=!saving){Text("取消")}}
        )
    }
    editing?.let { source ->
        val hints=remember(source){DesktopSourceLibrary.suggestHosts(listOf(PendingSource(source.name,"",source.code)))}
        AlertDialog(onDismissRequest={if(!saving)editing=null},title={Text("配置音源权限")},
            text={Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(source.name,maxLines=1,overflow=TextOverflow.Ellipsis)
                Text("只允许主动批准的 HTTPS 域名。候选仅来自脚本文本，不代表已验证。")
                if(hints.isNotEmpty()) TextButton({editHosts=hints.joinToString(", ")}) {Text("填入候选域名")}
                OutlinedTextField(editHosts,{if(it.length<=4000)editHosts=it},Modifier.fillMaxWidth(),
                    label={Text("域名，用逗号分开")},maxLines=4)
            }},
            confirmButton={TextButton({
                val value=editHosts
                scope.launch {
                    saving=true
                    val result=withContext(Dispatchers.IO) {runCatching {
                        library.configure(source.script.id,DesktopSourceLibrary.parseHosts(value),true)
                    }}
                    saving=false
                    result.onSuccess {editing=null;message="已保存授权并启用音源。"}
                        .onFailure {message=it.message ?: "无法保存此权限。"}
                }
            },enabled=!saving && editHosts.isNotBlank()){Text("授权并启用")}},
            dismissButton={TextButton({editing=null},enabled=!saving){Text("取消")}})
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
