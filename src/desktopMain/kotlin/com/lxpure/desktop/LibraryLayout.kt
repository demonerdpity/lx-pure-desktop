package com.lxpure.desktop

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.components.BentoCollectionCard

/** Same Android collection elements and palettes; one row when wide, original 2×2 when narrow. */
@Composable internal fun DesktopLibraryTiles(
    favorites:Int,local:Int,recent:Int,offline:Int,
    karaokeCount:Int=0,karaokeReady:Int=0,
    onCollection:(String)->Unit) {
    val cards=listOf(
        Triple("我喜欢的","$favorites 首歌曲",Icons.Rounded.Favorite) to Color(0xFFFB7185),
        Triple("本地音乐","$local 首音频",Icons.Rounded.FolderOpen) to Color(0xFF38BDF8),
        Triple("离线下载","$offline 首离线",Icons.Rounded.DownloadDone) to Color(0xFF34D399),
        Triple("最近播放","$recent 条记录",Icons.Rounded.History) to Color(0xFFA78BFA),
        Triple("卡拉OK歌单","$karaokeCount 首 · 已就绪 $karaokeReady",Icons.Rounded.Mic) to Color(0xFFF59E0B)
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns=if(maxWidth>=740.dp) 5 else 2
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            for (row in cards.chunked(columns)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    for ((data,color) in row) BentoCollectionCard(data.first,data.second,data.third,color,
                        onClick={onCollection(data.first)},modifier=Modifier.weight(1f))
                }
            }
        }
    }
}
