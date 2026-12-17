package com.lxpure.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.core.musicsdk.LrcParser
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.core.catalog.QqPersonalCatalogueSettings
import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.core.sync.LxBackupList
import com.lxpure.music.core.sync.LxBackupPreview
import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.core.sync.DesktopDeviceStore
import com.lxpure.music.core.sync.LxSyncDevice
import com.lxpure.music.core.sync.LxAutoSync
import com.lxpure.music.core.userapi.DesktopSourceLibrary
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
    val temp=Files.createTempDirectory("lx-app-ui-proof")
    try {
        val host=DesktopSourceLibrary(temp.resolve("sources"))
        val script=host.parse("/** @name 合成静音源 */\nlx.send(lx.EVENT_NAMES.inited,{sources:{}});").single()
        host.import(listOf(script),setOf("audio.synthetic.example"))
        val ledger=DesktopLxLedger(temp.resolve("ledger"))
        val a=Track("local_mock","合成曲 · 月光洒在长长的海平面上","合成乐手",
            album="宽屏排布验证",source=MusicSource.LOCAL,localUri="fixtures/silent-example.flac")
        val b=Track("wy_118209","合成曲 · 灯塔", "合成乐手",album="验证",source=MusicSource.WY,songmid="118209")
        val sampleList=kotlinx.coroutines.runBlocking {
            val list=ledger.create("我的宽屏演示歌单")
            ledger.create("合成超长歌单 · 沿着海岸线走到灯塔后抬头看看今晚的星空")
            ledger.addTrack(list,b)
            ledger.setFavorite(b,true)
            list
        }
        val track=checkNotNull(toLxTrack(b))
        val backup=LxBackupPreview(List(5) { i -> LxBackupList("fixture-"+i,
            "合成歌单 "+(i+1)+" · 沿着海岸线走到灯塔以后抬头看看今晚的星空",listOf(track)) },2)
        val backupScene=ImageComposeScene(820,760,Density(2f)) {
            LxPureTheme(ThemeMode.DARK) {
                Surface(Modifier.fillMaxSize(),color=LocalLxColors.current.background) {
                    Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(9.dp)) {
                        Text("导入洛雪歌单",style=MaterialTheme.typography.headlineSmall)
                        DesktopBackupSummary(backup)
                    }
                }
            }
        }
        try {
            repeat(2) { backupScene.render(it*16_666_667L).close() }
            backupScene.render(44_000_000L).use { image ->
                val frame=directory.resolve("lx-backup-200-pct.png")
                requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { Files.write(frame,it.bytes) }
                check(Files.size(frame)>12_000) { "Backup summary at 200% unexpectedly blank." }
                println("PASS actual backup summary at 200% with long Chinese playlist labels")
            }
        } finally { backupScene.close() }
        val account=QqPersonalCatalogueSettings(temp.resolve("synthetic-catalogue"))
        listOf(false,true).forEach { saved ->
            if(saved) account.save("qmk-synthetic-proof-001")
            val size=if(saved) 980 to 850 else 960 to 640
            val scale=if(saved) 2f else 1f
            val frame=ImageComposeScene(size.first,size.second,Density(scale)) {
                LxPureTheme(ThemeMode.DARK) {
                    Surface(Modifier.fillMaxSize(),color=LocalLxColors.current.background) {
                        DesktopQqCatalogPane(account,if(saved) QqCatalogPaneMode.Search else QqCatalogPaneMode.Discover,
                            if(saved) "合成示例" else "",null,false,{},{_,_->},{_,_->})
                    }
                }
            }
            try {
                repeat(3) { frame.render(it*19_000_000L).close() }
                frame.render(66_000_000L).use { image ->
                    val file=directory.resolve(if(saved) "lx-qq-search-200-pct.png" else "lx-qq-consent.png")
                    requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {Files.write(file,it.bytes)}
                    check(Files.size(file)>8_000) { "QQ catalogue preview is unexpectedly blank." }
                    println("PASS opt-in QQ catalogue actual Skia screen scale="+scale+" synthetic; no network query")
                }
            } finally {frame.close()}
        }
        val store=DesktopPlaybackStore(temp.resolve("playback"))
        val realList=desktopPlaylistViews(ledger.view.value.lists,emptyList()).single{it.id==sampleList}
        val added=requireNotNull(planPrivatePlaylistAdd(realList,a))
        store.save(DesktopPlaybackProfile(local=listOf(a),recent=listOf(b,a),localLoved=setOf(a.id),
            privatePlaylistRows=listOf(added)))
        val previewSync=LxAutoSync(ledger,object: DesktopDeviceStore {
            override fun load():LxSyncDevice?=null
            override fun save(device:LxSyncDevice)=error("Synthetic render must not contact an account.")
            override fun forget()=Unit
        })
        try { DesktopSession(silent=true,store=store).use { session ->
            listOf("library","settings","sources","search","discover","discover-200","sources-200","settings-200","downloads-200","playlist-200","favourites-200","add-playlist-200","add-playlist-100").forEachIndexed { index,pane ->
                val width=if(index%2==0)1080 else 900
                val height=if(index%2==0)710 else 880
                val scale=if(pane.endsWith("-200"))2f else if(index%2==0)1f else 1.5f
                val scene=ImageComposeScene(width,height,Density(scale)) {
                    LxPureTheme(ThemeMode.DARK) {
                        Column(Modifier.fillMaxSize()) {
                            DesktopTitleStrip(false,false,{},{},{},{})
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                DesktopApp(session,null,null,null,host,null,proofPane=pane,
                                    proofCloud=ledger.view.value,proofSync=previewSync)
                            }
                        }
                    }
                }
                try {
                    repeat(10) { pass->
                        scene.render(pass*26_000_000L).close()
                        Thread.sleep(28)
                    }
                    scene.render(290_000_000L).use { image->
                        val output=directory.resolve("lx-app-proof-"+pane+".png")
                        requireNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {Files.write(output,it.bytes)}
                        check(Files.size(output)>10_000) {"App screen proof unexpectedly blank."}
                        println("PASS exact mounted application pane "+pane+" "+width+"×"+height)
                    }
                } finally {scene.close()}
            }
        } } finally { previewSync.close() }
    } finally { temp.toFile().deleteRecursively() }

}
