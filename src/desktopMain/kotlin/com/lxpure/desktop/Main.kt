package com.lxpure.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.components.FloatingMiniPlayer
import com.lxpure.music.ui.player.FullPlayerScreen
import com.lxpure.music.ui.player.QueueBottomSheet
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPureTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.awt.FileDialog
import java.awt.Frame
import java.awt.SystemTray
import java.nio.file.Files
import java.nio.file.Path

fun main(args: Array<String>) {
    if (args.firstOrNull()=="--render-preview") {
        require(args.size==2)
        renderPreview(Path.of(args[1]))
        return
    }
    if (args.firstOrNull()=="--audio-smoke") {
        require(args.size==2) { "Provide exactly one synthetic audio file." }
        runBlocking {
            DesktopSession(silent=true).use { session ->
                session.open(listOf(Path.of(args[1])))
                check(session.state.value.isPlaying) { session.notice.value ?: "did not play" }
                check(session.state.value.activeQualityBadge=="FLAC · 96 kHz")
                withTimeout(4500) { while(session.progress.value.positionMs<500) delay(60) }
                session.seek(3250).join()
                withTimeout(3000) { while(session.progress.value.positionMs<3250) delay(40) }
                session.toggle().join()
                val paused=session.progress.value.positionMs
                delay(450)
                check(!session.state.value.isPlaying && session.progress.value.positionMs==paused)
                session.toggle().join()
                withTimeout(3500) { while(session.progress.value.positionMs<=paused+100) delay(50) }
                println("PASS app main(): FLAC native decode, clock, seek, pause and resume through DesktopSession")
            }
        }
        return
    }
    val bench = if (args.firstOrNull()=="--ci-tray-fixture" && args.size==3 && System.getenv("LX_CI_SYNTHETIC")=="1") {
        Path.of(args[1]) to Path.of(args[2])
    } else null
    if(args.isNotEmpty() && bench==null) error("Unsupported arguments.")
    val session=DesktopSession(silent=bench!=null)
    try {
        application {
            var visible by remember { mutableStateOf(true) }
            val tray=remember { SystemTray.isSupported() }
            val icon=rememberVectorPainter(Icons.Rounded.MusicNote)
            if (bench!=null) LaunchedEffect(Unit) {
                val marker=bench.second
                try {
                    Files.writeString(marker,"starting")
                    session.open(listOf(bench.first))
                    check(session.state.value.isPlaying) { session.notice.value ?: "Fixture did not play." }
                    withTimeout(5000) { while(session.progress.value.positionMs<400) delay(50) }
                    Files.writeString(marker,"playing-visible")
                    delay(4500)
                    visible=false
                    Files.writeString(marker,if(tray) "playing-tray" else "playing-hidden-no-tray")
                    delay(15000)
                    check(session.state.value.isPlaying) { "Background playback stopped unexpectedly." }
                    Files.writeString(marker,if(tray)"pass-tray" else "pass-hidden-no-tray")
                } catch (error: Exception) {
                    Files.writeString(marker,"failed-" + (error::class.simpleName?:"error"))
                } finally { exitApplication() }
            }
            if(tray) Tray(icon=icon,tooltip="轻雪音乐",onAction={ visible=true }) {
                Item("显示轻雪音乐") { visible=true }
                Separator()
                Item("播放／暂停") { session.toggle() }
                Item("上一首") { session.move(false) }
                Item("下一首") { session.move(true) }
                Separator()
                Item("退出") { exitApplication() }
            }
            if (visible) Window(
                onCloseRequest={ if (tray) visible=false else exitApplication() },
                title="轻雪音乐",icon=icon,state=rememberWindowState(width=1120.dp,height=704.dp)
            ) { DesktopApp(session) }
        }
    } finally { session.close() }
}

@Composable internal fun SharedMobilePlayer(
    state: PlayerState,
    progress: StateFlow<PlaybackProgress>,
    isFavorite: Boolean = false,
    animatedBackground: Boolean = true,
    showingTranslation: Boolean = true,
    onCollapse: ()->Unit = {}, onToggle: ()->Unit = {}, onNext: ()->Unit = {}, onPrevious: ()->Unit = {},
    onSeek: (Long)->Unit = {}, onRepeat: ()->Unit = {}, onFavorite: ()->Unit = {},
    onAddToPlaylist: ()->Unit = {}, onDownload: ()->Unit = {}, onQueue: ()->Unit = {},
    onQuality: (AudioQuality)->Unit = {}, onSleep: (Int?)->Unit = {}
) {
    FullPlayerScreen(state=state,progressFlow=progress,isFavorite=isFavorite,downloadRecord=null,
        preferredQuality=AudioQuality.FLAC24,fluidAmbientEnabled=animatedBackground,
        showTranslationDefault=showingTranslation,onCollapse=onCollapse,onTogglePlayPause=onToggle,
        onNext=onNext,onPrevious=onPrevious,onSeek=onSeek,onCycleRepeat=onRepeat,
        onToggleFavorite={onFavorite()},onAddToPlaylist={onAddToPlaylist()},onDownload={onDownload()},
        onOpenQueue=onQueue,onSelectQuality=onQuality,onSetSleepTimer=onSleep)
}

