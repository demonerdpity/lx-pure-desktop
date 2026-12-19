package com.lxpure.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.theme.LocalLxColors

internal enum class DesktopDestination(val title:String,val icon:ImageVector) {
    Library("音乐库",Icons.Rounded.LibraryMusic),Search("搜索",Icons.Rounded.Search),
    Discover("发现",Icons.Rounded.Explore),Settings("设置",Icons.Rounded.Settings),
    Sources("音源",Icons.Rounded.Bolt)
}

internal data class SidebarPlaylistItem(
    val id:String,val name:String,val count:Int,val selected:Boolean,val onClick:()->Unit
)

@Composable internal fun DesktopNavigationShell(
    current:DesktopDestination,canSources:Boolean,change:(DesktopDestination)->Unit,
    modifier:Modifier=Modifier,
    activeShortcut:String?=null,
    onOpenFavorites:(()->Unit)?=null,
    onOpenLocal:(()->Unit)?=null,
    onOpenDownloads:(()->Unit)?=null,
    onOpenRecent:(()->Unit)?=null,
    playlists:List<SidebarPlaylistItem> = emptyList(),
    onCreatePlaylist:(()->Unit)?=null,
    content:@Composable ()->Unit
) {
    val color=LocalLxColors.current
    val pages=DesktopDestination.entries.filter { canSources || it!=DesktopDestination.Sources }
    BoxWithConstraints(modifier.fillMaxSize().background(color.background)) {
        if(maxWidth>=780.dp) {
            val highlightDestination=activeShortcut==null && playlists.none { it.selected }
            val hasShortcuts=onOpenFavorites!=null || onOpenLocal!=null || onOpenDownloads!=null || onOpenRecent!=null
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(220.dp).fillMaxHeight().background(color.surface)) {
                    // 上部固定区：一级浏览 + 我的音乐快捷入口
                    Column(Modifier.fillMaxWidth().padding(start=10.dp,end=10.dp,top=12.dp),
                        verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        SidebarGroupLabel("浏览")
                        listOf(DesktopDestination.Library,DesktopDestination.Discover,DesktopDestination.Search).forEach {
                            DestinationControl(it,highlightDestination && current==it,false,Modifier.fillMaxWidth(),change)
                        }
                        if(hasShortcuts) {
                            Spacer(Modifier.height(8.dp))
                            SidebarGroupLabel("我的音乐")
                            onOpenFavorites?.let { open ->
                                SidebarRow(Icons.Rounded.FavoriteBorder,"我喜欢的",activeShortcut=="favorites",Modifier.fillMaxWidth(),onClick=open)
                            }
                            onOpenLocal?.let { open ->
                                SidebarRow(Icons.Rounded.FolderOpen,"本地音乐",activeShortcut=="local",Modifier.fillMaxWidth(),onClick=open)
                            }
                            onOpenDownloads?.let { open ->
                                SidebarRow(Icons.Rounded.Download,"离线下载",activeShortcut=="downloads",Modifier.fillMaxWidth(),onClick=open)
                            }
                            onOpenRecent?.let { open ->
                                SidebarRow(Icons.Rounded.History,"最近播放",activeShortcut=="recent",Modifier.fillMaxWidth(),onClick=open)
                            }
                        }
                    }
                    // 中部可滚动歌单区
                    if(playlists.isNotEmpty() || onCreatePlaylist!=null) {
                        Column(Modifier.weight(1f).fillMaxWidth().padding(start=10.dp,end=10.dp,top=10.dp)
                            .verticalScroll(rememberScrollState())) {
                            Row(Modifier.fillMaxWidth().height(28.dp),verticalAlignment=Alignment.CenterVertically) {
                                SidebarGroupLabel("我的歌单",Modifier.weight(1f))
                                if(onCreatePlaylist!=null) SidebarAddButton(onCreatePlaylist)
                            }
                            Column(verticalArrangement=Arrangement.spacedBy(3.dp)) {
                                playlists.forEach { item ->
                                    SidebarRow(
                                        icon=Icons.AutoMirrored.Rounded.QueueMusic,
                                        label=item.name,
                                        picked=item.selected,
                                        modifier=Modifier.fillMaxWidth(),
                                        role=Role.Button,
                                        trailing={
                                            Text(item.count.toString(),
                                                style=MaterialTheme.typography.labelSmall,
                                                color=if(item.selected) LocalLxColors.current.accent else LocalLxColors.current.textTertiary,
                                                maxLines=1)
                                        },
                                        onClick=item.onClick
                                    )
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    // 底部固定工具区
                    Box(Modifier.fillMaxWidth().height(1.dp).background(color.hairline))
                    Column(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=10.dp),
                        verticalArrangement=Arrangement.spacedBy(3.dp)) {
                        if(canSources) {
                            DestinationControl(DesktopDestination.Sources,highlightDestination && current==DesktopDestination.Sources,false,Modifier.fillMaxWidth(),change)
                        }
                        DestinationControl(DesktopDestination.Settings,highlightDestination && current==DesktopDestination.Settings,false,Modifier.fillMaxWidth(),change)
                    }
                }
                Box(Modifier.width(1.dp).fillMaxHeight().background(color.hairline))
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=3.dp),
                    horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    pages.forEach{ DestinationControl(it,it==current,true,Modifier.weight(1f),change) }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        }
    }
}

@Composable private fun SidebarGroupLabel(label:String,modifier:Modifier=Modifier) {
    val lx=LocalLxColors.current
    Text(label,style=MaterialTheme.typography.labelSmall,color=lx.textTertiary,
        modifier=modifier.padding(start=10.dp,top=4.dp,bottom=4.dp))
}

@Composable private fun SidebarRow(
    icon:ImageVector,label:String,picked:Boolean,modifier:Modifier=Modifier,
    role:Role=Role.Tab,trailing:(@Composable ()->Unit)?=null,onClick:()->Unit
) {
    val lx=LocalLxColors.current
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val marker=if(picked)lx.accent else if(hovered)lx.textPrimary else lx.textSecondary
    val background=when {
        picked->lx.accentSoft
        hovered->lx.hairline.copy(alpha=.7f)
        else->Color.Transparent
    }
    Box(modifier.height(40.dp).clip(RoundedCornerShape(10.dp)).background(background)
        .semantics { selected=picked }
        .clickable(interactionSource=interaction,indication=null,role=role,onClick=onClick)
    ) {
        if(picked) {
            Box(Modifier.align(Alignment.CenterStart).padding(start=4.dp).size(width=3.dp,height=18.dp)
                .clip(RoundedCornerShape(2.dp)).background(lx.accent))
        }
        Row(Modifier.fillMaxSize().padding(start=12.dp,end=10.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Icon(icon,null,Modifier.size(18.dp),tint=marker)
            Text(label,
                style=MaterialTheme.typography.labelLarge.copy(
                    fontWeight=if(picked)FontWeight.SemiBold else FontWeight.Normal),
                color=marker,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
            trailing?.invoke()
        }
    }
}

@Composable private fun SidebarAddButton(onClick:()->Unit) {
    val lx=LocalLxColors.current
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(Modifier.size(26.dp).clip(RoundedCornerShape(8.dp))
        .background(if(hovered)lx.hairline else Color.Transparent)
        .clickable(interactionSource=interaction,indication=null,role=Role.Button,onClick=onClick)
        .semantics { contentDescription="新建歌单" },
        contentAlignment=Alignment.Center) {
        Icon(Icons.Rounded.Add,null,Modifier.size(16.dp),tint=if(hovered)lx.textPrimary else lx.textSecondary)
    }
}

@Composable private fun ShortcutHint(label:String) {
    val lx=LocalLxColors.current
    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(lx.hairline).padding(horizontal=5.dp,vertical=2.dp)) {
        Text(label,style=MaterialTheme.typography.labelSmall,color=lx.textTertiary,maxLines=1)
    }
}

@Composable private fun DestinationControl(
    item:DesktopDestination,picked:Boolean,compact:Boolean,modifier:Modifier,choose:(DesktopDestination)->Unit
) {
    val lx=LocalLxColors.current
    val interaction=remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val marker=if(picked)lx.accent else if(hovered)lx.textPrimary else lx.textSecondary
    val background=when {
        picked->lx.accentSoft
        hovered->if(compact)lx.hairline else lx.hairline.copy(alpha=.7f)
        else->Color.Transparent
    }
    val shape=RoundedCornerShape(if(compact)14.dp else 10.dp)
    val root=modifier.height(if(compact)52.dp else 40.dp).clip(shape).background(background)
        .semantics { selected=picked }
        .clickable(interactionSource=interaction,indication=null,role=Role.Tab){choose(item)}
    if(compact) {
        Column(root,verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
            Icon(item.icon,null,Modifier.size(17.dp),tint=marker)
            Spacer(Modifier.height(3.dp))
            Text(item.title,style=MaterialTheme.typography.labelSmall,color=marker,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    } else {
        Box(root) {
            if(picked) {
                Box(Modifier.align(Alignment.CenterStart).padding(start=4.dp).size(width=3.dp,height=18.dp)
                    .clip(RoundedCornerShape(2.dp)).background(lx.accent))
            }
            Row(Modifier.fillMaxSize().padding(start=12.dp,end=10.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Icon(item.icon,null,Modifier.size(18.dp),tint=marker)
                Text(item.title,
                    style=MaterialTheme.typography.labelLarge.copy(
                        fontWeight=if(picked)FontWeight.SemiBold else FontWeight.Normal),
                    color=marker,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                if(item==DesktopDestination.Search) ShortcutHint("Ctrl+K")
            }
        }
    }
}
