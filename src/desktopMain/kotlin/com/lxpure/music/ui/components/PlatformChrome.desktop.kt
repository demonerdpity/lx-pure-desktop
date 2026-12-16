package com.lxpure.music.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import com.lxpure.music.ui.theme.LocalLxColors

// Desktop windows have no Android system-bar icons to synchronize.
@Composable actual fun SyncDialogSystemBars(
    useLightSystemBars: Boolean, useLightStatusBars: Boolean, useLightNavigationBars: Boolean
) = Unit

@Composable actual fun AlbumArtwork(
    url: String?, contentDescription: String?, size: Dp, cornerRadius: Dp, modifier: Modifier, isThumbnail: Boolean
) {
    val colors=LocalLxColors.current
    val loader=LocalDesktopArtwork.current
    val thumbnail=isThumbnail || size.value<=144f
    val image by produceState<ImageBitmap?>(null,url,thumbnail,loader) {
        value=null
        if(url!=null && loader!=null) value=loader.image(url,thumbnail)
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(cornerRadius)).background(
            Brush.linearGradient(
                if (url?.startsWith("lx-fixture:")==true) listOf(Color(0xff294664),Color(0xff202449),Color(0xff563d56))
                else listOf(colors.surfaceElevated, colors.surface)
            )
        ),
        contentAlignment=Alignment.Center
    ) {
        val bitmap=image
        if(bitmap!=null) Image(bitmap,contentDescription,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, contentDescription, Modifier.size(size*.34f),
            tint=colors.accent.copy(alpha=0.66f))
    }
}