@Composable private fun DesktopApp(session: DesktopSession) {
    val state by session.state.collectAsState()
    val notice by session.notice.collectAsState()
    val pending=rememberCoroutineScope()
    var player by remember { mutableStateOf(true) }
    var queue by remember { mutableStateOf(false) }
    var alert by remember { mutableStateOf<String?>(null) }
    var favorites by remember { mutableStateOf<Set<String>>(emptySet()) }
    var mode by remember { mutableStateOf(ThemeMode.DARK) }
    fun pick() {
        val found=FileDialog(null as Frame?,"选择本地音乐",FileDialog.LOAD).apply {
            isMultipleMode=true
            isVisible=true
        }.files.map { it.toPath() }
        if(found.isNotEmpty()) {
            player=true
            pending.launch { session.open(found) }
        }
    }
    LxPureTheme(mode) {
        val lx=LocalLxColors.current
        Box(Modifier.fillMaxSize().background(lx.background)) {
            if (player && state.currentTrack!=null) {
                SharedMobilePlayer(state,session.progress,
                    isFavorite=state.currentTrack?.id in favorites,
                    onCollapse={ player=false },
                    onToggle={ session.toggle() },
                    onNext={ session.move(true) },onPrevious={ session.move(false) },
                    onSeek={ session.seek(it) },onRepeat={ session.repeat() },
                    onFavorite={
                        val id=state.currentTrack?.id
                        if(id!=null) favorites=if(id in favorites) favorites-id else favorites+id
                    },onQueue={ queue=true },onSleep={ session.sleep(it) },
                    onAddToPlaylist={ alert="歌单写入将在同步阶段接入。" },
                    onDownload={ alert="离线下载尚未接入这个内部验证版。" },
                    onQuality={ alert="本地文件使用原始音质。" })
            } else {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalAlignment=Alignment.CenterVertically) {
                        Text("音乐库", style=MaterialTheme.typography.headlineMedium)
                        Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                            TextButton({mode=if(mode==ThemeMode.DARK)ThemeMode.LIGHT else ThemeMode.DARK}) { Text(mode.label) }
                            Button(::pick) { Text("打开本地音频") }
                        }
                    }
                    if (state.queue.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center) {
                        Column(horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(16.dp)) {
                            Icon(Icons.Rounded.MusicNote,null, Modifier.size(44.dp),tint=lx.accent)
                            Text("还没有本地音乐",style=MaterialTheme.typography.titleLarge)
                            Text("播放 WAVE、FLAC 或 MP3，也可读取同名 LRC。",color=lx.textSecondary)
                            TextButton(::pick) { Text("选择音频文件") }
                        }
                    } else LazyColumn(Modifier.weight(1f)) {
                        itemsIndexed(state.queue,key={ i,t -> t.id+"-"+i }) { i,t ->
                            ListItem(headlineContent={Text(t.title)},supportingContent={Text(t.artist)},
                                leadingContent={Icon(Icons.Rounded.MusicNote,null)},
                                trailingContent={IconButton({session.select(i);player=true}){Icon(Icons.Rounded.PlayCircle,"播放")}})
                        }
                    }
                    if(state.currentTrack!=null) FloatingMiniPlayer(state,session.progress,
                        onExpand={player=true},onTogglePlayPause={session.toggle()},onNext={session.move(true)},
                        onPrevious={session.move(false)},onOpenQueue={queue=true})
                }
            }
            if(queue) QueueBottomSheet(state=state,onDismiss={queue=false},onSelectIndex={session.select(it)},
                onRemoveIndex={session.remove(it)},onClearQueue={session.clear()},onCycleRepeat={session.repeat()})
            (alert?:notice)?.let { warning -> if (alert!=null) AlertDialog(
                onDismissRequest={alert=null},text={Text(warning)},confirmButton={TextButton({alert=null}){Text("知道了")}}
            ) else Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp),tonalElevation=3.dp) {
                Text(warning,Modifier.padding(8.dp),color=lx.danger)
            } }
        }
    }
}
