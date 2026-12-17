package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.catalog.CatalogChart
import com.lxpure.music.core.catalog.CatalogPage
import com.lxpure.music.core.catalog.CatalogPlaylists
import com.lxpure.music.core.catalog.CatalogSong
import com.lxpure.music.core.catalog.CatalogUnavailable
import com.lxpure.music.core.catalog.QqPersonalCatalog
import com.lxpure.music.core.catalog.QqPersonalCatalogueSettings
import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.GlassCard
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.theme.LocalLxColors
import java.awt.Desktop
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class QqCatalogPaneMode(val title:String) { Search("搜歌曲"), PlaylistSearch("搜歌单"), Discover("发现"), Share("导入分享歌单") }
private const val QQ_KEY_PAGE="https://y.qq.com/n/ryqq_v2/qqmusic_skills"

@Composable internal fun DesktopQqCatalogPane(
    account:QqPersonalCatalogueSettings,start:QqCatalogPaneMode,seed:String,current:Track?,playing:Boolean,
    onBack:()->Unit,onPlay:(List<Track>,Int)->Unit,onImport:(Long,CatalogPage)->Unit
) {
    val colors=LocalLxColors.current
    val configured by account.configured.collectAsState()
    val scope=rememberCoroutineScope()
    var mode by remember(start){mutableStateOf(start)}
    var query by remember(start,seed){mutableStateOf(seed.take(160).takeIf {start==QqCatalogPaneMode.Search}.orEmpty())}
    var share by remember(start,seed){mutableStateOf(seed.take(2048).takeIf {start==QqCatalogPaneMode.Share}.orEmpty())}
    var currentShare by remember {mutableStateOf<Long?>(null)}
    var page by remember {mutableStateOf<CatalogPage?>(null)}
    var pageIndex by remember {mutableStateOf(0)}
    var charts by remember {mutableStateOf(emptyList<CatalogChart>())}
    var playlistHits by remember {mutableStateOf<CatalogPlaylists?>(null)}
    var playlistIndex by remember {mutableStateOf(0)}
    var chart by remember {mutableStateOf<CatalogChart?>(null)}
    var message by remember {mutableStateOf<String?>(null)}
    var busy by remember {mutableStateOf(false)}
    var work by remember {mutableStateOf<Job?>(null)}
    var requestVersion by remember {mutableStateOf(0)}
    var editKey by remember {mutableStateOf(false)}
    var rawKey by remember {mutableStateOf("")}
    var acknowledge by remember {mutableStateOf(false)}
    var acceptImport by remember {mutableStateOf(false)}
    var songLink by remember {mutableStateOf<CatalogSong?>(null)}
    fun reset() {
        requestVersion++;work?.cancel();busy=false;page=null;pageIndex=0
        charts=emptyList();chart=null;currentShare=null;message=null;playlistHits=null;playlistIndex=0
    }
    fun request(block:suspend()->Unit) {
        if(busy) return
        val currentVersion=++requestVersion
        busy=true;message=null
        work=scope.launch {
            try { block() } catch(cancel:CancellationException) { throw cancel }
            catch(error:Exception) {message=(error as? CatalogUnavailable)?.message ?: "没有取得可用的 QQ 音乐结果。"}
            finally { if(currentVersion==requestVersion) busy=false }
        }
    }
    fun navigateOfficial(url:String) {
        scope.launch {
            val opened=withContext(Dispatchers.IO) {
                runCatching {
                    val desktop=Desktop.getDesktop()
                    if(desktop.isSupported(Desktop.Action.BROWSE)) {desktop.browse(URI.create(url));true}else false
                }.getOrDefault(false)
            }
            if(!opened) message="系统没有可打开链接的浏览器。"
        }
    }
    fun show(incoming:CatalogPage,append:Boolean) {
        val list=if(append) (page?.songs.orEmpty()+incoming.songs).distinctBy { it.track.id } else incoming.songs
        page=incoming.copy(songs=list.take(LibraryLimits.MAX_TRACKS_PER_PLAYLIST))
        if(append) pageIndex++ else pageIndex=0
    }
    fun search() {
        val term=query.trim()
        if(term.isEmpty()) return
        reset()
        if(mode==QqCatalogPaneMode.PlaylistSearch) request {playlistHits=account.catalog.playlists(term)}
        else request {show(account.catalog.songs(term),false)}
    }
    fun showCataloguePlaylist(id:Long) {
        page=null;pageIndex=0;currentShare=null
        request {show(account.catalog.sharedPlaylist(id.toString()),false);currentShare=id}
    }
    fun morePlaylists() {
        val q=query.trim()
        val next=playlistIndex+1
        request {
            val incoming=account.catalog.playlists(q,next)
            playlistHits=incoming.copy(items=(playlistHits?.items.orEmpty()+incoming.items).distinctBy {it.id}.take(500))
            playlistIndex=next
        }
    }
    fun addShare() {
        val input=share
        val id=QqPersonalCatalog.playlistId(input)
        reset()
        if(id==null) {message="请粘贴 QQ 音乐官方歌单链接或歌单号。";return}
        request {show(account.catalog.sharedPlaylist(input),false);currentShare=id}
    }
    fun loadNext() {
        val q=query.trim()
        val id=chart?.id
        val shareId=currentShare?.toString()
        val target=pageIndex+1
        request {
            val next=when(mode) {
                QqCatalogPaneMode.Search -> account.catalog.songs(q,target)
                QqCatalogPaneMode.Share,QqCatalogPaneMode.PlaylistSearch -> account.catalog.sharedPlaylist(requireNotNull(shareId),target)
                QqCatalogPaneMode.Discover -> account.catalog.chart(requireNotNull(id),target)
            }
            show(next,true)
        }
    }

    Column(Modifier.fillMaxSize().padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            IconButton(onBack){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回")}
            Text("QQ 音乐",Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium)
            TextButton({rawKey="";acknowledge=false;editKey=true}) {Text(if(configured)"个人密钥" else "设置密钥")}
        }
        if(!configured) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    Text("使用 QQ 音乐开放接口",style=MaterialTheme.typography.titleMedium)
                    Text("可查歌曲、推荐、榜单和歌单。默认关闭，需要你自己的 QQ 音乐个人 API Key。密钥只在本机加密保存；播放仍使用你有权使用的已配置音源。",color=colors.textSecondary)
                    TextButton({navigateOfficial(QQ_KEY_PAGE)}) { Text("QQ 音乐官网获取") }
                }
            }
        } else {
            Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                QqCatalogPaneMode.entries.forEach { option ->
                    FilterChip(mode==option,{if(mode!=option){reset();mode=option}},label={Text(option.title)})
                }
            }
            when(mode) {
                QqCatalogPaneMode.Search,QqCatalogPaneMode.PlaylistSearch -> Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(query,{if(!busy && it.length<=160){ reset();query=it }},Modifier.weight(1f),
                        singleLine=true,enabled=!busy,label={Text(if(mode==QqCatalogPaneMode.PlaylistSearch)"搜 QQ 音乐歌单" else "搜 QQ 音乐曲目")},
                        leadingIcon={Icon(Icons.Rounded.Search,null)},keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                        keyboardActions=KeyboardActions(onSearch={if(!busy)search()}))
                    Button(::search,enabled=!busy && query.isNotBlank()){Text("搜索")}
                }
                QqCatalogPaneMode.Discover -> Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    Button({reset();request {charts=account.catalog.charts()}},enabled=!busy){Text("音乐榜单")}
                    OutlinedButton({reset();request {show(account.catalog.daily(),false)}},enabled=!busy){Text("每日推荐")}
                    TextButton({reset();request {show(account.catalog.radio(),false)}},enabled=!busy){Text("猜你喜欢")}
                }
                QqCatalogPaneMode.Share -> Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(share,{if(!busy && it.length<=2048){reset();share=it}},Modifier.weight(1f),
                        singleLine=true,enabled=!busy,label={Text("QQ 音乐官方链接或歌单号")})
                    Button(::addShare,enabled=!busy && share.isNotBlank()){Text("读取")}
                }
            }
            if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            val shown=page
            if(shown!=null) Text(shown.title,style=MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.weight(1f)) {
                if(!busy && shown==null && charts.isEmpty() && playlistHits==null) item {
                    Text(when(mode) {
                        QqCatalogPaneMode.Search -> "输入歌名或歌手，按「搜索」后才查询。"
                        QqCatalogPaneMode.PlaylistSearch -> "按名称搜索公开歌单，可先预览再导入副本。"
                        QqCatalogPaneMode.Discover -> "选择排行或每日推荐开始查询。"
                        QqCatalogPaneMode.Share -> "读取后可预览曲目；不会覆盖你的原歌单。"
                    },Modifier.padding(top=12.dp),color=colors.textSecondary)
                }
                if(mode==QqCatalogPaneMode.Discover && (shown==null || charts.isNotEmpty())) {
                    itemsIndexed(charts,key={_,item->"chart-"+item.id}) {_,item->
                        ListItem(headlineContent={Text(item.name)},supportingContent={Text(item.group)},
                            trailingContent={TextButton({request {show(account.catalog.chart(item.id),false);chart=item}},enabled=!busy){Text("打开榜单")}})
                    }
                }
                if(mode==QqCatalogPaneMode.PlaylistSearch) {
                    val hits=playlistHits
                    if(hits!=null && shown==null) {
                        if(hits.items.isEmpty()) item {Text("没有找到歌单。",color=colors.textSecondary)}
                        itemsIndexed(hits.items,key={_,item->"playlist-"+item.id}) {_,item->
                            ListItem(headlineContent={Text(item.name)},supportingContent={Text(item.creator)},
                                trailingContent={TextButton({showCataloguePlaylist(item.id)},enabled=!busy){Text("预览歌单")}})
                        }
                        if(hits.more && playlistIndex<49 && hits.items.size<500) item {
                            TextButton(::morePlaylists,enabled=!busy){Text("读取下一页")}
                        }
                    }
                    if(shown!=null && hits!=null) item {
                        TextButton({page=null;pageIndex=0;currentShare=null},enabled=!busy){Text("返回歌单结果")}
                    }
                }
                if(shown!=null) {
                    val tracks=shown.songs.map { it.track }
                    if(tracks.isEmpty()) item {Text("没有可显示的曲目。",color=colors.textSecondary)}
                    itemsIndexed(shown.songs,key={_,song->song.track.id}) { index,song->
                        TrackListItem(song.track,song.track.id==current?.id,playing,
                            onClick={onPlay(tracks,index)},onMoreClick={songLink=song},indexLabel=index+1,showSourceBadge=true)
                    }
                    if(shown.more && pageIndex<49 && shown.songs.size<LibraryLimits.MAX_TRACKS_PER_PLAYLIST) item {
                        TextButton(::loadNext,enabled=!busy){Text("读取下一页")}
                    }
                }
            }
            if(mode in setOf(QqCatalogPaneMode.Share,QqCatalogPaneMode.PlaylistSearch) && currentShare!=null && shown?.songs?.isNotEmpty()==true) {
                Button({acceptImport=true},enabled=!busy) {
                    Text(if(shown.more) "导入已加载的 ${shown.songs.size} 首" else "导入 ${shown.songs.size} 首")
                }
            }
        }
        message?.let { Text(it,color=colors.textSecondary) }
    }
    songLink?.let { row -> AlertDialog(
        onDismissRequest={songLink=null},title={Text(row.track.title)},
        text={Text("打开 QQ 音乐官方页面。")},
        confirmButton={TextButton({songLink=null;navigateOfficial(row.officialPage)}) {Text("打开官方页面")}},
        dismissButton={TextButton({songLink=null}) {Text("取消")}}
    ) }
    if(acceptImport) AlertDialog(
        onDismissRequest={acceptImport=false},title={Text("建立歌单副本？")},
        text={ Text("只导入已加载的歌曲，不覆盖原歌单；若已启用洛雪同步，副本也会同步到你已绑定的设备。") },
        confirmButton={TextButton({
            val id=currentShare;val shown=page
            acceptImport=false
            if(id!=null && shown!=null) onImport(id,shown)
        }){Text("建立副本")}},dismissButton={TextButton({acceptImport=false}){Text("取消")}}
    )
    if(editKey) AlertDialog(
        onDismissRequest={rawKey="";editKey=false},title={Text("QQ 音乐个人 API Key")},
        text={Column(verticalArrangement=Arrangement.spacedBy(9.dp)) {
            Text("请输入本人在 QQ 音乐官网获得的密钥。只用于你手动发起的个人音乐查询；不会上传到洛雪、音源脚本或任何其他服务。")
            OutlinedTextField(rawKey,{if(it.length<=166)rawKey=it},singleLine=true,visualTransformation=PasswordVisualTransformation(),
                label={Text("个人 API Key")})
            Row(verticalAlignment=Alignment.CenterVertically) {
                Checkbox(acknowledge,{acknowledge=it})
                Text("我同意按官方说明个人使用")
            }
            if(configured) TextButton({reset();rawKey="";editKey=false;request {withContext(Dispatchers.IO){account.forget()}}}) {Text("移除此设备的密钥")}
        }},
        confirmButton={TextButton({
            val key=rawKey;rawKey="";editKey=false
            request {withContext(Dispatchers.IO){account.save(key)};message="密钥已保存在本机；尚未请求 QQ 音乐。"}
        },enabled=acknowledge && rawKey.isNotBlank() && !busy){Text("保存在本机")}},
        dismissButton={TextButton({rawKey="";editKey=false}) {Text("取消")}}
    )
}
