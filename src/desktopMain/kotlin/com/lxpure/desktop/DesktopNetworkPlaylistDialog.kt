package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.theme.LocalLxColors
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun DesktopNetworkPlaylistDialog(
    session:DesktopSession,onDismiss:()->Unit,onAdded:(String,Boolean)->Unit
) {
    val scope=rememberCoroutineScope()
    val colors=LocalLxColors.current
    var address by remember {mutableStateOf("")}
    var proposal by remember {mutableStateOf<DesktopNetworkPlaylistProposal?>(null)}
    var lyrics by remember {mutableStateOf(false)}
    var busy by remember {mutableStateOf(false)}
    var problem by remember {mutableStateOf<String?>(null)}
    fun preview(){
        val input=address.trim()
        if(busy || input.isBlank())return
        busy=true;problem=null
        scope.launch {
            val outcome=withContext(Dispatchers.IO) {runCatching {previewNetworkPlaylist(input)}}
            busy=false
            outcome.onSuccess{proposal=it}.onFailure{problem=it.message?:"暂时无法读取网络歌单。"}
        }
    }
    fun add(item:DesktopNetworkPlaylistProposal){
        if(busy)return
        busy=true;problem=null
        scope.launch {
            val outcome=runCatching {session.saveNetworkPlaylist(item,lyrics)}
            busy=false
            outcome.onSuccess{onAdded(item.playlist.id,it)}
                .onFailure{problem=it.message?:"未能保存歌单。"}
        }
    }
    val selected=proposal
    AlertDialog(onDismissRequest={if(!busy)onDismiss()},title={Text("添加 HTTPS 歌单或音频")},
        text={Column(Modifier.heightIn(max=385.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            if(selected==null) {
                Text("输入你有权播放的公网 M3U、M3U8、FLAC、WAV 或 MP3 链接。不会导入 HLS，也不需要音源脚本。")
                OutlinedTextField(address,{value->if(value.length<=2048){address=value;problem=null}},
                    Modifier.fillMaxWidth(),singleLine=true,enabled=!busy,label={Text("HTTPS 链接")})
            } else {
                Text(selected.playlist.title,style=MaterialTheme.typography.titleMedium)
                Text("${URI(selected.playlist.origin).host} · ${selected.playlist.rows.size} 首 · 只保存在本机",
                    color=colors.textSecondary)
                selected.playlist.rows.take(8).forEach{track->
                    Text(track.title,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                if(selected.playlist.rows.size>8)Text("还有 ${selected.playlist.rows.size-8} 首")
                if(selected.skipped>0)Text("跳过 ${selected.skipped} 条跨域、重复或不可用条目。",color=colors.textSecondary)
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Checkbox(lyrics,{lyrics=it},enabled=!busy)
                    Text("播放时从同一网站读取同名 LRC 歌词")
                }
                Text("预览不会请求歌曲或歌词。不发送到洛雪、QQ 音乐或歌词服务。",
                    color=colors.textSecondary)
            }
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            problem?.let {Text(it,color=colors.danger)}
        }},
        confirmButton={TextButton({if(selected==null)preview() else add(selected)},enabled=!busy&&address.isNotBlank()) {
            Text(if(selected==null)"读取" else "添加到本机")
        }},
        dismissButton={TextButton({if(selected==null)onDismiss() else {proposal=null;problem=null}},enabled=!busy) {
            Text(if(selected==null)"取消" else "返回")
        }})
}
