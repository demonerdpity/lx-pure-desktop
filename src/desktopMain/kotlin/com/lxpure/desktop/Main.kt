package com.lxpure.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.StandardCopyOption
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
import com.lxpure.music.core.sync.DesktopSyncHost
import com.lxpure.music.core.sync.LxListPreview
import com.lxpure.music.core.sync.LxRemoteList
import com.lxpure.music.core.sync.emptyLxSnapshot
import com.lxpure.music.ui.settings.LxSyncSettingsRow
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.components.FloatingMiniPlayer
import com.lxpure.music.ui.player.FullPlayerScreen
import com.lxpure.music.ui.player.QueueBottomSheet
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPureTheme
import com.sun.jna.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.awt.FileDialog
import java.awt.Frame
import java.awt.SystemTray
import java.nio.file.Files
import java.nio.file.Path

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--hotkey-smoke"))) {
        require(Platform.isWindows())
        val key=mapOf(MediaKey.NEXT to "Ctrl+Alt+Shift+F10")
        WindowsHotkeys {}.use { one ->
            WindowsHotkeys {}.use { two ->
                one.configure(key)
                check(runCatching { two.configure(key) }.isFailure){"Expected a Win32 registration conflict."}
                one.configure(emptyMap())
                two.configure(key)
            }
        }
        println("PASS Windows RegisterHotKey: initial register, conflict, release, and re-registration (no keyboard injection)")
        return
    }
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
    if (args.firstOrNull()=="--source-smoke") {
        require(args.size==2) { "Provide exactly one synthetic audio file." }
        val synthetic = Path.of(args[1])
        val good = "https://audio.synthetic.example/valid.flac"
        fun script(name:String, url:String) = DesktopScript(name, """
            /** @name $name */
            lx.on(lx.EVENT_NAMES.request,function({info}) {
                if (info.musicInfo.songmid !== 'synthetic-119') throw Error('wrong song');
                return '$url';
            });
            lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
        """.trimIndent(), setOf("audio.synthetic.example"))
        val first=script("坏源","https://audio.synthetic.example/broken.flac")
        val second=script("好源",good)
        val attempted=mutableListOf<String>()
        val temp=Files.createTempDirectory("lx-source-smoke")
        try {
            runBlocking {
                DesktopSession(silent=true,scripts={listOf(first,second)},
                    fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                    stage={candidate->
                        attempted.add(candidate.source.id)
                        if(candidate.uri.toString()==good)
                            Files.copy(synthetic,temp.resolve("合成 音频.flac"),StandardCopyOption.REPLACE_EXISTING)
                        else Files.writeString(temp.resolve("broken.flac"),"intentionally not audio")
                    },deleteStaged={Files.deleteIfExists(it)}).use { session ->
                    val track=Track("wy_synthetic-119","合成测试","本地构建",source=MusicSource.WY,songmid="synthetic-119")
                    session.playRows(listOf(track),0).join()
                    check(session.state.value.isPlaying) { session.notice.value ?: "source did not play" }
                    check(attempted==listOf(first.id,second.id))
                    check(session.state.value.activeProviderName==second.name)
                    withTimeout(4500) { while(session.progress.value.positionMs<500) delay(60) }
                    check(!Files.exists(temp.resolve("broken.flac")))
                    println("PASS DesktopSession: original LX script payload, corrupt first fixture, sequential failover, Unicode path, native FLAC playback")
                }
            }
        } finally {
            Files.deleteIfExists(temp.resolve("broken.flac"))
            Files.deleteIfExists(temp.resolve("合成 音频.flac"))
            Files.deleteIfExists(temp)
        }
        return
    }
    val bench = if (args.firstOrNull()=="--ci-tray-fixture" && args.size==3 && System.getenv("LX_CI_SYNTHETIC")=="1") {
        Path.of(args[1]) to Path.of(args[2])
    } else null
    if(args.isNotEmpty() && bench==null) error("Unsupported arguments.")
    val host = if(bench==null) runCatching { DesktopSyncHost() }.getOrNull() else null
    val sources = runCatching { host?.sourceLibrary }.getOrNull()
    val session=DesktopSession(silent=bench!=null, scripts={sources?.active().orEmpty()},
        stage={ candidate -> sources?.let { DesktopSourceHttp.stage(candidate,it.staged) } },
        deleteStaged={ path -> Files.deleteIfExists(path) })
    val shortcuts=if (host!=null && Platform.isWindows()) WindowsHotkeys { action ->
        when (action) {
            MediaKey.PREVIOUS -> session.move(false)
            MediaKey.TOGGLE -> session.toggle()
            MediaKey.NEXT -> session.move(true)
        }
    } else null
    val keyPrefs=host?.takeIf { shortcuts!=null }?.let { HotkeyPreferences(it.hotkeyFile) }
    if (keyPrefs!=null) runCatching { shortcuts?.configure(keyPrefs.load()) }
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
            ) { DesktopApp(session,host,shortcuts,keyPrefs,sources) }
        }
    } finally { shortcuts?.close(); host?.close(); session.close() }
}

