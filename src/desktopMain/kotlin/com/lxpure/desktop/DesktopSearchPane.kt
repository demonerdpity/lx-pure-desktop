package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.theme.LocalLxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable internal fun DesktopSearchPane(
    seed:String, all:List<Track>, current:Track?, playing:Boolean, onBack:()->Unit,
    onPlay:(List<Track>,Int)->Unit,onMore:(Track)->Unit,onCatalogue:((String)->Unit)?=null,
    history:List<String> = emptyList(),onSaveSearch:(String)->Unit={},onClearSearch:()->Unit={}
) {
    val colors=LocalLxColors.current
    val inputFocus=remember {FocusRequester()}
    LaunchedEffect(Unit) {inputFocus.requestFocus()}
    var query by remember(seed){mutableStateOf(seed)}
    var scope by remember {mutableStateOf<MusicSource?>(null)}
    var results by remember {mutableStateOf<List<Track>>(emptyList())}
    var ready by remember {mutableStateOf(false)}
    var immediate by remember {mutableStateOf(0)}
    var confirmClear by remember {mutableStateOf(false)}
    fun submit() {
        if(query.isNotBlank()) {onSaveSearch(query);immediate++}
    }
    val platforms=remember(all) {
        listOf<MusicSource?>(null)+all.map(Track::source).distinct().sortedBy { it.ordinal }
    }
    LaunchedEffect(query,scope,all,immediate) {
        ready=false
        if(query.isBlank()) {results=emptyList();return@LaunchedEffect}
        delay(110)
        results=withContext(Dispatchers.Default) { DesktopCatalogueSearch.query(query,scope,all.asSequence()) }
        ready=true
    }
    Column(Modifier.fillMaxSize().padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack,"返回音乐库") }
            Text("搜索",Modifier.weight(1f),style=MaterialTheme.typography.headlineLarge)
            if(onCatalogue!=null) TextButton({onCatalogue(query)}){Text("搜 QQ 音乐")}
        }
        OutlinedTextField(query,{if(it.length<=240)query=it},modifier=Modifier.fillMaxWidth().focusRequester(inputFocus),singleLine=true,
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={submit()}),
            shape=RoundedCornerShape(28.dp),leadingIcon={Icon(Icons.Rounded.Search,null)},
            trailingIcon={if(query.isNotBlank()) TextButton(::submit){Text("搜索")}},label={Text("搜索本地、网络歌单和已同步曲目")})
        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            itemsIndexed(platforms,key={_,v->v?.code?:"all"}) {_,platform->
                FilterChip(scope==platform,{scope=platform},label={Text(platform?.shortLabel ?: "聚合去重")})
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            if(query.isBlank() && history.isNotEmpty()) item {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    Text("搜索历史",style=MaterialTheme.typography.titleMedium)
                    TextButton({confirmClear=true}){Text("清空")}
                }
                LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                    itemsIndexed(history,key={i,term->term+"-"+i}) {_,term->
                        SuggestionChip({query=term;onSaveSearch(term);immediate++},
                            label={Text(term,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)},
                            modifier=Modifier.widthIn(max=190.dp))
                    }
                }
            }
            if (query.isBlank() || ready && results.isEmpty()) item {
                Text(if(query.isBlank()) "输入歌名、歌手或专辑。" else "没有找到匹配的曲目。",color=colors.textSecondary)
            }
            itemsIndexed(results,key={i,t->t.id+"-"+i}) {i,t->
                TrackListItem(t,current?.id==t.id,playing,onClick={onPlay(results,i)},onMoreClick={onMore(t)},indexLabel=i+1,showSourceBadge=true)
            }
        }
    }
    if(confirmClear) AlertDialog(onDismissRequest={confirmClear=false},
        title={Text("清空搜索历史？")},text={Text("只清除本机保存的搜索词。")},
        confirmButton={TextButton({confirmClear=false;onClearSearch()}){Text("清空")}},
        dismissButton={TextButton({confirmClear=false}){Text("取消")}})
}
