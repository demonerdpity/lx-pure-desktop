package com.lxpure.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Explore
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

@Composable internal fun DesktopNavigationShell(
    current:DesktopDestination,canSources:Boolean,change:(DesktopDestination)->Unit,
    modifier:Modifier=Modifier, content:@Composable ()->Unit
) {
    val color=LocalLxColors.current
    val pages=DesktopDestination.entries.filter { canSources || it!=DesktopDestination.Sources }
    BoxWithConstraints(modifier.fillMaxSize().background(color.background)) {
        if(maxWidth>=780.dp) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(196.dp).fillMaxHeight().background(color.surface)
                    .padding(start=10.dp,end=10.dp,top=14.dp,bottom=12.dp),
                    verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    SidebarGroupLabel("发现与乐库")
                    listOf(DesktopDestination.Library,DesktopDestination.Discover,DesktopDestination.Search).forEach {
                        DestinationControl(it,current==it,false,Modifier.fillMaxWidth(),change)
                    }
                    Spacer(Modifier.height(10.dp))
                    SidebarGroupLabel("管理")
                    listOf(DesktopDestination.Settings,DesktopDestination.Sources).forEach {
                        if(canSources || it!=DesktopDestination.Sources)
                            DestinationControl(it,current==it,false,Modifier.fillMaxWidth(),change)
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

@Composable private fun SidebarGroupLabel(label:String) {
    val lx=LocalLxColors.current
    Text(label,style=MaterialTheme.typography.labelSmall,color=lx.textTertiary,
        modifier=Modifier.padding(start=10.dp,top=4.dp,bottom=4.dp))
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
            Row(Modifier.fillMaxSize().padding(start=12.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Icon(item.icon,null,Modifier.size(18.dp),tint=marker)
                Text(item.title,
                    style=MaterialTheme.typography.labelLarge.copy(
                        fontWeight=if(picked)FontWeight.SemiBold else FontWeight.Normal),
                    color=marker,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                if(item==DesktopDestination.Search) {
                    Box(Modifier.clip(RoundedCornerShape(5.dp)).background(lx.hairline)
                        .padding(horizontal=5.dp,vertical=2.dp)) {
                        Text("Ctrl+K",style=MaterialTheme.typography.labelSmall,color=lx.textTertiary,maxLines=1)
                    }
                }
            }
        }
    }
}