@Composable internal fun SharedMobilePlayer(
    state: PlayerState,
    progress: StateFlow<PlaybackProgress>,
    isFavorite: Boolean = false,
    animatedBackground: Boolean = true,
    showingTranslation: Boolean = true,
    preferredQuality: AudioQuality = AudioQuality.FLAC24,
    onCollapse: ()->Unit = {}, onToggle: ()->Unit = {}, onNext: ()->Unit = {}, onPrevious: ()->Unit = {},
    onSeek: (Long)->Unit = {}, onRepeat: ()->Unit = {}, onFavorite: ()->Unit = {},
    onAddToPlaylist: ()->Unit = {}, onDownload: ()->Unit = {}, onQueue: ()->Unit = {},
    onQuality: (AudioQuality)->Unit = {}, onSleep: (Int?)->Unit = {}
) {
    FullPlayerScreen(state=state,progressFlow=progress,isFavorite=isFavorite,downloadRecord=null,
        preferredQuality=preferredQuality,fluidAmbientEnabled=animatedBackground,
        showTranslationDefault=showingTranslation,onCollapse=onCollapse,onTogglePlayPause=onToggle,
        onNext=onNext,onPrevious=onPrevious,onSeek=onSeek,onCycleRepeat=onRepeat,
        onToggleFavorite={onFavorite()},onAddToPlaylist={onAddToPlaylist()},onDownload={onDownload()},
        onOpenQueue=onQueue,onSelectQuality=onQuality,onSetSleepTimer=onSleep)
}

