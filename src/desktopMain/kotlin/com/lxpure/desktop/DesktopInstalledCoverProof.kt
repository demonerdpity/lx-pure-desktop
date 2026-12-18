package com.lxpure.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.components.DesktopArtworkCache
import com.lxpure.music.ui.components.LocalDesktopArtwork
import com.lxpure.music.ui.theme.LxPureTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.awt.Rectangle
import java.awt.Robot
import java.awt.image.BufferedImage
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.abs

/** Samples actual screen pixels from the packaged app's real song page, not from the decoded bitmap. */
internal fun verifyInstalledVisibleCover(url:String,proof:Path) {
    require(System.getenv("GITHUB_ACTIONS")=="true" && System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" &&
        System.getenv("LX_CI_SYNTHETIC")=="1")
    val uri=URI(url)
    require(uri.scheme=="https" && uri.host=="raw.githubusercontent.com" &&
        uri.path.matches(Regex("/demonerdpity/lx-pure-desktop/[a-f0-9]{40}/tools/fixtures/public-online/synth-cover.webp")) &&
        uri.rawQuery==null && uri.userInfo==null)
    Files.writeString(proof,"START installed cover")
    application {
        val imageUrl=remember { mutableStateOf<String?>(null) }
        val cache=remember { DesktopArtworkCache(setOf(uri.host)) }
        val time=remember { MutableStateFlow(PlaybackProgress(durationMs=90_000L)) }
        val state=rememberWindowState(width=860.dp,height=610.dp)
        Window(onCloseRequest={exitApplication()},title="LX synthetic cover proof",state=state,undecorated=true) {
            val frame=window
            LxPureTheme(ThemeMode.DARK) {
                CompositionLocalProvider(LocalDesktopArtwork provides cache) {
                    Box(Modifier.fillMaxSize()) {
                        val song=Track("wy_cover-proof","封面实装验证","合成素材",album="合成专辑",
                            coverUrl=imageUrl.value,source=MusicSource.WY,songmid="cover-proof")
                        SharedMobilePlayer(PlayerState(queue=listOf(song),currentIndex=0,durationMs=90_000L),
                            time,animatedBackground=false)
                    }
                }
            }
            LaunchedEffect(frame) {
                try {
                    withTimeout(7000) {while(!frame.isShowing || frame.width<400)delay(30)}
                    frame.toFront()
                    delay(1100)
                    val rect=Rectangle(frame.bounds)
                    val robot=Robot()
                    suspend fun capture():BufferedImage=withContext(Dispatchers.IO){robot.createScreenCapture(rect)}
                    val before=capture()
                    imageUrl.value=url
                    withTimeout(9000){while(cache.estimatedCacheBytes()==0)delay(80)}
                    delay(1000)
                    val after=capture()
                    val counts=IntArray(4)
                    for(y in 16 until after.height-80)for(x in 16 until after.width-16) {
                        val a=before.getRGB(x,y)
                        val b=after.getRGB(x,y)
                        if(abs((a shr 16 and 255)-(b shr 16 and 255))+
                            abs((a shr 8 and 255)-(b shr 8 and 255))+abs((a and 255)-(b and 255))>105) {
                            counts[(if(x<after.width/2)0 else 1)+(if(y<after.height/2)0 else 2)]++
                        }
                    }
                    ImageIO.write(after,"png",proof.resolveSibling("visible-cover-screen.png").toFile())
                    val count=counts.maxOrNull()?:0
                    check(count>=600) {"Fetched online cover did not visibly change real song page pixels: ${counts.toList()}"}
                    Files.writeString(proof,"PASS installed full song page: visible authorized WebP cover, ${counts.toList()} decisively changed pixels, screenshot ${after.width}x${after.height}")
                } catch(error:Exception) {
                    Files.writeString(proof,"FAIL installed cover: "+(error.message?:error.javaClass.simpleName))
                } finally {exitApplication()}
            }
        }
    }
}
