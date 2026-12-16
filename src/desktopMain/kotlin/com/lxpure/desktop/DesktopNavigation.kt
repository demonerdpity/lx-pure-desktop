package com.lxpure.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
        if(maxWidth>=820.dp) {
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(148.dp).fillMaxHeight().padding(start=12.dp,end=10.dp,top=19.dp,bottom=12.dp),
                    verticalArrangement=Arrangement.spacedBy(7.dp)) {
                    pages.forEach {
                        DestinationControl(it,current==it,false,Modifier.fillMaxWidth(),change)
                        if(it==DesktopDestination.Discover) Spacer(Modifier.height(7.dp))
                    }
                }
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
@Composable private fun DestinationControl(
    item:DesktopDestination,picked:Boolean,compact:Boolean,modifier:Modifier,choose:(DesktopDestination)->Unit
) {
    val lx=LocalLxColors.current
    val marker=if(picked)lx.accent else lx.textSecondary
    val background=if(picked)lx.accent.copy(alpha=.13f) else lx.background
    val root=modifier.height(if(compact)52.dp else 43.dp).clip(RoundedCornerShape(14.dp)).background(background)
        .semantics { selected=picked }.clickable(role=Role.Tab){choose(item)}
    if(compact) {
        Column(root,verticalArrangement=Arrangement.Center,horizontalAlignment=Alignment.CenterHorizontally) {
            Icon(item.icon,null,Modifier.size(17.dp),tint=marker)
            Spacer(Modifier.height(3.dp))
            Text(item.title,style=MaterialTheme.typography.labelSmall,color=marker,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    } else {
        Row(root.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(11.dp)) {
            Icon(item.icon,null,Modifier.size(19.dp),tint=marker)
            Text(item.title,style=MaterialTheme.typography.labelLarge,color=marker,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
}
