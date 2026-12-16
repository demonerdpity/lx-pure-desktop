package com.lxpure.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.core.musicsdk.LrcParser
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.theme.LxPureTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.EncodedImageFormat
import java.nio.file.Files
import java.nio.file.Path

internal fun renderPreview(directory: Path) {
    Files.createDirectories(directory)
    val state=PlayerState(
        queue=listOf(Track(id="fixture",title="沿海归途",artist="轻雪室内乐团",album="盐雾与灯塔",
            durationMs=230000,coverUrl="lx-fixture:coast")),currentIndex=0,isPlaying=true,
        canSkipNext=true,canSkipPrevious=true,activeProviderName="已授权音源",activeQualityBadge="Hi-Res 无损",
        durationMs=230000,ambientPalette=AmbientPalette(Color(0xff244c64),Color(0xff533a56),Color(0xff63b6db)),
        lyrics=LrcParser.parse("[00:09.00]雾落在灯塔侧面\n[00:24.00]晚风沿着海岸回家\n[00:39.00]下一站见")
    )
    val progress=MutableStateFlow(PlaybackProgress(29000,230000))
    listOf(
        Triple("lx-pure-player-wide",1120,700),
        Triple("lx-pure-player-compact",760,570),
        Triple("lx-pure-player-portrait-reference",430,800)
    ).forEach { (key,w,h) ->
        val scene=ImageComposeScene(w,h,Density(1f)) {
            LxPureTheme(ThemeMode.DARK) { SharedMobilePlayer(state,progress,animatedBackground=false) }
        }
        try {
            repeat(2) { scene.render(it*16_666_667L).close() }
            scene.render(44_000_000L).use { image ->
                val dest=directory.resolve("$key.png")
                val encoded=requireNotNull(image.encodeToData(EncodedImageFormat.PNG))
                encoded.use { Files.write(dest,it.bytes) }
                check(Files.size(dest)>10_000) { "Compose render is unexpectedly blank." }
                println("PASS actual Skia Compose render: " + dest + " " + w + "×" + h)
            }
        } finally { scene.close() }
    }

    listOf(Triple(1120,420,1f),Triple(920,760,2f),Triple(1020,440,1.25f)).forEachIndexed { index,(w,h,ratio) ->
        val scene=ImageComposeScene(w,h,Density(ratio)) {
            LxPureTheme(if(index==2) ThemeMode.LIGHT else ThemeMode.DARK) {
                Column(Modifier.fillMaxSize().background(LocalLxColors.current.background).verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("音乐库",style=MaterialTheme.typography.headlineLarge,color=LocalLxColors.current.textPrimary)
                    DesktopLibraryTiles(18,24,7,2) { }
                }
            }
        }
        try {
            repeat(2) { scene.render(it*16_666_667L).close() }
            scene.render(44_000_000L).use { image ->
                val output=directory.resolve("lx-library-fixture-"+index+".png")
                requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { Files.write(output,it.bytes) }
                check(Files.size(output)>8_000) { "Shared library render is unexpectedly blank." }
                println("PASS original collection cards in Skia " + w + "×" + h + " scale=" + ratio)
            }
        } finally { scene.close() }
    }
}