@Composable private fun DesktopApp(session: DesktopSession, syncHost:DesktopSyncHost?,
    shortcuts:WindowsHotkeys?, keyPrefs:HotkeyPreferences?,
    sources:com.lxpure.music.core.userapi.DesktopSourceLibrary?) {
    val localTracks by session.localSongs.collectAsState()
    val preference by session.preferredQuality.collectAsState()
    val state by session.state.collectAsState()
    val notice by session.notice.collectAsState()
    val pending=rememberCoroutineScope()
    var player by remember { mutableStateOf(true) }
    var queue by remember { mutableStateOf(false) }
    var alert by remember { mutableStateOf<String?>(null) }
    var favorites by remember { mutableStateOf<Set<String>>(emptySet()) }
    var mode by remember { mutableStateOf(ThemeMode.DARK) }
    var settings by remember { mutableStateOf(false) }
    var sourcesVisible by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    var choosePlaylist by remember { mutableStateOf<Track?>(null) }
    var removeSong by remember { mutableStateOf<Pair<String,Track>?>(null) }
    var trackMenu by remember { mutableStateOf<Int?>(null) }
    var requestedList by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf<String?>(null) }
    var titleInput by remember { mutableStateOf("") }
    var deleteAsk by remember { mutableStateOf<String?>(null) }
    var showKeys by remember { mutableStateOf(false) }
    var keyStatus by remember { mutableStateOf<String?>(null) }
    var keyFields by remember { mutableStateOf(runCatching { keyPrefs?.load().orEmpty() }.getOrDefault(emptyMap())) }
    val empty = remember { MutableStateFlow(LxListPreview(emptyList(),null,emptyLxSnapshot)) }
    val cloud by (syncHost?.ledger?.view?:empty).collectAsState()
    val activeList = cloud.lists.firstOrNull { it.id==requestedList }
    val loved = remember(cloud) { cloud.lists.firstOrNull { it.id=="love" }?.importableTracks()?.map(Track::id)?.toSet().orEmpty() }
    fun isMatch(track:Track) = filter.isBlank() || listOf(track.title,track.artist,track.album).any { it.contains(filter.trim(),ignoreCase=true) }
    fun syncEdit(edit:suspend()->Unit) { pending.launch { runCatching { edit() }.onFailure { alert=it.message?: "无法保存这项歌单修改。" } } }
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
            if (sourcesVisible && sources!=null) {
                Box(Modifier.fillMaxSize().padding(24.dp)) { DesktopSourceScreen(sources) { sourcesVisible=false } }
            } else if (player && state.currentTrack!=null) {
                SharedMobilePlayer(state,session.progress,
                    isFavorite=state.currentTrack?.id in favorites || state.currentTrack?.id in loved,
                    preferredQuality=preference,
                    onCollapse={ player=false },
                    onToggle={ session.toggle() },
                    onNext={ session.move(true) },onPrevious={ session.move(false) },
                    onSeek={ session.seek(it) },onRepeat={ session.repeat() },
                    onFavorite={
                        state.currentTrack?.let { track ->
                            if (track.isLocal) favorites=if(track.id in favorites) favorites-track.id else favorites+track.id
                            else if (syncHost!=null) syncEdit { syncHost.ledger.setFavorite(track,track.id !in loved) }
                        }
                    },onQueue={ queue=true },onSleep={ session.sleep(it) },
                    onAddToPlaylist={ state.currentTrack?.let { track ->
                        if (track.isLocal) alert="本地文件不会上传到同步歌单。" else choosePlaylist=track
                    } },
                    onDownload={ alert="离线下载尚未接入这个内部验证版。" },
                    onQuality={ if(state.currentTrack?.isLocal==true) alert="本地文件使用原始音质。" else session.selectQuality(it) })
            } else {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalAlignment=Alignment.CenterVertically) {
                        Text(if(settings) "设置" else activeList?.name ?: "音乐库", style=MaterialTheme.typography.headlineMedium)
                        Row(horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically) {
                            TextButton({mode=if(mode==ThemeMode.DARK)ThemeMode.LIGHT else ThemeMode.DARK}) { Text(mode.label) }
                            TextButton({settings=!settings}) { Text(if(settings) "音乐库" else "设置") }
                            if (!settings) Button(::pick) { Text("打开本地音频") }
                        }
                    }
                    if (settings) {
                        Column(Modifier.weight(1f).fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(18.dp)) {
                            if(sources!=null) TextButton({sourcesVisible=true}) { Text("自定义音源") }
                            if(shortcuts!=null && keyPrefs!=null) {
                                HorizontalDivider(color=lx.hairline)
                                TextButton({showKeys=true}) { Text("Windows 自定义全局快捷键") }
                            }
                            HorizontalDivider(color=lx.hairline)
                            if (syncHost!=null) LxSyncSettingsRow(syncHost.sync)
                            else Text("本机同步资料无法安全打开，这次没有自动连接。",color=lx.textSecondary)
                            HorizontalDivider(color=lx.hairline)
                            Text("关于轻雪音乐",style=MaterialTheme.typography.titleMedium)
                            Text("桌面原版界面验证版本",color=lx.textSecondary)
                        }
                    } else if (activeList!=null) {
                        OutlinedTextField(filter,{filter=it},modifier=Modifier.fillMaxWidth(),singleLine=true,
                            leadingIcon={Icon(Icons.Rounded.Search,null)},label={Text("筛选歌单曲目")})
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            TextButton({requestedList=null;filter=""}) { Text("返回音乐库") }
                            if(activeList.id !in listOf("love","default")) {
                                TextButton({naming=activeList.id;titleInput=activeList.name}){Text("重命名")}
                                TextButton({deleteAsk=activeList.id}){Text("删除歌单")}
                            }
                        }
                        val tracks = remember(activeList) { activeList.importableTracks() }
                        val matched = tracks.filter(::isMatch)
                        LazyColumn(Modifier.weight(1f)) {
                            if(matched.isEmpty()) item { Text(if(tracks.isEmpty()) "这个歌单还没有可显示的曲目。" else "没找到匹配的曲目。",
                                Modifier.padding(14.dp),color=lx.textSecondary) }
                            itemsIndexed(matched,key={ i,t -> t.id+"-"+i }) { index,t ->
                                ListItem(headlineContent={Text(t.title)},supportingContent={Text(t.artist)},
                                    leadingContent={IconButton({session.playRows(matched,index);player=true}){Icon(Icons.Rounded.PlayCircle,"播放")}},
                                    trailingContent={
                                        Box {
                                            IconButton({trackMenu=index}) { Icon(Icons.Rounded.MoreVert,"曲目操作") }
                                            DropdownMenu(trackMenu==index,{trackMenu=null}) {
                                                DropdownMenuItem(text={Text(if(t.id in loved) "取消收藏" else "收藏")}, onClick={
                                                    trackMenu=null
                                                    if(syncHost!=null) syncEdit { syncHost.ledger.setFavorite(t,t.id !in loved) }
                                                })
                                                DropdownMenuItem(text={Text("加入歌单")},onClick={trackMenu=null;choosePlaylist=t})
                                                DropdownMenuItem(text={Text("上移")},enabled=filter.isBlank() && index>0,onClick={
                                                    trackMenu=null
                                                    if(syncHost!=null) syncEdit { syncHost.ledger.shiftTrack(activeList.id,t.id,-1) }
                                                })
                                                DropdownMenuItem(text={Text("下移")},enabled=filter.isBlank() && index<matched.lastIndex,onClick={
                                                    trackMenu=null
                                                    if(syncHost!=null) syncEdit { syncHost.ledger.shiftTrack(activeList.id,t.id,1) }
                                                })
                                                DropdownMenuItem(text={Text("从歌单移除")},onClick={trackMenu=null;removeSong=activeList.id to t})
                                            }
                                        }
                                    })
                            }
                        }
                    } else {
                        OutlinedTextField(filter,{filter=it},modifier=Modifier.fillMaxWidth(),singleLine=true,
                            leadingIcon={Icon(Icons.Rounded.Search,null)}, label={Text("筛选歌单和本地音乐")})
                        val songs=localTracks.filter(::isMatch)
                        val lists=cloud.lists.filter { filter.isBlank() || it.name.contains(filter.trim(),ignoreCase=true) }
                        LazyColumn(Modifier.weight(1f)) {
                            item {
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Text("我的歌单",style=MaterialTheme.typography.titleMedium)
                                    if(syncHost!=null) TextButton({naming="new";titleInput=""}) { Text("新建歌单") }
                                }
                            }
                            itemsIndexed(lists,key={ i,l -> l.id+"-"+i }) { _,item ->
                                ListItem(headlineContent={Text(item.name)},supportingContent={Text(item.tracks.size.toString()+" 首")},
                                    modifier=Modifier.clickable { requestedList=item.id;filter="" })
                            }
                            item {
                                Text("本地音乐",Modifier.padding(top=12.dp,bottom=4.dp),style=MaterialTheme.typography.titleMedium)
                                if(localTracks.isEmpty()) Text("尚未打开音频 · 支持 WAVE、FLAC、MP3 与同名 LRC。",color=lx.textSecondary)
                                if(filter.isNotBlank() && songs.isEmpty() && lists.isEmpty()) Text("没有匹配结果。",color=lx.textSecondary)
                            }
                            itemsIndexed(songs,key={ i,t -> t.id+"-"+i }) { i,t ->
                                ListItem(headlineContent={Text(t.title)},supportingContent={Text(t.artist)},
                                    leadingContent={Icon(Icons.Rounded.MusicNote,null)},
                                    trailingContent={IconButton({session.playRows(songs,i);player=true}){Icon(Icons.Rounded.PlayCircle,"播放")}})
                            }
                        }
                    }
                    if(state.currentTrack!=null) FloatingMiniPlayer(state,session.progress,
                        onExpand={player=true},onTogglePlayPause={session.toggle()},onNext={session.move(true)},
                        onPrevious={session.move(false)},onOpenQueue={queue=true})
                }
            }
            choosePlaylist?.let { track ->
                AlertDialog(onDismissRequest={choosePlaylist=null},title={Text("加入歌单")},
                    text={LazyColumn(Modifier.heightIn(max=360.dp)) {
                        itemsIndexed(cloud.lists,key={ i,l -> l.id+"-"+i }) { _,list ->
                            ListItem(headlineContent={Text(list.name)},modifier=Modifier.clickable {
                                choosePlaylist=null
                                if(syncHost!=null) syncEdit { syncHost.ledger.addTrack(list.id,track) }
                            })
                        }
                    }},confirmButton={TextButton({choosePlaylist=null}){Text("取消")}})
            }
            removeSong?.let { (id,track) -> AlertDialog(
                onDismissRequest={removeSong=null},title={Text("从歌单移除？")},
                text={Text("「${track.title}」会从此歌单和已同步设备移除，不会删除音频文件。")},
                confirmButton={TextButton({
                    removeSong=null
                    if(syncHost!=null) syncEdit { syncHost.ledger.removeTrack(id,track.id) }
                }){Text("移除")}},dismissButton={TextButton({removeSong=null}){Text("取消")}})
            }
            naming?.let { id -> AlertDialog(
                onDismissRequest={naming=null},title={Text(if(id=="new") "新建歌单" else "重命名歌单")},
                text={OutlinedTextField(titleInput,{titleInput=it},singleLine=true,label={Text("歌单名")})},
                confirmButton={TextButton({
                    val edited=titleInput
                    naming=null
                    if(syncHost!=null && edited.isNotBlank()) syncEdit {
                        if(id=="new") requestedList=syncHost.ledger.create(edited) else syncHost.ledger.rename(id,edited)
                    }
                }){Text("保存")}},dismissButton={TextButton({naming=null}){Text("取消")}})
            }
            deleteAsk?.let { id -> AlertDialog(
                onDismissRequest={deleteAsk=null},title={Text("删除歌单？")},
                text={Text("删除会同步给其他设备。不会删除你电脑上的音频文件。")},
                confirmButton={TextButton({
                    deleteAsk=null
                    if(syncHost!=null) syncEdit { syncHost.ledger.removeList(id);requestedList=null }
                }){Text("删除")}},dismissButton={TextButton({deleteAsk=null}){Text("取消")}})
            }
            if(showKeys && shortcuts!=null && keyPrefs!=null) AlertDialog(
                onDismissRequest={showKeys=false},title={Text("Windows 自定义全局快捷键")},
                text={Column(verticalArrangement=Arrangement.spacedBy(9.dp)) {
                    Text("留空即不占用按键。例如 Ctrl+Alt+P。")
                    MediaKey.entries.forEach { action ->
                        OutlinedTextField(keyFields[action].orEmpty(),{value -> keyFields=keyFields+(action to value)},
                            label={Text(action.caption)},singleLine=true,modifier=Modifier.fillMaxWidth())
                    }
                    keyStatus?.let { Text(it,color=lx.danger) }
                }},
                confirmButton={TextButton({
                    val edited=keyFields
                    pending.launch {
                        val result=withContext(Dispatchers.IO) {
                            runCatching {
                                val previous=keyPrefs.load()
                                shortcuts.configure(edited)
                                try { keyPrefs.save(edited) }
                                catch (e:Exception) { runCatching { shortcuts.configure(previous) };throw e }
                            }
                        }
                        if(result.isSuccess) {keyStatus=null;showKeys=false}
                        else keyStatus=result.exceptionOrNull()?.message?:"无法设置快捷键。"
                    }
                }){Text("保存")}},
                dismissButton={TextButton({showKeys=false}){Text("取消")}}
            )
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
