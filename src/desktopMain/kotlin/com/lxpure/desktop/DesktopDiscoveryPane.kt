package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.catalog.RecognizedPlaylistShare
import com.lxpure.music.core.catalog.officialDiscoverPages
import com.lxpure.music.core.catalog.recognizePlaylistShare
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.GlassCard
import com.lxpure.music.ui.components.BentoCollectionCard
import com.lxpure.music.ui.components.PlaylistLibraryRow
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.theme.LocalLxColors

@Composable internal fun DesktopDiscoveryPane(
    sections:List<LocalDiscoverySection>,own:List<DesktopLocalPlaylist>,canQq:Boolean,current:Track?,playing:Boolean,
    onBack:()->Unit,onImport:()->Unit,onPrivateList:(String)->Unit,onQq:()->Unit,
    onOfficial:(String)->Unit,onPlay:(List<Track>,Int)->Unit,onMore:(Track)->Unit,onNetworkImport:()->Unit={}
) {
    val colors=LocalLxColors.current
    var selected by remember {mutableIntStateOf(0)}
    var requestedSection by remember {mutableStateOf<String?>(null)}
    val opened=sections.firstOrNull {it.label==requestedSection}
    if(opened!=null) {
        DesktopLocalTrackListPane(opened.label,opened.label,opened.detail,opened.tracks,current,playing,
            onBack={requestedSection=null},onDelete=null,onPlay=onPlay,onMore=onMore)
        return
    }
    Column(Modifier.fillMaxSize().padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            IconButton(onBack){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回")}
            Text("发现",style=MaterialTheme.typography.headlineMedium)
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("本机发现","官方浏览").forEachIndexed { index,label ->
                FilterChip(selected==index,{selected=index},label={Text(label)})
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f),verticalArrangement=Arrangement.spacedBy(9.dp)) {
            if(selected==0) {
                item {
                    Text("用已有音乐整理今日混音。未接入的音乐平台不会在这里自动查询。",color=colors.textSecondary)
                }
                if(sections.isEmpty()) item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                            Text("先添加一些音乐",style=MaterialTheme.typography.titleMedium)
                            Text("打开本地音频、导入本地歌单，或连接你已有的洛雪同步服务。",color=colors.textSecondary)
                        }
                    }
                }
                if(sections.isNotEmpty()) item {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns=if(maxWidth>=850.dp && sections.size>=4)4 else 2
                        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                            sections.chunked(columns).forEach { row ->
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                                    row.forEach { section ->
                                        val style=when(section.label) {
                                            "今日混音" -> Icons.Rounded.AutoAwesome to Color(0xFF38BDF8)
                                            "最近听过" -> Icons.Rounded.History to Color(0xFFA78BFA)
                                            "我的收藏" -> Icons.Rounded.Favorite to Color(0xFFFB7185)
                                            else -> Icons.Rounded.MusicNote to Color(0xFF34D399)
                                        }
                                        BentoCollectionCard(section.label,section.tracks.size.toString()+" 首",style.first,style.second,
                                            onClick={requestedSection=section.label},modifier=Modifier.weight(1f))
                                    }
                                    repeat(columns-row.size){Spacer(Modifier.weight(1f))}
                                }
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                        Text("本地歌单",style=MaterialTheme.typography.titleMedium)
                        Row {
                            TextButton(onImport){Text("导入 M3U")}
                            TextButton(onNetworkImport){Text("添加 HTTPS 歌单")}
                        }
                    }
                }
                itemsIndexed(own,key={_,list->"private-"+list.id}) { _,list ->
                    PlaylistLibraryRow(list.title,list.trackIds.size,null,false){onPrivateList(list.id)}
                }
            } else {
                item {
                    Text("网页榜单会打开系统浏览器；本机不会抓取网页或读取你的账号。",color=colors.textSecondary)
                }
                if(canQq) item {
                    GlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text("QQ 音乐个人接口",style=MaterialTheme.typography.titleMedium)
                            Text("可选、本机默认关闭。需要本人向 QQ 音乐取得个人授权。",color=colors.textSecondary)
                            TextButton(onQq){Text("打开应用内 QQ 音乐")}
                        }
                    }
                }
                itemsIndexed(officialDiscoverPages,key={_,entry->entry.site.code}) {_,entry->
                    ListItem(headlineContent={Text(entry.name,maxLines=1,overflow=TextOverflow.Ellipsis)},
                        trailingContent={TextButton({onOfficial(entry.page)}){Text("在浏览器打开")}})
                }
            }
        }
    }
}

