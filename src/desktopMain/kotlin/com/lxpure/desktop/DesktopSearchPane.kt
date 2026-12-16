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
    onPlay:(List<Track>,Int)->Unit,onMore:(Track)->Unit
) {
    val colors=LocalLxColors.current
    var query by remember(seed){mutableStateOf(seed)}
    var scope by remember {mutableStateOf<MusicSource?>(null)}
    var results by remember {mutableStateOf<List<Track>>(emptyList())}
    var ready by remember {mutableStateOf(false)}
    var immediate by remember {mutableStateOf(0)}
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
            Text("搜索",style=MaterialTheme.typography.headlineLarge)
        }
        OutlinedTextField(query,{if(it.length<=240)query=it},modifier=Modifier.fillMaxWidth(),singleLine=true,
            keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={immediate++}),
            shape=RoundedCornerShape(28.dp),leadingIcon={Icon(Icons.Rounded.Search,null)},label={Text("搜索本地及已同步曲目")})
        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            itemsIndexed(platforms,key={_,v->v?.code?:"all"}) {_,platform->
                FilterChip(scope==platform,{scope=platform},label={Text(platform?.shortLabel ?: "聚合去重")})
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            if (query.isBlank() || ready && results.isEmpty()) item {
                Text(if(query.isBlank()) "输入歌名、歌手或专辑。" else "没有找到匹配的曲目。",color=colors.textSecondary)
            }
            itemsIndexed(results,key={i,t->t.id+"-"+i}) {i,t->
                TrackListItem(t,current?.id==t.id,playing,onClick={onPlay(results,i)},onMoreClick={onMore(t)},indexLabel=i+1,showSourceBadge=true)
            }
        }
    }
}