@Composable internal fun DesktopRecognizedShareDialog(
    onDismiss:()->Unit,canQq:Boolean,onOfficial:(String)->Unit,onQq:(Long)->Unit
) {
    var input by remember {mutableStateOf("")}
    var result by remember {mutableStateOf<RecognizedPlaylistShare?>(null)}
    var invalid by remember {mutableStateOf(false)}
    fun verify() {
        result=recognizePlaylistShare(input)
        invalid=result==null
    }
    AlertDialog(onDismissRequest=onDismiss,title={Text("识别分享歌单")},
        text={Column(Modifier.heightIn(max=270.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(9.dp)) {
            Text("粘贴 QQ 音乐、网易云或酷我的完整官方歌单链接。识别不联网。")
            OutlinedTextField(input,{if(it.length<=2048){input=it;result=null;invalid=false}},
                Modifier.fillMaxWidth(),singleLine=true,label={Text("粘贴官方歌单链接")})
            if(invalid) Text("没有识别到唯一的官方歌单链接。短链接需要先在原平台打开，再复制完整链接。")
            result?.let { found ->
                Text("已识别：${found.site.displayName}")
                if(found.qqId!=null && canQq) {
                    Text("使用已授权的 QQ 音乐个人接口，可预览后建立副本。")
                    TextButton({onQq(found.qqId)}) {Text("前往 QQ 音乐歌单预览")}
                } else Text("目前仅能打开此平台的官方页，不会自动导入曲目。")
                TextButton({onOfficial(found.page)}) {Text("在浏览器打开官方页")}
            }
        }},confirmButton={TextButton(::verify,enabled=input.isNotBlank()){Text("识别")}},
        dismissButton={TextButton(onDismiss){Text("关闭")}})
}

@Composable internal fun DesktopLocalPlaylistSummary(proposal:LocalPlaylistProposal) {
    Column(Modifier.heightIn(max=250.dp).verticalScroll(rememberScrollState()),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text(proposal.playlist.title,style=MaterialTheme.typography.titleMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
        Text("保留 ${proposal.songs.size} 首本地曲目的顺序。不会复制或上传音频，也不会加入同步歌单。")
        if(proposal.skipped>0)Text("略过 ${proposal.skipped} 个重复、不可用或非本机条目。")
        proposal.songs.take(4).forEach {Text("• "+it.title,maxLines=1,overflow=TextOverflow.Ellipsis)}
    }
}

@Composable internal fun DesktopLocalTrackListPane(
    id:String,title:String,description:String,tracks:List<Track>,current:Track?,playing:Boolean,
    onBack:()->Unit,onDelete:(()->Unit)?,onPlay:(List<Track>,Int)->Unit,onMore:(Track)->Unit
) {
    var filter by remember(id){mutableStateOf("")}
    val matched=remember(tracks,filter){tracks.filter { filter.isBlank() ||
        listOf(it.title,it.artist,it.album).any { field->field.contains(filter.trim(),ignoreCase=true) } }}
    Column(Modifier.fillMaxSize().padding(18.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            IconButton(onBack){Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回")}
            Text(title,Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,maxLines=1,overflow=TextOverflow.Ellipsis)
            if(onDelete!=null)TextButton(onDelete) {Text("移除歌单")}
        }
        Text(description,color=LocalLxColors.current.textSecondary)
        OutlinedTextField(filter,{filter=it.take(120)},Modifier.fillMaxWidth(),singleLine=true,label={Text("筛选曲目")})
        TextButton({onPlay(matched,0)},enabled=matched.isNotEmpty()){Text("播放全部 · "+matched.size+" 首")}
        LazyColumn(Modifier.weight(1f)) {
            if(matched.isEmpty()) item {
                Text(if(filter.isBlank())"没有可用的本地曲目。" else "没有匹配的曲目。")
            }
            itemsIndexed(matched,key={_,song->song.id}) {index,song->
                TrackListItem(song,song.id==current?.id,playing,onClick={onPlay(matched,index)},
                    onMoreClick={onMore(song)},indexLabel=index+1,showSourceBadge=true)
            }
        }
    }
}
