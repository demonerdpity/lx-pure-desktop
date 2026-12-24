package com.lxpure.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Brush
import com.lxpure.music.ui.components.BentoCollectionCard
import com.lxpure.music.ui.components.AddToPlaylistSheet
import com.lxpure.music.ui.components.PlaylistSheetEntry
import com.lxpure.music.ui.components.DesktopArtworkCache
import com.lxpure.music.ui.components.extractAmbientPalette
import com.lxpure.music.ui.components.SimpleTextInputDialog
import com.lxpure.music.ui.discover.DiscoverScreen
import com.lxpure.music.ui.discover.DiscoverSessionState
import com.lxpure.music.ui.discover.OnlinePlaylistDetailScreen
import com.lxpure.music.core.musicsdk.MobilePublicCatalogue
import com.lxpure.music.ui.search.SearchScreen
import com.lxpure.music.ui.search.PendingSearchRequest
import com.lxpure.music.core.musicsdk.MobilePublicTransport
import com.lxpure.music.core.musicsdk.MobilePlaylistDetail
import com.lxpure.music.core.musicsdk.suspendRunCatching
import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.ui.components.LocalDesktopArtwork
import com.lxpure.music.ui.components.LocalAnimationsActive
import com.lxpure.music.ui.components.LocalDownloadedQualities
import com.lxpure.music.ui.components.DownloadQualityDialog
import com.lxpure.music.ui.components.GlassCard
import com.lxpure.music.ui.components.SmallActionPill
import com.lxpure.music.ui.components.TrackActionSheet
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.components.PlaylistLibraryRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.WarningAmber
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.DesktopAudioRanges
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.UserApiSource
import java.nio.file.StandardCopyOption
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lxpure.music.core.player.AmbientPalette
import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.musicsdk.LxTrackMatch
import com.lxpure.music.core.player.PlayerState
import com.lxpure.music.core.sync.DesktopSyncHost
import com.lxpure.music.core.sync.LxBackupPreview
import com.lxpure.music.core.sync.LxBackupList
import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.core.sync.readLxPlaylistBackup
import com.lxpure.music.core.sync.LxListPreview
import com.lxpure.music.core.sync.LxAutoSync
import com.lxpure.music.core.sync.LxRemoteList
import com.lxpure.music.core.sync.emptyLxSnapshot
import com.lxpure.music.ui.settings.DesktopOriginalSettingsScreen
import com.lxpure.music.core.karaoke.DesktopKaraokePrepState
import com.lxpure.music.core.karaoke.KaraokeLocalStore
import com.lxpure.music.core.karaoke.KaraokePlaylistItem
import com.lxpure.music.core.karaoke.KaraokePrepManager
import com.lxpure.music.core.karaoke.KaraokeQueueItemStatus
import com.lxpure.music.core.karaoke.KaraokeQueueProgress
import com.lxpure.music.core.karaoke.karaokeSongKey
import com.lxpure.music.core.karaoke.karaokeStemKey
import com.lxpure.music.ui.karaoke.DesktopKaraokePlaylistPane
import com.lxpure.music.ui.karaoke.DesktopKaraokeScreen
import com.lxpure.music.domain.model.AppSettings
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.DownloadRecord
import com.lxpure.music.domain.model.DownloadStatus
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.ui.components.FloatingMiniPlayer
import com.lxpure.music.ui.player.FullPlayerScreen
import com.lxpure.music.ui.player.QueueBottomSheet
import com.lxpure.music.ui.theme.LocalLxColors
import com.lxpure.music.ui.theme.LxPureTheme
import com.lxpure.music.ui.library.CollectionDetailScreen
import com.lxpure.music.ui.library.DownloadsDetailScreen
import com.sun.jna.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.URI
import java.awt.Dimension
import java.awt.SystemTray
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.roundToInt

fun main(args: Array<String>) {
    if(args.firstOrNull()=="--karaoke-ai-worker") {
        com.lxpure.music.core.karaoke.runKaraokeAiWorkerCli(args.drop(1).toTypedArray())
        return
    }
    if(args.firstOrNull()=="--ci-verify-installed-ogg") {
        require(args.size==3 && Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
            System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
        val directory=Path.of(args[1])
        val proof=Path.of(args[2])
        try {
            check(DesktopAudioRuntime.supportsVorbis && DesktopAudioRuntime.supportsOpus)
            runBlocking {
                withTimeout(22_000L) {
                    DesktopSession(silent=true).use {session->
                        check(session.scanLocalFolder(directory)==3)
                        val fixtures=listOf("ci-vorbis.ogg" to "合成Ogg标题", "ci-opus.opus" to "合成Opus标题",
                            "ci-ogg-flac.ogg" to "合成OggFLAC标题")
                        for((file,title) in fixtures) {
                            val current=directory.resolve(file)
                            check(session.localSongs.value.any {it.title==title && it.durationMs in 3100L..3300L})
                            session.open(listOf(current))
                            check(session.state.value.isPlaying && session.state.value.currentTrack?.title==title)
                            session.seek(1600L).join()
                            withTimeout(5000L){while(session.progress.value.positionMs<1690L)delay(35)}
                            session.toggle().join()
                            check(!session.state.value.isPlaying)
                        }
                    }
                }
            }
            Files.writeString(proof,"PASS installed $DESKTOP_PREVIEW_VERSION genuine local Ogg Vorbis, Opus and FLAC, metadata scan, play, seek and pause")
        } catch(error:Exception) {
            Files.writeString(proof,"FAIL installed synthetic Ogg playback ${error.javaClass.simpleName}")
            throw error
        }
        return
    }
    if(args.firstOrNull()=="--ci-windows-system-media") {
        require(args.size==1)
        verifyWindowsSystemMedia()
        return
    }
    if(args.firstOrNull()=="--ci-mobile-share-transport") {
        require(args.size==2)
        verifyMobileShareTransport(Path.of(args[1]))
        return
    }
    if(args.firstOrNull()=="--ci-preview-mobile-public-smoke") {
        require(args.size==2)
        verifyInstalledMobileCatalogue(Path.of(args[1]))
        return
    }
    if(args.firstOrNull()=="--ci-verify-one-time-media") {
        require(args.size==3)
        verifyInstalledOneTimeMedia(args[1],Path.of(args[2]))
        return
    }
    if(args.firstOrNull()=="--ci-preview-online-smoke") {
        require(args.size==3)
        verifyInstalledOnlinePlayback(args[1],Path.of(args[2]))
        return
    }
    if(args.firstOrNull()=="--ci-preview-link-import-smoke") {
        require(args.size==3)
        verifyInstalledDesktopLinkImport(args[1],Path.of(args[2]))
        return
    }
    if(args.firstOrNull()=="--ci-windows-network-cost-smoke") {
        require(args.size==1 && Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
            System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
        val proof=DesktopNetworkCost.probeWindowsCost()
        val detail="stage="+proof.stage+" HRESULT=0x"+proof.hresult.toUInt().toString(16).padStart(8,'0')
        val online=WindowsDesktopConnectivity.hasInternet()
        val outputReadable=WindowsDesktopConnectivity.outputFingerprint()!=null
        if(online!=null) println("PASS read-only Windows native connectivity state; internet="+online+
            " local audio endpoint available="+outputReadable)
        else println("Windows network-availability API unavailable in this process; automatic reconnect is disabled.")
        when(System.getenv("LX_EXPECT_NETWORK_COST")) {
            "client" -> {
                check(online!=null) {"Windows client did not expose a network-availability state."}
                val flags=checkNotNull(proof.flags) {"Windows client connection-cost query failed: "+detail}
                println("PASS application Windows client connection-cost API: "+detail+" metered="+DesktopNetworkCost.metered(flags))
            }
            "server" -> {
                check(proof.flags!=null || proof.interfaceUnavailable) {"Unexpected Windows Server connection-cost result: "+detail}
                check(online!=null || proof.interfaceUnavailable) {"Windows Server connectivity probe failed despite available NLM cost interface."}
                if(proof.interfaceUnavailable) {
                    check(!DesktopNetworkCost.currentIsMetered())
                    println("PASS documented Windows Server missing interface fallback; no quality downgrade: "+detail)
                } else println("PASS application Windows Server native cost query returned a classification: "+detail)
            }
            else ->error("Expected explicit Windows test profile.")
        }
        return
    }
    if(args.firstOrNull()=="--ci-verify-visible-cover") {
        require(args.size==3)
        verifyInstalledVisibleCover(args[1],Path.of(args[2]))
        return
    }
    if(args.firstOrNull()=="--ci-preview-window-smoke") {
        require(args.size==2)
        verifyInstalledDesktopWindow(Path.of(args[1]))
        return
    }
    if(args.firstOrNull()=="--m4a-smoke") {
        require(Platform.isWindows() && args.size==2)
        runBlocking {
            val test=Path.of(args[1])
            DesktopSession(silent=true).use { session ->
                session.open(listOf(test))
                check(session.state.value.currentTrack?.isLocal==true)
                check(session.state.value.isPlaying)
                check(session.state.value.durationMs in 3000..3400)
                withTimeout(4500) {while(session.progress.value.positionMs<260) delay(50)}
                session.seek(1550)
                withTimeout(4500) {while(session.progress.value.positionMs<1480) delay(50)}
                check(session.state.value.isPlaying)
            }
        }
        println("PASS actual app open-file path, synthetic M4A queue/play/seek")
        return
    }

    if(args.firstOrNull()=="--ci-preview-upgraded-profile-smoke") {
        require(args.size==2 && Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
            System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
        DesktopSyncHost().use { host ->
            check(host.ledger.view.value.lists.any { it.id=="lx_ci_migrated_synthetic" && it.name=="LX_SYNTHETIC_MIGRATION" })
            val previous=host.playbackStore.load()
            check(previous.queue.getOrNull(previous.queueIndex)?.id=="wy_bench-fixture")
            check(previous.recent.any {it.id=="wy_bench-fixture"} && previous.noAutoStart)
        }
        runBlocking {
            DesktopSession(silent=true).use { session ->
                session.open(listOf(Path.of(args[1])))
                check(session.state.value.isPlaying && session.state.value.currentTrack?.isLocal==true)
                withTimeout(4_500) {while(session.progress.value.positionMs<400) delay(40)}
                session.seek(1_500).join()
                withTimeout(4_000) {while(session.progress.value.positionMs<1_500) delay(40)}
                session.toggle().join()
                check(!session.state.value.isPlaying)
            }
        }
        println("PASS upgraded packaged launcher decrypted the previous synthetic profile and played, sought and paused local FLAC.")
        return
    }

    if(args.contentEquals(arrayOf("--ci-migrated-profile-smoke"))) {
        require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
            System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
        // This packaged-entry gate exercises the same host bootstrap as normal startup with a synthetic local library.
        DesktopSyncHost().use { host ->
            check(host.ledger.view.value.lists.any { it.id=="lx_ci_migrated_synthetic" && it.name=="LX_SYNTHETIC_MIGRATION" })
        }
        println("PASS installed launcher opened the copied synthetic legacy library")
        return
    }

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
    if (args.firstOrNull()=="--cancel-switch-smoke") {
        require(args.size==2)
        val audio=Path.of(args[1]).toAbsolutePath()
        val source=DesktopScript("合成双曲","""
            /** @name 合成双曲 */
            lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/test.flac';});
            lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
        """.trimIndent(),setOf("audio.synthetic.example"))
        val slow=Track("wy_slow","慢速合成源","构建",source=MusicSource.WY,songmid="slow")
        val next=Track("wy_next","下一首合成曲","构建",source=MusicSource.WY,songmid="next")
        val room=Files.createTempDirectory("lx-stage-switch")
        try {
            runBlocking {
                val stageStarted=kotlinx.coroutines.CompletableDeferred<Unit>()
                val stageStopped=kotlinx.coroutines.CompletableDeferred<Unit>()
                DesktopSession(silent=true,scripts={listOf(source)},
                    fallback=DesktopSourceFallback(DesktopScriptRuntime()),
                    stage={candidate->
                        if(candidate.track.id==slow.id) {
                            stageStarted.complete(Unit)
                            try { kotlinx.coroutines.awaitCancellation() } finally { stageStopped.complete(Unit) }
                        } else Files.copy(audio,room.resolve("next.flac"),StandardCopyOption.REPLACE_EXISTING)
                    },deleteStaged={Files.deleteIfExists(it)}).use { session ->
                    val original=session.playRows(listOf(slow,next),0)
                    withTimeout(3000){stageStarted.await()}
                    check(session.state.value.isBuffering)
                    withTimeout(3000){session.move(true).join()}
                    withTimeout(1000){stageStopped.await()}
                    check(original.isCancelled && session.state.value.isPlaying && session.state.value.currentTrack?.id==next.id)
                    withTimeout(4000){while(session.progress.value.positionMs<500)delay(40)}
                }
            }
        } finally { room.toFile().deleteRecursively() }
        println("PASS latest playback wins; stalled staging cancelled; next track played without queued timeout; synthetic audio/no live provider")
        return
    }
    if (args.firstOrNull()=="--media-library-smoke") {
        require(args.size==2)
        val audio=Path.of(args[1]).toAbsolutePath()
        val tmp=Files.createTempDirectory("lx-media-library-smoke")
        val music=Files.createDirectory(tmp.resolve("我的合成音乐"))
        Files.copy(audio,music.resolve("合成文件.flac"))
        val midi=Track("wy_library_119","线上合成曲","合成乐手",album="合成专辑",source=MusicSource.WY,songmid="library_119")
        val script=DesktopScript("合成授权源","""
            /** @name 合成授权源 */
            lx.on(lx.EVENT_NAMES.request, function() { return 'https://audio.synthetic.example/test.flac'; });
            lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
        """.trimIndent(),setOf("audio.synthetic.example"))
        val requests=java.util.concurrent.atomic.AtomicInteger()
        val stub=DesktopOnlineLyrics { url->
            requests.incrementAndGet()
            require(url.host=="lrclib.net" && url.queryParameter("track_name")=="线上合成曲")
            val seconds=url.queryParameter("duration")?.toInt() ?: error("Missing synthetic duration")
            DesktopOnlineLyrics.Reply(200,"""{"trackName":"线上合成曲","artistName":"合成乐手","duration":$seconds,"syncedLyrics":"[00:01.00]测试歌词"}""")
        }
        try {
            runBlocking {
                DesktopSession(silent=true,scripts={listOf(script)},store=DesktopPlaybackStore(tmp.resolve("state")),
                    fallback=DesktopSourceFallback(DesktopScriptRuntime()),lyricLookup=stub,
                    stage={Files.copy(audio,tmp.resolve("staged-audio.audio"),StandardCopyOption.REPLACE_EXISTING)},
                    deleteStaged={Files.deleteIfExists(it)}).use { session->
                    check(session.scanLocalFolder(music)==1)
                    check(session.scanLocalFolder(music)==0)
                    check(session.localSongs.value.single().let {it.title=="合成文件" && it.durationMs>1000L}) {
                        "Installed local scan must show metadata and duration before using an audio device."
                    }
                    session.playRows(listOf(midi),0).join()
                    check(session.state.value.isPlaying)
                    delay(300)
                    check(requests.get()==0) { "Default-off lyrics sent a query." }
                    session.setOnlineLyrics(true).join()
                    withTimeout(2500) { while(session.state.value.lyrics.lines.isEmpty())delay(40) }
                    check(session.state.value.lyrics.lines.single().text=="测试歌词")
                    session.playRows(session.localSongs.value,0).join()
                    check(session.state.value.isPlaying)
                    delay(300)
                    check(requests.get()==1 && session.state.value.lyrics.lines.isEmpty()) { "Local playback queried or retained online lyrics." }
                }
            }
        } finally { tmp.toFile().deleteRecursively() }
        println("PASS selected folder scan/dedup, original player real audio, opt-in synchronized lyrics, local playback sends no song data")
        return
    }
    if (args.firstOrNull()=="--offline-smoke") {
        require(args.size==2)
        val audio=Path.of(args[1]).toAbsolutePath()
        val track=Track("wy_offline-119","合成离线","构建",source=MusicSource.WY,songmid="offline-119")
        val root=Files.createTempDirectory("lx-offline-smoke")
        val host="audio.synthetic.example"
        val script=DesktopScript("fixture","""
            /** @name 合成离线 */
            lx.on(lx.EVENT_NAMES.request,function() { return 'https://$host/test.flac'; });
            lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
        """.trimIndent(),setOf(host))
        try {
            runBlocking {
                DesktopDownloads(root,scripts={listOf(script)},fetch={_,cache,_->
                    Files.copy(audio,cache.resolve("staged-synthetic.audio"))
                },resolver=DesktopSourceFallback(DesktopScriptRuntime())).use { downloads->
                    downloads.enqueue(track,AudioQuality.FLAC).join()
                    check(downloads.records.value.first().status==DownloadStatus.COMPLETED) {
                        downloads.records.value.first().errorMessage ?: "offline validation did not complete"
                    }
                }
                DesktopDownloads(root,scripts={error("offline playback must not request a source")}).use { downloads->
                    check(downloads.available(track)!=null)
                    DesktopSession(silent=true,offline=downloads::available,scripts={error("offline playback must not resolve")}).use { session ->
                        session.playRows(listOf(track),0).join()
                        check(session.state.value.isPlaying && session.state.value.activeProviderName=="离线下载")
                        withTimeout(3500) { while (session.progress.value.positionMs<500) delay(40) }
                    }
                    downloads.remove(track.id,false).join()
                    check(downloads.available(track)==null)
                }
            }
        } finally { root.toFile().deleteRecursively() }
        println("PASS explicit offline download, retained by reinstall-free restart, silent native playback with scripts disabled, remove")
        return
    }
    if (args.firstOrNull()=="--resume-smoke") {
        require(args.size==2)
        val audio=Path.of(args[1]).toAbsolutePath()
        val profile=Files.createTempDirectory("lx-playback-smoke")
        try {
            val store=DesktopPlaybackStore(profile)
            runBlocking {
                DesktopSession(silent=true,store=store).use { session ->
                    session.open(listOf(audio));session.seek(3620).join();session.toggle().join()
                    check(session.settings.value.recent.size==1)
                }
                DesktopSession(silent=true,store=store).use { session ->
                    check(session.state.value.currentTrack?.localUri==audio.toString())
                    check(!session.state.value.isPlaying) { "Playback should not start on launch." }
                    check(session.progress.value.positionMs in 3500L..3900L)
                    session.toggle().join()
                    withTimeout(3000) { while(session.progress.value.positionMs<3700) delay(50) }
                    check(session.state.value.isPlaying)
                    check(session.settings.value.recent.size==1)
                }
            }
        } finally { profile.toFile().deleteRecursively() }
        println("PASS desktop restart: persisted local library and history, restored position without autoplay, manual playback resumes")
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
    val gaplessBench=bench!=null && Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_TRAY_GAPLESS_FIXTURE")=="1"
    val host = if(bench==null) {
        try { DesktopSyncHost() } catch (failure:Exception) {
            val notice=(failure as? com.lxpure.music.core.sync.LxSyncException)?.message
                ?: "本机资料暂时无法安全打开。原有歌单和设置未改动。"
            if(GraphicsEnvironment.isHeadless()) System.err.println(notice)
            else application {
                Window(
                    onCloseRequest = ::exitApplication,
                    title = "轻雪音乐",
                    icon = DesktopAppIcon.rememberPainter(),
                    resizable = false,
                    state = rememberWindowState(width = 420.dp, height = 200.dp)
                ) {
                    LxPureTheme(ThemeMode.DARK) {
                        val lx = LocalLxColors.current
                        Box(Modifier.fillMaxSize().background(lx.background).padding(24.dp)) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Box(
                                    Modifier.size(42.dp).clip(CircleShape).background(lx.danger.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.WarningAmber, null, Modifier.size(22.dp), tint = lx.danger)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("无法打开轻雪音乐", style = MaterialTheme.typography.titleMedium, color = lx.textPrimary)
                                    Text(notice, style = MaterialTheme.typography.bodyMedium, color = lx.textSecondary)
                                }
                            }
                            Row(Modifier.align(Alignment.BottomEnd)) {
                                Button(onClick = ::exitApplication) { Text("知道了") }
                            }
                        }
                    }
                }
            }
            return
        }
    } else null
    val benchmarkPath=bench?.let { Files.createTempDirectory("lx-bench-synthetic") }
    val benchmarkRange=if(bench!=null && System.getenv("LX_TRAY_RANGE_FIXTURE")=="1")
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .callTimeout(2800,TimeUnit.MILLISECONDS).build() else null
    val benchmarkSource=bench?.let {
        DesktopScript("合成测试源", """
            /** @name 合成测试源 */
            lx.on(lx.EVENT_NAMES.request,function() { return 'https://audio.synthetic.example/silent.flac'; });
            lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music", actions:["musicUrl"],qualitys:["flac"]}}});
        """.trimIndent(),setOf("audio.synthetic.example"))
    }
    val sources = runCatching { host?.sourceLibrary }.getOrNull()
    val store=runCatching { host?.playbackStore }.getOrNull()
    val rangeCache=runCatching{host?.audioRangeCache}.getOrNull()
    val downloads=runCatching { host?.downloads }.getOrNull()
    val mobilePlayerCatalogue=if(bench==null)MobilePublicCatalogue() else null
    val session=DesktopSession(silent=bench!=null, store=store,offline={ downloads?.available(it) },
        nativeLyricLookup={track,resolved->mobilePlayerCatalogue?.fetchLyrics(track,resolved)?:com.lxpure.music.domain.model.ParsedLyrics()},
        queryLyricLookup={track->mobilePlayerCatalogue?.fetchLyricsByQuery(track)?:com.lxpure.music.domain.model.ParsedLyrics()},
        dynamicLookup={track,codes->mobilePlayerCatalogue?.findAlternativeTracks(track,codes).orEmpty()},
        alternateLookup={ track ->
            if(track.isLocal) emptyList()
            else host?.ledger?.view?.value?.lists.orEmpty().asSequence().take(24)
                .flatMap { it.importableTracks().asSequence() }.take(4_000)
                .filter { it.source != track.source && !it.isLocal && LxTrackMatch.isTrackMatch(track,it) }
                .distinctBy(Track::source).sortedByDescending { LxTrackMatch.platformPriority(it.source) }.take(7).toList()
        },networkStage={uri->
            sources?.let { DesktopSourceHttp.stageApprovedAudio(uri,setOf(uri.host.lowercase(java.util.Locale.ROOT)),it.staged) }
        },scripts={if(benchmarkSource!=null) listOf(benchmarkSource) else sources?.active().orEmpty()},
        range={candidate ->
            if(bench==null) DesktopSourceHttp.range(candidate,rangeCache)
            else if(benchmarkRange!=null && candidate.uri.host=="audio.synthetic.example")
                DesktopAudioRanges.probe(benchmarkRange,"http://127.0.0.1:19529/silent.flac".toHttpUrl())
            else null
        },
        stage={ candidate ->
            if(bench!=null && benchmarkPath!=null && candidate.uri.host=="audio.synthetic.example")
                Files.copy(bench.first,benchmarkPath.resolve("合成 托盘.flac"),StandardCopyOption.REPLACE_EXISTING)
            else sources?.let { DesktopSourceHttp.stage(candidate,it.staged) }
        },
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
    if(bench==null) session.applyStartupPlayback()
    try {
        application {
            val artworkCache=remember(host) {
                DesktopArtworkCache(
                    allowedHostsProvider={ sources?.sources?.value.orEmpty().filter{it.enabled}.flatMap{it.hosts}.toSet()+defaultDesktopArtworkHosts },
                    publicDomains=defaultDesktopArtworkHosts,
                    publicTransport=runCatching { host?.publicArtworkTransport }.getOrNull(),
                    localFileProvider={ id ->
                        session.localSongs.value.firstOrNull { it.id==id }?.localUri
                            ?.let { runCatching { Path.of(it) }.getOrNull() }
                    })
            }
            var visible by remember {mutableStateOf(true)}
            var windowMinimized by remember {mutableStateOf(false)}
            var windowMenu by remember {mutableStateOf(false)}
            val playerExpandedState=remember {mutableStateOf(false)}
            val playerExpanded=playerExpandedState.value
            var karaokeTrack by remember { mutableStateOf<Track?>(null) }
            var karaokeSettingsRequest by remember { mutableIntStateOf(0) }
            val karaokeStore = remember(host) {
                host?.let { KaraokeLocalStore(it.hotkeyFile.resolveSibling("karaoke")) }
            }
            val karaokePrepManager = remember(karaokeStore) {
                karaokeStore?.let { KaraokePrepManager(it) }
            }
            LaunchedEffect(karaokePrepManager) {
                karaokePrepManager?.loadAndSyncPlaylist { session.resolveAudioPathForKaraoke(it) }
            }
            DisposableEffect(karaokePrepManager) {
                onDispose { karaokePrepManager?.close() }
            }
            val onOpenKaraoke: ((Track)->Unit)? = if(karaokeStore!=null) {
                { track -> karaokeTrack=track }
            } else null
            val tray=remember { SystemTray.isSupported() }
            val chrome=remember {Platform.isWindows()}
            val trayState by session.state.collectAsState()
            val windowPrefs by session.settings.collectAsState()
            var searchRequest by remember {mutableStateOf(0)}
            LaunchedEffect(sources) {
                sources?.sources?.drop(1)?.collect {session.invalidatePreloadedSources()}
            }
            if(chrome && (bench==null || gaplessBench)) DisposableEffect(Unit) {
                val mediaSession=WindowsSystemMedia.install(session)
                onDispose {mediaSession?.close()}
            }
            val appWindow=rememberWindowState(width=1120.dp,height=704.dp)
            LaunchedEffect(appWindow.isMinimized) { windowMinimized=appWindow.isMinimized }
            val windowPlacement=remember {DesktopWindowPlacement()}
            var mountedFrame by remember {mutableStateOf<java.awt.Frame?>(null)}
            val icon=DesktopAppIcon.rememberPainter()
            val closeWindow={windowMenu=false;if(tray)visible=false else exitApplication()}
            val showWindow={
                appWindow.isMinimized=false
                windowMinimized=false
                mountedFrame?.takeIf {chrome && it.isShowing && isDesktopWindowMinimized(it)}
                    ?.let {minimizeDesktopWindow(it,appWindow,false)}
                visible=true
            }
            val uiActive=visible && !windowMinimized
            LaunchedEffect(uiActive) {
                session.setUiVisible(uiActive)
                host?.sync?.foreground(uiActive)
            }
            LaunchedEffect(visible) {
                if(!visible) {
                    delay(3_000L)
                    artworkCache.clearCache()
                    session.trimBackgroundMemory()
                    withContext(Dispatchers.IO) {
                        System.gc()
                        delay(300L)
                        DesktopNativeDialogs.trimWorkingSet()
                    }
                }
            }
            if (bench!=null) LaunchedEffect(Unit) {
                val marker=bench.second
                try {
                    Files.writeString(marker,"starting")
                    val original=Track("wy_bench-fixture","合成托盘","隔离",source=MusicSource.WY,songmid="bench-fixture")
                    val successor=original.copy(id="wy_bench-next",title="合成托盘下一首",songmid="bench-next")
                    session.playRows(if(gaplessBench)listOf(original,successor) else listOf(original),0).join()
                    check(session.state.value.activeProviderName==benchmarkSource?.name)
                    check(session.state.value.isPlaying) { session.notice.value ?: "Fixture did not play." }
                    if(benchmarkRange!=null) check(session.playingFromRanges()) { "Installed app fell back instead of streaming the fixture." }
                    withTimeout(5000) { while(session.progress.value.positionMs<400) delay(50) }
                    Files.writeString(marker,"playing-visible")
                    delay(4500)
                    visible=false
                    Files.writeString(marker,if(tray) "playing-tray" else "playing-hidden-no-tray")
                    if(gaplessBench) {
                        check(tray && benchmarkRange!=null) {"Hosted tray or synthetic range was unavailable."}
                        val duration=session.progress.value.durationMs
                        check(duration in 31_000L..40_000L)
                        session.seek(duration-12_500L).join()
                        withTimeout(7500) {while(session.queuedGaplessTrack()!=successor.id)delay(60)}
                        check(session.state.value.currentTrack?.id==original.id && session.playingFromRanges())
                        Files.writeString(marker,"playing-tray-preloaded")
                        withTimeout(16_000L) {
                            while(session.state.value.currentTrack?.id!=successor.id ||
                                session.progress.value.positionMs<160L)delay(60)
                        }
                        check(session.playingFromRanges())
                        Files.writeString(marker,"playing-tray-after-handoff")
                        delay(4500)
                    } else delay(15000)
                    check(session.state.value.isPlaying) { "Background playback stopped unexpectedly." }
                    Files.writeString(marker,when {
                        gaplessBench -> "pass-tray-gapless"
                        tray -> "pass-tray"
                        else -> "pass-hidden-no-tray"
                    })
                } catch (error: Exception) {
                    Files.writeString(marker,"failed-" + (error::class.simpleName?:"error"))
                } finally { exitApplication() }
            }
            if(tray) DesktopModernTray(
                state=trayState,
                themeMode=windowPrefs.theme,
                isWindowVisible=visible,
                onShowWindow=showWindow,
                onTogglePlayPause={session.toggle()},
                onPrevious={session.move(false)},
                onNext={session.move(true)},
                onQuit={exitApplication()}
            )
            if (visible) Window(
                onCloseRequest=closeWindow,title="轻雪音乐",icon=icon,state=appWindow,undecorated=chrome,
                onPreviewKeyEvent={ event ->
                    if(chrome && event.type==KeyEventType.KeyDown && event.isAltPressed && event.key==Key.Spacebar) {
                        windowMenu=!windowMenu
                        true
                    } else if(event.type==KeyEventType.KeyDown && event.key==Key.Escape && playerExpandedState.value) {
                        playerExpandedState.value=false
                        true
                    } else false
                }
            ) {
                SideEffect { window.minimumSize=Dimension(425,440) }
                val awtFrame=window as? java.awt.Frame
                DisposableEffect(awtFrame) {
                    val listener=object:java.awt.event.WindowStateListener {
                        override fun windowStateChanged(e:java.awt.event.WindowEvent) {
                            when(e.id) {
                                java.awt.event.WindowEvent.WINDOW_ICONIFIED -> windowMinimized=true
                                java.awt.event.WindowEvent.WINDOW_DEICONIFIED -> windowMinimized=false
                            }
                        }
                    }
                    awtFrame?.addWindowStateListener(listener)
                    onDispose { awtFrame?.removeWindowStateListener(listener) }
                }
                if(chrome) {
                    val frame=window as java.awt.Frame
                    DisposableEffect(frame) {
                        mountedFrame=frame
                        onDispose {
                            if(mountedFrame===frame)mountedFrame=null
                            windowPlacement.release(frame)
                        }
                    }
                    val activeKaraokeTrack = karaokeTrack
                    val activeKaraokeStore = karaokeStore
                    LxPureTheme(windowPrefs.theme) {
                        val currentUiActive by rememberUpdatedState(uiActive)
                        val currentSearchRequest by rememberUpdatedState(searchRequest)
                        val currentKaraokeOpen by rememberUpdatedState(activeKaraokeTrack != null)
                        val currentKaraokeSettingsRequest by rememberUpdatedState(karaokeSettingsRequest)
                        // 在顶栏常驻与悬浮两种布局间移动 DesktopApp，保留播放与导航状态
                        val desktopAppContent=remember {
                            movableContentOf {
                                DesktopApp(session,host,shortcuts,keyPrefs,sources,downloads,
                                    animationsActive=currentUiActive,searchRequest=currentSearchRequest,
                                    onExpandedChange={playerExpandedState.value=it},
                                    externalExpanded=playerExpandedState.value,artworkCache=artworkCache,
                                    onOpenKaraoke=onOpenKaraoke,karaokeStore=karaokeStore,
                                    karaokePrepManager=karaokePrepManager,karaokeScreenOpen=currentKaraokeOpen,
                                    openSettingsRequest=currentKaraokeSettingsRequest)
                            }
                        }
                        val overlayChrome = playerExpanded || activeKaraokeTrack != null
                        Box(Modifier.fillMaxSize()) {
                            if(overlayChrome) {
                                Box(Modifier.fillMaxSize()) { desktopAppContent() }
                            } else {
                                Column(Modifier.fillMaxSize()) {
                                    DesktopTitleBar(appWindow,windowPlacement,windowMenu,{windowMenu=it},closeWindow,
                                        isDark=LocalLxColors.current.isDark,
                                        onToggleTheme={
                                            session.setTheme(if(windowPrefs.theme==ThemeMode.LIGHT) ThemeMode.DARK else ThemeMode.LIGHT)
                                        })
                                    Box(Modifier.weight(1f).fillMaxWidth()) { desktopAppContent() }
                                }
                            }
                            if(activeKaraokeTrack!=null && activeKaraokeStore!=null) {
                                Box(Modifier.fillMaxSize()) {
                                    DesktopKaraokeScreen(
                                        track=activeKaraokeTrack,
                                        lyrics=if(trayState.currentTrack?.id==activeKaraokeTrack.id) trayState.lyrics else ParsedLyrics(),
                                        ambientPalette=trayState.ambientPalette,
                                        fluidAmbientEnabled=windowPrefs.animatedCover,
                                        sourceAudioPathProvider={ session.resolveAudioPathForKaraoke(activeKaraokeTrack) },
                                        lyricsProvider={ session.resolveLyricsForKaraoke(activeKaraokeTrack) },
                                        store=activeKaraokeStore,
                                        prepManager=karaokePrepManager,
                                        coverUrlFallback=trayState.currentTrack?.takeIf { it.id==activeKaraokeTrack.id }?.coverUrl,
                                        onOpenSettings={ karaokeTrack=null; karaokeSettingsRequest++ },
                                        onExit={ karaokeTrack=null })
                                }
                            }
                            if(overlayChrome) {
                                Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                                    DesktopTitleBar(appWindow,windowPlacement,windowMenu,{windowMenu=it},closeWindow,
                                        isDark=LocalLxColors.current.isDark || overlayChrome,
                                        onToggleTheme={
                                            session.setTheme(if(windowPrefs.theme==ThemeMode.LIGHT) ThemeMode.DARK else ThemeMode.LIGHT)
                                        },
                                        overlayTransparent=true)
                                }
                            }
                            DesktopResizeOverlay(windowPlacement)
                        }
                    }
                } else LxPureTheme(windowPrefs.theme) {
                    val activeKaraokeTrack = karaokeTrack
                    val activeKaraokeStore = karaokeStore
                    Box(Modifier.fillMaxSize()) {
                        DesktopApp(session,host,shortcuts,keyPrefs,sources,downloads,animationsActive=uiActive,
                            onExpandedChange={playerExpandedState.value=it},externalExpanded=playerExpandedState.value,
                            artworkCache=artworkCache,onOpenKaraoke=onOpenKaraoke,karaokeStore=karaokeStore,
                            karaokePrepManager=karaokePrepManager,karaokeScreenOpen=activeKaraokeTrack!=null,
                            openSettingsRequest=karaokeSettingsRequest)
                        if(activeKaraokeTrack!=null && activeKaraokeStore!=null) {
                            Box(Modifier.fillMaxSize()) {
                                DesktopKaraokeScreen(
                                    track=activeKaraokeTrack,
                                    lyrics=if(trayState.currentTrack?.id==activeKaraokeTrack.id) trayState.lyrics else ParsedLyrics(),
                                    ambientPalette=trayState.ambientPalette,
                                    fluidAmbientEnabled=windowPrefs.animatedCover,
                                    sourceAudioPathProvider={ session.resolveAudioPathForKaraoke(activeKaraokeTrack) },
                                    lyricsProvider={ session.resolveLyricsForKaraoke(activeKaraokeTrack) },
                                    store=activeKaraokeStore,
                                    prepManager=karaokePrepManager,
                                    coverUrlFallback=trayState.currentTrack?.takeIf { it.id==activeKaraokeTrack.id }?.coverUrl,
                                    onOpenSettings={ karaokeTrack=null; karaokeSettingsRequest++ },
                                    onExit={ karaokeTrack=null })
                            }
                        }
                    }
                }
            }
        }
    } finally {
        shortcuts?.close();session.close();downloads?.close();host?.close()
        benchmarkRange?.connectionPool?.evictAll()
        benchmarkPath?.let { runCatching { it.toFile().deleteRecursively() } }
    }
}

@Composable internal fun SharedMobilePlayer(
    state: PlayerState,
    progress: StateFlow<PlaybackProgress>,
    isFavorite: Boolean = false,
    animatedBackground: Boolean = true,
    showingTranslation: Boolean = true,
    downloadRecord: DownloadRecord? = null,
    preferredQuality: AudioQuality = AudioQuality.FLAC24,
    onCollapse: ()->Unit = {}, onToggle: ()->Unit = {}, onNext: ()->Unit = {}, onPrevious: ()->Unit = {},
    onSeek: (Long)->Unit = {}, onRepeat: ()->Unit = {}, onFavorite: ()->Unit = {},
    onAddToPlaylist: ()->Unit = {}, onDownload: ()->Unit = {}, onQueue: ()->Unit = {},
    onQuality: (AudioQuality)->Unit = {}, onSleep: (Int?)->Unit = {},
    readySources: List<UserApiSource> = emptyList(),
    onSource:(String)->Unit = {}, onSwap:()->Unit = {}, onArtist:(String)->Unit = {},
    onAlbum:(Track)->Unit = {},
    onOpenKaraoke: (()->Unit)? = null
) {
    FullPlayerScreen(state=state,progressFlow=progress,isFavorite=isFavorite,downloadRecord=downloadRecord,
        preferredQuality=preferredQuality,fluidAmbientEnabled=animatedBackground,
        showTranslationDefault=showingTranslation,onCollapse=onCollapse,onTogglePlayPause=onToggle,
        onNext=onNext,onPrevious=onPrevious,onSeek=onSeek,onCycleRepeat=onRepeat,
        onToggleFavorite={onFavorite()},onAddToPlaylist={onAddToPlaylist()},onDownload={onDownload()},
        onOpenQueue=onQueue,onSelectQuality=onQuality,onSetSleepTimer=onSleep,
        readySources=readySources,onSelectSource=onSource,onSwitchAlternateSource=onSwap,
        onArtistClick=onArtist,onAlbumClick=onAlbum,onOpenKaraoke=onOpenKaraoke)
}

@Composable internal fun DesktopBackupSummary(proposal:LxBackupPreview) {
    Column(Modifier.heightIn(max=270.dp).verticalScroll(rememberScrollState()),
        verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("准备导入 ${proposal.lists.size} 个歌单，${proposal.songCount} 首曲目。")
        Text("只建立歌单副本，不覆盖现有歌单。启用同步后，副本会同步到已绑定的洛雪服务器。")
        if(proposal.skippedTracks>0) Text("已跳过 ${proposal.skippedTracks} 首本地、重复或不支持的曲目。")
        proposal.lists.take(3).forEach { Text("• ${it.name}",maxLines=1,overflow=TextOverflow.Ellipsis) }
        if(proposal.lists.size>3) Text("另有 ${proposal.lists.size-3} 个歌单。")
    }
}

private val defaultDesktopArtworkHosts=setOf("y.gtimg.cn","qpic.y.qq.com","p3-luna.douyinpic.com","p6-luna.douyinpic.com",
    "p1.music.126.net","p2.music.126.net","p3.music.126.net","p4.music.126.net","p5.music.126.net","p6.music.126.net",
    "img1.kuwo.cn","img2.kuwo.cn","img3.kuwo.cn","img4.kuwo.cn","kwimg1.kuwo.cn","kwimg2.kuwo.cn",
    "kwimg3.kuwo.cn","kwimg4.kuwo.cn","imge.kugou.com","imgessl.kugou.com")

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun DesktopApp(session: DesktopSession, syncHost:DesktopSyncHost?,
    shortcuts:WindowsHotkeys?, keyPrefs:HotkeyPreferences?,
    sources:com.lxpure.music.core.userapi.DesktopSourceLibrary?,downloads:DesktopDownloads?,
    proofPane:String?=null,proofCloud:LxListPreview?=null,proofSync:LxAutoSync?=null,
    proofOnDestination:((DesktopDestination)->Unit)?=null,animationsActive:Boolean=true,searchRequest:Int=0,
    onExpandedChange:((Boolean)->Unit)?=null,externalExpanded:Boolean?=null,
    artworkCache:DesktopArtworkCache?=null,
    onOpenKaraoke:((Track)->Unit)?=null,karaokeStore:KaraokeLocalStore?=null,
    karaokePrepManager:KaraokePrepManager?=null,karaokeScreenOpen:Boolean=false,
    openSettingsRequest:Int=0) {
    val localTracks by session.localSongs.collectAsState()
    val profile by session.settings.collectAsState()
    val preference by session.preferredQuality.collectAsState()
    val state by session.state.collectAsState()
    val notice by session.notice.collectAsState()
    val karaokePrepFlow=remember(karaokePrepManager){karaokePrepManager?.activeJob?:MutableStateFlow<DesktopKaraokePrepState?>(null)}
    val karaokePrep by karaokePrepFlow.collectAsState()
    val karaokePlaylistFlow=remember(karaokePrepManager){karaokePrepManager?.playlistItems?:MutableStateFlow<List<KaraokePlaylistItem>>(emptyList())}
    val karaokePlaylist by karaokePlaylistFlow.collectAsState()
    val karaokeStatusFlow=remember(karaokePrepManager){karaokePrepManager?.queueStatuses?:MutableStateFlow<Map<String,KaraokeQueueProgress>>(emptyMap())}
    val karaokeStatuses by karaokeStatusFlow.collectAsState()
    val karaokeReadyCount=karaokePlaylist.count { item ->
        val status=karaokeStatuses[karaokeStemKey(item.songKey,item.durationMs)]?.status
        status==KaraokeQueueItemStatus.READY_LOCAL || status==KaraokeQueueItemStatus.READY_CLOUD || (status==null && item.stemReady)
    }
    val pending=rememberCoroutineScope()
    val snackbar=remember{SnackbarHostState()}
    fun showMusicNotice(message:String?) {
        if(message!=null)pending.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message,duration=SnackbarDuration.Short)
        }
    }
    LaunchedEffect(notice) {showMusicNotice(notice)}
    var player by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf(false) }
    var alert by remember { mutableStateOf<String?>(null) }
    val favorites=profile.localLoved
    val mode=profile.theme
    var settings by remember { mutableStateOf(proofPane?.startsWith("settings")==true) }
    var sourcesVisible by remember { mutableStateOf(proofPane?.startsWith("sources")==true) }
    var searchVisible by remember { mutableStateOf(proofPane=="search") }
    var discoveryVisible by remember { mutableStateOf(proofPane?.startsWith("discover")==true) }
    val mobileCatalogue=remember(proofPane) {
        if(proofPane==null) MobilePublicCatalogue()
        else MobilePublicCatalogue(MobilePublicTransport { url,_ ->
            if("/api/search/get?" in url)
                """{"code":200,"result":{"songs":[{"id":90001,"name":"合成试听曲目","artists":[{"name":"离屏测试"}],"duration":9000}]}}"""
            else if("/soso/fcgi-bin/client_search_cp?" in url)
                """{"code":0,"data":{"song":{"list":[{"songmid":"FixtureQQ","songname":"合成试听曲目","singer":[{"name":"离屏测试"}],"interval":9}]}}}"""
            else """{"code":200,"playlists":[
                {"id":7,"name":"合成试听歌单","creator":{"nickname":"离屏测试"},"playCount":12,"trackCount":2},
                {"id":8,"name":"我的合成歌单","creator":{"nickname":"离屏测试"},"playCount":30,"trackCount":5}]}"""
        })
    }
    var mobileDiscovery by remember { mutableStateOf(DiscoverSessionState()) }
    var mobilePlaylist by remember { mutableStateOf<OnlinePlaylist?>(null) }
    var mobileLeaderboard by remember { mutableStateOf<LeaderboardItem?>(null) }
    var activeAlbumTrack by remember { mutableStateOf<Track?>(null) }
    var shareVisible by remember {mutableStateOf(false)}
    var mobileSaving by remember { mutableStateOf(false) }
    var localListId by remember {mutableStateOf<String?>(null)}
    var networkListId by remember {mutableStateOf<String?>(null)}
    var showNetworkImport by remember {mutableStateOf(false)}
    var removeNetworkList by remember {mutableStateOf<DesktopNetworkPlaylist?>(null)}
    var removeLocalList by remember {mutableStateOf<DesktopLocalPlaylist?>(null)}
    var m3uProposal by remember {mutableStateOf<LocalPlaylistProposal?>(null)}
    var m3uBusy by remember {mutableStateOf(false)}
    var searchSeed by remember { mutableStateOf(if(proofPane=="search") "合成" else "") }
    var localSearchOnly by remember { mutableStateOf(false) }
    var mobileSearchRequest by remember { mutableStateOf<PendingSearchRequest?>(null) }
    var searchRequestId by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        if(searchSeed.isNotBlank() && !localSearchOnly)mobileSearchRequest=PendingSearchRequest(++searchRequestId,searchSeed)
    }
    var scanning by remember { mutableStateOf(false) }
    var storageBusy by remember {mutableStateOf(false)}
    var stagingBytes by remember {mutableStateOf(0L)}
    var artworkBytes by remember {mutableStateOf(0)}
    var rangedCacheBytes by remember {mutableStateOf(0L)}
    var publicArtworkDiskBytes by remember {mutableStateOf(0L)}
    fun sizeLabel(bytes:Long)=com.lxpure.music.core.musicsdk.FormatUtils.formatSize(bytes)
    var costProbe by remember {mutableStateOf<DesktopNetworkCost.Probe?>(null)}
    var costReady by remember {mutableStateOf(false)}
    LaunchedEffect(settings) {
        if(settings && Platform.isWindows()) {
            costProbe=withContext(Dispatchers.IO){runCatching{DesktopNetworkCost.probeWindowsCost()}.getOrNull()}
            costReady=true
        }
    }
    var checkingRelease by remember {mutableStateOf(false)}
    var availableRelease by remember {mutableStateOf<DesktopReleaseLookup.Result.Available?>(null)}
    var pendingRelease by remember {mutableStateOf<DesktopReleaseLookup.Result.AssetsPending?>(null)}
    fun reportReleaseCheck(result:DesktopReleaseLookup.Result,manual:Boolean) {
        when(result) {
            DesktopReleaseLookup.Result.Current->if(manual) alert="当前已是最新正式版本。"
            DesktopReleaseLookup.Result.NoPublicRelease->if(manual) alert="目前尚没有可检查的桌面正式发布。CI 预览包不会作为更新自动安装。"
            is DesktopReleaseLookup.Result.Available->{pendingRelease=null;availableRelease=result}
            is DesktopReleaseLookup.Result.AssetsPending->if(manual){availableRelease=null;pendingRelease=result}
            is DesktopReleaseLookup.Result.Unavailable->if(manual) alert=result.message
        }
    }
    suspend fun checkDesktopRelease(manual:Boolean) {
        if(manual) checkingRelease=true
        try {
            val result=suspendRunCatching{DesktopReleaseLookup().check(DESKTOP_PREVIEW_VERSION)}
                .getOrElse{DesktopReleaseLookup.Result.Unavailable("无法连接 GitHub，请检查网络或代理设置后重试。")}
            reportReleaseCheck(result,manual)
        } finally {
            if(manual) checkingRelease=false
        }
    }
    var filter by remember { mutableStateOf("") }
    var choosePlaylist by remember(proofPane) {
        mutableStateOf<Track?>(if(proofPane?.startsWith("add-playlist")==true)localTracks.firstOrNull() else null)
    }
    var removeSong by remember { mutableStateOf<Pair<String,Track>?>(null) }
    var trackMenu by remember { mutableStateOf<Pair<String?,Track>?>(null) }
    var collection by remember { mutableStateOf<String?>(when(proofPane) {
        "downloads-200"->"离线下载"
        "favourites-200"->"我喜欢的"
        else->null
    }) }
    var requestedList by remember {
        mutableStateOf(proofCloud?.lists?.firstOrNull{it.id !in setOf("love","default")}?.id?.takeIf{proofPane=="playlist-200"})
    }
    var naming by remember { mutableStateOf<String?>(null) }
    var titleInput by remember { mutableStateOf("") }
    var deleteAsk by remember { mutableStateOf<String?>(null) }
    var clearRecentAsk by remember { mutableStateOf(false) }
    var backupPreview by remember { mutableStateOf<LxBackupPreview?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var showKeys by remember { mutableStateOf(false) }
    var showKaraokeConfigDialog by remember { mutableStateOf(false) }
    var pendingDownloadTracks by remember { mutableStateOf<List<Track>?>(null) }
    var batchSelectSeedTrackId by remember { mutableStateOf<String?>(null) }
    val empty = remember(proofCloud) { MutableStateFlow(proofCloud ?: LxListPreview(emptyList(),null,emptyLxSnapshot)) }
    val cloud by (syncHost?.ledger?.view?:empty).collectAsState()
    val activeSources=remember(sources){sources?.sources?:MutableStateFlow(emptyList())}
    val sourcesState by activeSources.collectAsState()
    val localArtworkPaths=remember(localTracks) {
        localTracks.filter(Track::isLocal).mapNotNull { track ->
            runCatching{track.localUri?.let{track.id to Path.of(it)}}.getOrNull()
        }.toMap()
    }
    val localArtworkPathsState=rememberUpdatedState(localArtworkPaths)
    val defaultArtwork=remember(syncHost) {
        val official=if(proofPane==null)defaultDesktopArtworkHosts else emptySet()
        DesktopArtworkCache(
            allowedHostsProvider={ activeSources.value.filter{it.enabled}.flatMap{it.hosts}.toSet()+official },
            publicDomains=official,
            publicTransport=runCatching{syncHost?.publicArtworkTransport}.getOrNull(),
            localFileProvider={ localArtworkPathsState.value[it] })
    }
    val artwork=artworkCache?:defaultArtwork
    LaunchedEffect(state.currentTrack?.id,state.currentTrack?.coverUrl) {
        val coverUrl=state.currentTrack?.coverUrl
        if(coverUrl.isNullOrBlank()) {
            session.setAmbientPalette(AmbientPalette())
            return@LaunchedEffect
        }
        val bitmap=runCatching {artwork.image(coverUrl,thumbnail=true)}.getOrNull()
        val palette=if(bitmap==null) null
            else withContext(Dispatchers.Default) {runCatching {extractAmbientPalette(bitmap)}.getOrNull()}
        session.setAmbientPalette(palette ?: AmbientPalette())
    }
    LaunchedEffect(settings,sources,artwork) {
        if(settings) {
            artworkBytes=artwork.estimatedCacheBytes()
            publicArtworkDiskBytes=withContext(Dispatchers.IO){runCatching{syncHost?.publicArtworkBytes()?:0L}.getOrDefault(0L)}
            stagingBytes=sources?.let { entry -> runCatching {session.inspectTemporaryAudio(entry.staged).bytes}.getOrDefault(0L) }?:0L
            rangedCacheBytes=withContext(Dispatchers.IO){runCatching{syncHost?.audioRangeCache?.bytes()?:0L}.getOrDefault(0L)}
        }
    }
    fun clearTemporaryStorage() {
        if(storageBusy) return
        storageBusy=true
        pending.launch {
            val stats=sources?.let { entry -> runCatching {session.inspectTemporaryAudio(entry.staged,clear=true)}.getOrNull() }
            val freedPages=withContext(Dispatchers.IO){runCatching{syncHost?.audioRangeCache?.clear()?:0L}.getOrNull()}
            rangedCacheBytes=withContext(Dispatchers.IO){runCatching{syncHost?.audioRangeCache?.bytes()?:0L}.getOrDefault(0L)}
            val freedImages=withContext(Dispatchers.IO){runCatching{syncHost?.clearPublicArtwork()?:0L}.getOrNull()}
            publicArtworkDiskBytes=withContext(Dispatchers.IO){runCatching{syncHost?.publicArtworkBytes()?:0L}.getOrDefault(0L)}
            artwork.clearCache()
            artworkBytes=0
            if(stats!=null) stagingBytes=stats.bytes
            storageBusy=false
            alert=when {
                sources!=null && stats==null -> "已清理封面缓存，暂时无法读取临时音频目录。"
                (stats?.failed?:0)>0 -> "已清理可用缓存，仍有临时文件未能移除。正在播放和离线下载未动。"
                freedPages==null || freedImages==null -> "已清理可用缓存，部分播放或封面缓存暂不可访问。"
                (stats?.removed?:0)>0 || freedPages+freedImages>0L -> "已清理 ${sizeLabel((stats?.freed?:0L)+freedPages+freedImages)} 临时文件；正在播放和离线下载未动。"
                else -> "已清理封面缓存；没有需要清理的闲置音频。"
            }
        }
    }

    val playerSources=remember(sourcesState) {
        sourcesState.filter{it.enabled}.mapIndexed { index,entry ->
            UserApiSource(entry.script.id,entry.name,"","","","","",null,true,index)
        }
    }
    val downloadFlow=remember(downloads){downloads?.records?:MutableStateFlow(emptyList())}
    val downloadRows by downloadFlow.collectAsState()
    val downloadedQualities = remember(downloadRows) {
        downloadRows.asSequence()
            .filter { it.status == DownloadStatus.COMPLETED && !it.filePath.isNullOrBlank() }
            .associate { it.trackId to it.quality }
    }
    val userLists=remember(cloud.lists,profile.privatePlaylistRows) {
        desktopPlaylistViews(cloud.lists,profile.privatePlaylistRows)
    }
    val activeList=userLists.firstOrNull{it.id==requestedList}
    val playlistEditor=remember(session,syncHost){syncHost?.ledger?.let{DesktopPlaylistCoordinator(session,it)}}
    fun playlistEditor()=playlistEditor?:error("本机歌单资料不可写。")
    val remoteFavorites = remember(cloud) { cloud.lists.firstOrNull { it.id=="love" }?.importableTracks().orEmpty() }
    val loved = remember(remoteFavorites) { remoteFavorites.map(Track::id).toSet() }
    val networkTracks=remember(profile.networkPlaylists){
        profile.networkPlaylists.flatMap(DesktopNetworkPlaylist::tracks).distinctBy(Track::id)
    }
    val privateCatalogue=remember(profile.localPlaylists,profile.recent,profile.privatePlaylistRows) {
        (profile.localPlaylists.flatMap(DesktopLocalPlaylist::publicTracks)+profile.recent.filter{it.source==MusicSource.SODA}+
            profile.privatePlaylistRows.flatMap{list->list.rows.map(DesktopPrivatePlaylistRow::track)})
            .distinctBy(Track::id)
    }
    val localFavorites = remember(localTracks,networkTracks,privateCatalogue,favorites) {
        (localTracks+networkTracks+privateCatalogue).filter { it.id in favorites }.distinctBy(Track::id)
    }
    val networkPlaylist=profile.networkPlaylists.firstOrNull {it.id==networkListId}
    fun privateTrack(track:Track)=track.isLocal || track.source==MusicSource.HTTPS
    val localPlaylist=profile.localPlaylists.firstOrNull { it.id==localListId }

    fun pickM3u() {
        if(m3uBusy)return
        val path=DesktopNativeDialogs.openFiles(null,"选择 M3U 歌单","M3U 歌单 (*.m3u, *.m3u8)",
            "*.m3u;*.m3u8",multiSelect=false).firstOrNull() ?: return
        m3uBusy=true
        pending.launch {
            val result=withContext(Dispatchers.IO){runCatching {readLocalPlaylist(path)}}
            m3uBusy=false
            result.onSuccess { m3uProposal=it }.onFailure {
                alert=if(it is IllegalArgumentException || it is IllegalStateException) it.message
                    else "无法读取此本地歌单；音乐库未修改。"
            }
        }
    }
    fun isMatch(track:Track) = filter.isBlank() || listOf(track.title,track.artist,track.album).any { it.contains(filter.trim(),ignoreCase=true) }
    fun syncEdit(edit:suspend()->Unit) { pending.launch { runCatching { edit() }.onFailure { alert=it.message?: "无法保存这项歌单修改。" } } }
    fun addToNamedPlaylist(id:String,track:Track) {
        syncEdit {showMusicNotice(playlistEditor().add(id,track))}
    }
    fun newPlaylistWithTrack(name:String,track:Track) {
        syncEdit {
            val created=playlistEditor().create(name,track)
            showMusicNotice(created.message)
        }
    }
    fun moveWithinPlaylist(id:String,track:Track,direction:Int) {
        syncEdit {if(!playlistEditor().move(id,track.id,direction))showMusicNotice("这首歌已在边缘位置")}
    }
    fun executeDownloadWithQuality(tracks:List<Track>, quality:AudioQuality) {
        if(downloads==null) {alert="本机离线资料无法安全打开。";return}
        if(tracks.size==1) {
            val track=tracks.first()
            if(track.isLocal) return
            if(track.source==MusicSource.HTTPS){alert="此网络歌单只播放，不自动下载。";return}
            val existing=downloads.completedQuality(track)
            if(existing!=null && existing.priority>=quality.priority) {
                showMusicNotice("《${track.title}》已下载 ${existing.downloadedLabel} 音质")
                return
            }
            downloads.enqueue(track,quality,profile.automaticCrossPlatform)
            showMusicNotice("开始下载《${track.title}》(${quality.downloadedLabel}，无对应音质自动降级)")
        } else {
            val result=downloads.enqueueBatch(tracks,quality,profile.automaticCrossPlatform)
            val msg=buildString {
                if(result.queued>0) append("已加入 ${result.queued} 首下载队列（目标 ${quality.downloadedLabel}，缺音质自动降级）")
                else append("所选歌曲均已下载同等或更高音质")
                if(result.queued>0 && result.skippedExisting>0) append("，跳过 ${result.skippedExisting} 首已下载")
            }
            showMusicNotice(msg)
        }
    }
    fun requestDownloadTracks(tracks:List<Track>) {
        val valid=tracks.filter { !it.isLocal && it.source!=MusicSource.HTTPS }.distinctBy(Track::id)
        if(valid.isEmpty()) {
            if(tracks.any { it.source==MusicSource.HTTPS }) alert="此网络歌单只播放，不自动下载。"
            return
        }
        if(downloads==null) {alert="本机离线资料无法安全打开。";return}
        pendingDownloadTracks=valid
    }
    fun download(track:Track?) {
        if(track==null || track.isLocal)return
        if(track.source==MusicSource.HTTPS){alert="此网络歌单只播放，不自动下载。";return}
        requestDownloadTracks(listOf(track))
    }
    fun scanFolder() {
        val path=DesktopNativeDialogs.pickFolder(null,"选择本地音乐文件夹") ?: return
        scanning=true
        pending.launch {
            val result=runCatching {session.scanLocalFolder(path)}
            scanning=false
            result.onSuccess { count->
                alert=if(count==0)"未发现新的 ${LocalMusicReader.supportedDescription} 音乐。" else "已添加 $count 首本地音乐，不会上传到同步服务器。"
            }.onFailure {alert="没有扫描到文件，请检查目录是否可读。"}
        }
    }
    fun pickBackup() {
        if(backupBusy || syncHost==null) return
        val path=DesktopNativeDialogs.openFiles(null,"导入洛雪歌单备份","洛雪歌单 (*.lxmc, *.json)",
            "*.lxmc;*.json",multiSelect=false).firstOrNull() ?: return
        backupBusy=true
        pending.launch {
            val result=withContext(Dispatchers.IO) { runCatching { readLxPlaylistBackup(path) } }
            backupBusy=false
            result.onSuccess { backupPreview=it }.onFailure {
                alert=if(it is com.lxpure.music.core.sync.LxSyncException) it.message
                    else "无法读取歌单备份；未导入任何内容。"
            }
        }
    }
    fun pick() {
        val found=DesktopNativeDialogs.openFiles(null,"打开本地音频","音频文件",
            "*.flac;*.mp3;*.wav;*.m4a;*.ogg;*.opus",multiSelect=true)
        if(found.isNotEmpty()) {
            player=true
            pending.launch { session.open(found) }
        }
    }
    fun clearMobileDetails() {
        mobilePlaylist=null
        mobileLeaderboard=null
    }
    suspend fun persistMobilePlaylist(detail:MobilePlaylistDetail,chart:Boolean=false):String? {
        if(detail.playlist.source==MusicSource.SODA)return session.savePrivateCataloguePlaylist(detail,chart)
        val host=syncHost?:error("音乐库当前不可用，未导入内容。")
        return saveMobileSharedPlaylist(host.ledger,detail,chart)
    }
    fun selectDestination(destination:DesktopDestination) {
        clearMobileDetails()
        activeAlbumTrack=null
        player=false;localSearchOnly=false;mobileSearchRequest=null;localListId=null;networkListId=null;requestedList=null;collection=null;filter=""
        settings=destination==DesktopDestination.Settings
        sourcesVisible=destination==DesktopDestination.Sources
        discoveryVisible=destination==DesktopDestination.Discover
        searchVisible=destination==DesktopDestination.Search
        if(searchVisible)searchSeed=""
    }
    fun requireKaraokeConfigured(): Boolean {
        val cfg = karaokeStore?.let { runCatching { it.loadConfig() }.getOrNull() }
        if (cfg?.isKaraokeReady == true) return true
        showKaraokeConfigDialog = true
        return false
    }
    fun openAlbumDetail(track:Track) {
        player=false
        onExpandedChange?.invoke(false)
        activeAlbumTrack=track
    }
    fun openQueueSource(source:PlaybackQueueSource) {
        val target=source.resolveDesktopOrigin(userLists.map{it.id}.toSet(),
            profile.localPlaylists.map{it.id}.toSet(),profile.networkPlaylists.map{it.id}.toSet())
        if(target==null) {
            alert="未找到原歌单，当前队列曲目仍可继续播放。"
            return
        }
        when(target) {
            is DesktopQueueOrigin.PublicPlaylist -> {
                selectDestination(DesktopDestination.Discover)
                mobileDiscovery=mobileDiscovery.selectSource(target.data.source)
                mobilePlaylist=target.data
            }
            is DesktopQueueOrigin.Chart -> {
                selectDestination(DesktopDestination.Discover)
                mobileDiscovery=mobileDiscovery.selectSource(target.data.source)
                mobileLeaderboard=target.data
            }
            else -> {
                selectDestination(DesktopDestination.Library)
                when(target) {
                    is DesktopQueueOrigin.Collection -> collection=target.title
                    is DesktopQueueOrigin.SyncedList -> requestedList=target.id
                    is DesktopQueueOrigin.LocalList -> localListId=target.id
                    is DesktopQueueOrigin.NetworkList -> networkListId=target.id
                    else -> Unit
                }
            }
        }
    }
    val currentDestination=when {
        sourcesVisible -> DesktopDestination.Sources
        settings -> DesktopDestination.Settings
        searchVisible -> DesktopDestination.Search
        discoveryVisible -> DesktopDestination.Discover
        else -> DesktopDestination.Library
    }
    val expanded=player && state.currentTrack!=null
    LaunchedEffect(expanded) { onExpandedChange?.invoke(expanded) }
    LaunchedEffect(externalExpanded) { if(externalExpanded==false) player=false }
    if(proofOnDestination!=null) LaunchedEffect(currentDestination) {proofOnDestination(currentDestination)}
    LaunchedEffect(searchRequest) {
        if(searchRequest>0) selectDestination(DesktopDestination.Search)
    }
    LaunchedEffect(openSettingsRequest) {
        if(openSettingsRequest>0) {
            player=false
            selectDestination(DesktopDestination.Settings)
        }
    }
    LaunchedEffect(Unit) {
        if(proofCloud==null && syncHost!=null) checkDesktopRelease(false)
    }
    val activeShortcut=if(currentDestination==DesktopDestination.Library) when(collection) {
        "我喜欢的" -> "favorites"
        "本地音乐" -> "local"
        "离线下载" -> "downloads"
        "最近播放" -> "recent"
        else -> null
    } else null
    val sidebarPlaylists=buildList {
        userLists.forEach { view ->
            add(SidebarPlaylistItem(
                id="user:"+view.id,name=view.title,count=view.tracks.size,
                selected=currentDestination==DesktopDestination.Library && requestedList==view.id,
                onClick={
                    selectDestination(DesktopDestination.Library)
                    requestedList=view.id
                }
            ))
        }
        profile.localPlaylists.forEach { list ->
            add(SidebarPlaylistItem(
                id="local:"+list.id,name=list.title,count=list.trackIds.size,
                selected=currentDestination==DesktopDestination.Library && localListId==list.id,
                onClick={
                    selectDestination(DesktopDestination.Library)
                    localListId=list.id
                }
            ))
        }
        profile.networkPlaylists.forEach { list ->
            add(SidebarPlaylistItem(
                id="network:"+list.id,name=list.title,count=list.rows.size,
                selected=currentDestination==DesktopDestination.Library && networkListId==list.id,
                onClick={
                    selectDestination(DesktopDestination.Library)
                    networkListId=list.id
                }
            ))
        }
    }
    LxPureTheme(mode) {
        val lx=LocalLxColors.current
        CompositionLocalProvider(LocalContentColor provides lx.textPrimary,LocalDesktopArtwork provides artwork,
            LocalAnimationsActive provides animationsActive,LocalDownloadedQualities provides downloadedQualities) {
          Box(Modifier.fillMaxSize()) {
          DesktopNavigationShell(currentDestination,sources!=null,::selectDestination,
              Modifier.onPreviewKeyEvent { key ->
                if(key.type==KeyEventType.KeyDown && key.isCtrlPressed && key.key==Key.K) {
                    selectDestination(DesktopDestination.Search);true
                } else false
              }.focusable(),
              activeShortcut=activeShortcut,
              onOpenFavorites={selectDestination(DesktopDestination.Library);collection="我喜欢的"},
              onOpenLocal={selectDestination(DesktopDestination.Library);collection="本地音乐"},
              onOpenDownloads={selectDestination(DesktopDestination.Library);collection="离线下载"},
              onOpenRecent={selectDestination(DesktopDestination.Library);collection="最近播放"},
              playlists=sidebarPlaylists,
              onCreatePlaylist=if(syncHost!=null || proofPane=="library") ({naming="new";titleInput=""}) else null) {
          Column(Modifier.fillMaxSize()) {
          Box(Modifier.weight(1f).fillMaxWidth().background(lx.background)) {
            val discoveryPlaylist=mobilePlaylist
            val discoveryBoard=mobileLeaderboard
            val albumTrack=activeAlbumTrack
            if(albumTrack!=null && !expanded) {
                val albumTitle=albumTrack.album.trim().ifBlank { "未知专辑" }
                OnlinePlaylistDetailScreen(
                    loadKey="album:${albumTrack.id}:${albumTrack.albumId.orEmpty()}:${albumTrack.albumMid.orEmpty()}",
                    title=albumTitle,
                    coverUrl=albumTrack.coverUrl,
                    loadDetail={suspendRunCatching {
                        mobileCatalogue.getAlbumDetail(albumTrack,localTracks+localFavorites+profile.recent)
                    }},
                    currentTrackId=state.currentTrack?.id,isPlaying=state.isPlaying,bottomPadding=0.dp,
                    onBack={activeAlbumTrack=null},
                    onPlayTracks={rows,index->
                        session.playRows(rows,index,PlaybackQueueSource(QueueSourceType.ONLINE_PLAYLIST,albumTitle))
                        player=true
                    },
                    onSaveToLibrary={detail,markSaved->
                        if(!mobileSaving) {
                            mobileSaving=true
                            pending.launch {
                                val saved=suspendRunCatching {persistMobilePlaylist(detail)}
                                mobileSaving=false
                                saved.onSuccess {markSaved(true)}
                                    .onFailure {alert=it.message?:"未收藏专辑，现有音乐库未修改。"}
                            }
                        }
                    },
                    onTrackMore={trackMenu=null to it},
                    onBatchDownload={requestDownloadTracks(it)},
                    batchSelectSeedTrackId=batchSelectSeedTrackId,
                    onConsumeBatchSelectSeed={batchSelectSeedTrackId=null}
                )
            } else if(!expanded && (discoveryPlaylist!=null || discoveryBoard!=null)) {
                OnlinePlaylistDetailScreen(
                    loadKey=discoveryPlaylist?.let { "list:"+it.id }?:("board:"+discoveryBoard?.id),
                    title=discoveryPlaylist?.name?:discoveryBoard?.name.orEmpty(),
                    coverUrl=discoveryPlaylist?.coverUrl,
                    loadDetail={suspendRunCatching {
                        if(discoveryPlaylist!=null)mobileCatalogue.getPlaylistDetail(discoveryPlaylist.source,discoveryPlaylist.id)
                        else mobileCatalogue.getLeaderboardDetail(requireNotNull(discoveryBoard))
                    }},
                    currentTrackId=state.currentTrack?.id,isPlaying=state.isPlaying,bottomPadding=0.dp,
                    onBack=::clearMobileDetails,
                    onPlayTracks={rows,index->
                        val origin = if(discoveryPlaylist!=null) PlaybackQueueSource(QueueSourceType.ONLINE_PLAYLIST,
                            discoveryPlaylist.name,onlinePlaylist=discoveryPlaylist) else discoveryBoard?.let{
                            PlaybackQueueSource(QueueSourceType.LEADERBOARD,it.name,leaderboard=it)
                        }
                        session.playRows(rows,index,origin);player=true
                    },
                    onSaveToLibrary={detail,markSaved->
                        if(!mobileSaving) {
                            mobileSaving=true
                            pending.launch {
                                val saved=suspendRunCatching {persistMobilePlaylist(detail,discoveryBoard!=null)}
                                mobileSaving=false
                                saved.onSuccess {markSaved(true)}
                                    .onFailure {alert=it.message?:"未收藏歌单，现有音乐库未修改。"}
                            }
                        }
                    },onTrackMore={trackMenu=null to it},
                    onBatchDownload={requestDownloadTracks(it)},
                    batchSelectSeedTrackId=batchSelectSeedTrackId,
                    onConsumeBatchSelectSeed={batchSelectSeedTrackId=null})
            } else if(networkPlaylist!=null && !expanded) {
                val songs=remember(networkPlaylist){networkPlaylist.tracks()}
                DesktopLocalTrackListPane(networkPlaylist.id,networkPlaylist.title,"HTTPS 网络歌单 · 仅本机 · 不同步",
                    songs,state.currentTrack,state.isPlaying,onBack={networkListId=null},
                    onDelete={removeNetworkList=networkPlaylist},
                    onPlay={rows,index->session.playRows(rows,index,desktopPlaylistOrigin(networkPlaylist.id,networkPlaylist.title));player=true},onMore={trackMenu=null to it})
            } else if(localPlaylist!=null && !expanded) {
                val songs=remember(localTracks,localPlaylist) {
                    if(localPlaylist.isPrivateCatalogue)localPlaylist.publicTracks
                    else localPlaylist.trackIds.mapNotNull(localTracks.associateBy(Track::id)::get)
                }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        DesktopLocalTrackListPane(localPlaylist.id,localPlaylist.title,
                            if(localPlaylist.isPrivateCatalogue)"汽水音乐 · 仅本机，不与洛雪同步" else "仅本机 · 不参与洛雪同步",
                            songs,state.currentTrack,state.isPlaying,
                            onBack={localListId=null},onDelete={removeLocalList=localPlaylist},
                            onPlay={rows,index->session.playRows(rows,index,desktopPlaylistOrigin(localPlaylist.id,localPlaylist.title));player=true},
                            onMore={trackMenu=null to it})
                    }
                }
            } else if(discoveryVisible && !expanded) {
                DiscoverScreen(mobileCatalogue,mobileDiscovery,
                    onSelectSource={mobileDiscovery=mobileDiscovery.selectSource(it)},
                    onRetryLoad={mobileDiscovery=mobileDiscovery.requestRefresh()},
                    onCommitPlaylists={platform,generation,playlists->
                        mobileDiscovery=mobileDiscovery.commitFetchedPlaylists(platform,generation,playlists)
                    },bottomPadding=0.dp,
                    onOpenPlaylist={mobilePlaylist=it},
                    onOpenLeaderboard={mobileLeaderboard=it})
            } else if (sourcesVisible && sources!=null && !expanded) {
                Box(Modifier.fillMaxSize().padding(24.dp)) { DesktopSourceScreen(sources) {selectDestination(DesktopDestination.Settings)} }
            } else if (expanded) {
                Box(Modifier.fillMaxSize())
            } else if(searchVisible && !localSearchOnly) {
                SearchScreen(mobileCatalogue,profile.searchHistory,state.currentTrack?.id,state.isPlaying,
                    bottomPadding=0.dp,pendingSearchRequest=mobileSearchRequest,
                    onConsumeSearchRequest={id->if(mobileSearchRequest?.id==id)mobileSearchRequest=null},
                    onSaveSearchQuery={session.rememberSearch(it)},
                    onClearSearchHistory={session.clearSearchHistory()},
                    onPlayTracks={rows,index->session.playRows(rows,index,PlaybackQueueSource(QueueSourceType.SEARCH,"搜索结果"));player=true},
                    onTrackMore={trackMenu=null to it},onLocalSearch={localSearchOnly=true},
                    onBatchDownload={requestDownloadTracks(it)},
                    batchSelectSeedTrackId=batchSelectSeedTrackId,
                    onConsumeBatchSelectSeed={batchSelectSeedTrackId=null})
            } else if(searchVisible) {
                val allTracks=remember(cloud,localTracks,networkTracks,privateCatalogue,profile.recent) {
                    (localTracks.asSequence()+networkTracks.asSequence()+privateCatalogue.asSequence()+cloud.lists.asSequence().flatMap { it.importableTracks().asSequence() }+
                        profile.recent.asSequence()).take(6_000).distinctBy(Track::id).toList()
                }
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        DesktopSearchPane(searchSeed,allTracks,state.currentTrack,state.isPlaying, {localSearchOnly=false},
                            onPlay={ rows,index -> session.playRows(rows,index,PlaybackQueueSource(QueueSourceType.SEARCH,"搜索结果"));player=true },
                            onMore={trackMenu=null to it},
                            onCatalogue=null,
                            history=profile.searchHistory,onSaveSearch={session.rememberSearch(it)},
                            onClearSearch={session.clearSearchHistory()})
                    }
                }
            } else if(settings) {
                val offlineSize=downloadRows.filter{it.status==DownloadStatus.COMPLETED && it.filePath!=null}
                    .sumOf {it.totalBytes.coerceAtLeast(0)}
                DesktopOriginalSettingsScreen(
                    settings=AppSettings(preferredQuality=preference,autoFallbackSource=profile.automaticCrossPlatform,
                        themeMode=mode,fluidAmbientBackground=profile.animatedCover,showTranslationLyrics=profile.showLyricTranslation,
                        wifiOnlyHighQuality=profile.meteredDataSaver,disableAutoPlayOnLaunch=profile.noAutoStart),
                    sources=playerSources,downloadedBytes=offlineSize,cacheBytes=stagingBytes+rangedCacheBytes+publicArtworkDiskBytes+artworkBytes.toLong(),
                    bottomPadding=14.dp,onBack={selectDestination(DesktopDestination.Library)},
                    onOpenSourceManager={if(sources!=null)selectDestination(DesktopDestination.Sources)
                        else alert="本机音源管理暂不可用。"},
                    onSelectQuality={session.setPreferredQuality(it)},onToggleAutoFallback={session.setAutomaticCrossPlatform(it)},
                    onToggleMeteredDataSaver=if(costProbe?.flags!=null) ({flag:Boolean->session.setMeteredDataSaver(flag)}) else null,
                    meteredNote=if(Platform.isWindows() && costProbe?.flags==null) when {
                        !costReady -> "正在读取 Windows 的网络计量状态。"
                        costProbe?.interfaceUnavailable==true -> "当前 Windows 未提供计量接口，默认按偏好音质播放。"
                        else -> "暂时无法判断当前网络是否计量，仍按偏好音质播放。"
                    } else null,
                    onToggleDisableAutoPlayOnLaunch={session.setNoAutoStart(it)},onSelectTheme={session.setTheme(it)},
                    onToggleFluidAmbient={session.setAnimation(it)},onToggleTranslation={session.setTranslation(it)},
                    onScanLocalMusic={if(!scanning)scanFolder()},onClearCache={if(!storageBusy)clearTemporaryStorage()},
                    isCheckingUpdate=checkingRelease,onCheckUpdate={
                        if(!checkingRelease) pending.launch { checkDesktopRelease(true) }
                    },lxAutoSync=syncHost?.sync?:proofSync,versionName=DESKTOP_PREVIEW_VERSION,
                    karaokeStore=karaokeStore,
                    desktopExtras={
                        if(shortcuts!=null && keyPrefs!=null) GlassCard(Modifier.fillMaxWidth(),cornerRadius=20.dp) {
                            TextButton({showKeys=true}) { Text("Windows 自定义全局快捷键") }
                        }
                        // Preserve the old opt-in; do not add a non-mobile fallback to the main settings.
                        if(profile.onlineLyrics) GlassCard(Modifier.fillMaxWidth(),cornerRadius=20.dp) {
                            Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text("关闭旧版启用的 LRCLIB 备选歌词",Modifier.weight(1f))
                                Switch(true,{session.setOnlineLyrics(false)})
                            }
                        }
                    })
            } else if (activeList!=null) {
                val tracks=activeList.tracks
                val origin=desktopPlaylistOrigin(activeList.id,activeList.title)
                val editable=activeList.editable
                CollectionDetailScreen(title=activeList.title,subtitle=activeList.subtitle,
                    tracks=tracks,currentTrackId=state.currentTrack?.id,isPlaying=state.isPlaying,bottomPadding=12.dp,
                    showDeletePlaylistAction=editable,enableTrackSearch=true,searchScopeKey=activeList.id,
                    onBack={selectDestination(DesktopDestination.Library)},
                    onPlayAll={session.playRows(tracks,0,origin);player=true},
                    onPlayTrackAt={index->session.playRows(tracks,index,origin);player=true},
                    onTrackMore={trackMenu=activeList.id to it},
                    onEditPlaylist=if(editable)({naming=activeList.id;titleInput=activeList.title}) else null,
                    onDeletePlaylist=if(editable)({deleteAsk=activeList.id}) else null,
                    onBatchDownload={requestDownloadTracks(it)},
                    batchSelectSeedTrackId=batchSelectSeedTrackId,
                    onConsumeBatchSelectSeed={batchSelectSeedTrackId=null})
            } else if (collection=="离线下载") {
                val origin=collectionOrigin("离线下载")
                val completed=downloadRows.filter{it.status==DownloadStatus.COMPLETED}.map{it.track}
                val records=if(proofPane=="downloads-200") profile.recent.take(2).mapIndexed{idx,track->
                    DownloadRecord(trackId=track.id,track=track,quality=AudioQuality.FLAC,
                        status=if(idx==0)DownloadStatus.DOWNLOADING else DownloadStatus.COMPLETED,
                        progress=if(idx==0)0.46f else 1.0f,filePath=null,totalBytes=5_000_000L,
                        errorMessage=null,updatedAt=0L)
                } else downloadRows
                DownloadsDetailScreen(records,state.currentTrack?.id,state.isPlaying,bottomPadding=12.dp,
                    onBack={selectDestination(DesktopDestination.Library)},onPlayTrack={track->
                        val index=completed.indexOfFirst{it.id==track.id}
                        if(index>=0)session.playRows(completed,index,origin) else session.playRows(listOf(track),0,origin)
                        player=true
                    },onPlayAllCompleted={rows->session.playRows(rows,0,origin);player=true},onRetryDownload={download(it)},
                    onDeleteDownload={id->
                        if(state.currentTrack?.id==id)alert="请先切换到其他曲目，再移除此离线文件。"
                        else downloads?.remove(id,false)
                    })
            } else if (collection == "卡拉OK歌单") {
                val manager = karaokePrepManager
                DesktopKaraokePlaylistPane(
                    items = karaokePlaylist,
                    statuses = karaokeStatuses,
                    onBack = { selectDestination(DesktopDestination.Library) },
                    onSing = { item ->
                        if (requireKaraokeConfigured()) {
                            val track = manager?.decodeTrack(item)
                            if (track != null) {
                                session.pauseIfPlaying()
                                onOpenKaraoke?.invoke(track)
                            }
                        }
                    },
                    onRemove = { item ->
                        manager?.removeFromKaraokePlaylist(item.songKey)
                        showMusicNotice("已从卡拉OK歌单移除《${item.title}》")
                    },
                    onSyncOrRetry = {
                        if (requireKaraokeConfigured()) {
                            manager?.retryUnreadyInPlaylist { session.resolveAudioPathForKaraoke(it) }
                            showMusicNotice("正在同步云端歌单并解析未就绪伴奏…")
                        }
                    })
            } else if(collection!=null) {
                val label=requireNotNull(collection)
                val origin=collectionOrigin(label)
                val tracks=when(label) {
                    "我喜欢的" -> (localFavorites+remoteFavorites).distinctBy(Track::id)
                    "最近播放" -> profile.recent
                    "本地音乐" -> localTracks
                    else -> emptyList()
                }
                CollectionDetailScreen(title=label,subtitle="共 "+tracks.size+" 首",tracks=tracks,
                    currentTrackId=state.currentTrack?.id,isPlaying=state.isPlaying,bottomPadding=12.dp,
                    enableTrackSearch=true,searchScopeKey=label,
                    showScanAction=label=="本地音乐",isLoading=scanning,showClearAction=label=="最近播放",
                    emptyHint=if(label=="本地音乐")"还没有本地音频" else "暂无歌曲",
                    onBack={selectDestination(DesktopDestination.Library)},
                    onPlayAll={session.playRows(tracks,0,origin);player=true},
                    onPlayTrackAt={index->session.playRows(tracks,index,origin);player=true},
                    onTrackMore={trackMenu=null to it},onScanLocal={if(!scanning)scanFolder()},
                    onOpenLocalFiles=if(label=="本地音乐") ::pick else null,
                    onClearAction={clearRecentAsk=true},
                    onBatchDownload=if(label!="本地音乐") ({requestDownloadTracks(it)}) else null,
                    batchSelectSeedTrackId=if(label!="本地音乐") batchSelectSeedTrackId else null,
                    onConsumeBatchSelectSeed={batchSelectSeedTrackId=null})
            } else {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalAlignment=Alignment.CenterVertically) {
                        Text("音乐库",Modifier.weight(1f).padding(end=8.dp),style=MaterialTheme.typography.headlineLarge,
                            maxLines=1,overflow=TextOverflow.Ellipsis)
                        Button(::pick) {
                            Icon(Icons.Rounded.FolderOpen,null,Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("打开本地音频")
                        }
                    }
                    run {
                        OutlinedTextField(filter,{filter=it},modifier=Modifier.fillMaxWidth(),singleLine=true,
                            leadingIcon={Icon(Icons.Rounded.Search,null)}, label={Text("筛选歌单和本地音乐")})
                        val songs=localTracks.filter(::isMatch)
                        val lists=userLists.filter { filter.isBlank() || it.title.contains(filter.trim(),ignoreCase=true) }
                        val webLists=profile.networkPlaylists.filter {filter.isBlank() || it.title.contains(filter.trim(),ignoreCase=true)}
                        val privateLists=profile.localPlaylists.filter { filter.isBlank() || it.title.contains(filter.trim(),ignoreCase=true) }
                        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(16.dp),
                            contentPadding=PaddingValues(vertical=14.dp)) {
                            if(filter.isBlank() && sources!=null && sourcesState.none{it.enabled}) item {
                                GlassCard(Modifier.fillMaxWidth(),cornerRadius=20.dp,onClick={sourcesVisible=true}) {
                                    Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(
                                        lx.accent.copy(alpha=0.16f),Color(0xFF818CF8).copy(alpha=0.10f)
                                    ))).padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                                        Box(Modifier.size(40.dp).clip(CircleShape).background(lx.accent.copy(alpha=0.2f)),
                                            contentAlignment=Alignment.Center) { Icon(Icons.Rounded.Bolt,null,tint=lx.accent) }
                                        Spacer(Modifier.width(14.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text("导入洛雪自定义源 (.js)",style=MaterialTheme.typography.titleMedium)
                                            Text("兼容洛雪 .js 自定义源协议，可导入本地文件和脚本代码。",color=lx.textSecondary)
                                        }
                                        Icon(Icons.Rounded.ChevronRight,null,tint=lx.textTertiary)
                                    }
                                }
                            }
                            if(filter.isBlank()) item {
                                DesktopLibraryTiles((localFavorites.size+remoteFavorites.size),localTracks.size,profile.recent.size,
                                    downloadRows.count { it.status==DownloadStatus.COMPLETED },
                                    karaokeCount=karaokePlaylist.size,karaokeReady=karaokeReadyCount) { name ->
                                    if (name != "卡拉OK歌单" || requireKaraokeConfigured()) {
                                        collection=name;filter=""
                                    }
                                }
                            }
                            item {
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Text("我的歌单",style=MaterialTheme.typography.titleLarge)
                                    if(syncHost!=null || proofPane=="library") Row(horizontalArrangement=Arrangement.spacedBy(7.dp)) {
                                        SmallActionPill(Icons.Rounded.FolderOpen,if(backupBusy) "导入中" else "导入") {pickBackup()}
                                        SmallActionPill(Icons.Rounded.Add,"新建") {naming="new";titleInput=""}
                                    }
                                }
                            }
                            item {
                                TextButton({shareVisible=true}) {Text("导入外部歌单")}
                            }
                            itemsIndexed(lists,key={ i,l -> l.id+"-"+i }) { _,item ->
                                PlaylistLibraryRow(item.title,item.tracks.size,item.tracks.firstOrNull()?.coverUrl,false) {
                                    requestedList=item.id;filter=""
                                }
                            }
                            item {
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Text("本地歌单",style=MaterialTheme.typography.titleMedium)
                                    TextButton(::pickM3u,enabled=!m3uBusy) {Text(if(m3uBusy)"读取中…" else "导入 M3U")}
                                }
                            }
                            itemsIndexed(privateLists,key={_,list->"local-"+list.id}) {_,list->
                                PlaylistLibraryRow(list.title,list.trackIds.size,list.artwork,list.isPrivateCatalogue){localListId=list.id}
                            }
                            item {
                                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,
                                    verticalAlignment=Alignment.CenterVertically) {
                                    Text("网络歌单",style=MaterialTheme.typography.titleMedium)
                                    TextButton({showNetworkImport=true}){Text("添加 HTTPS 歌单／音频")}
                                }
                            }
                            itemsIndexed(webLists,key={_,list->list.id}) {_,list->
                                PlaylistLibraryRow(list.title,list.rows.size,null,false){networkListId=list.id}
                            }
                            item {
                                Text("本地音乐",Modifier.padding(top=12.dp,bottom=4.dp),style=MaterialTheme.typography.titleMedium)
                                if(localTracks.isEmpty()) Text("尚未打开音频 · 支持 ${LocalMusicReader.supportedDescription} 与同名 LRC。",color=lx.textSecondary)
                                if(filter.isNotBlank() && songs.isEmpty() && lists.isEmpty() && privateLists.isEmpty() && webLists.isEmpty()) Text("没有匹配结果。",color=lx.textSecondary)
                            }
                            itemsIndexed(songs,key={ i,t -> t.id+"-"+i }) { i,t ->
                                TrackListItem(t,state.currentTrack?.id==t.id,state.isPlaying,
                                    onClick={session.playRows(songs,i,collectionOrigin("本地音乐"));player=true},onMoreClick={trackMenu=null to t})
                            }
                        }
                    }
                }
            }
          }
          val prepBanner=karaokePrep
          val prepManager=karaokePrepManager
          if(prepManager!=null && !karaokeScreenOpen && !expanded && prepBanner!=null) {
              val openPrepKaraoke={
                  if (requireKaraokeConfigured()) {
                      session.pauseIfPlaying()
                      onOpenKaraoke?.invoke(prepBanner.track)
                  }
              }
              Surface(
                  modifier=Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),
                  shape=RoundedCornerShape(50),
                  color=lx.accentSoft,
                  border=BorderStroke(1.dp,lx.accent.copy(alpha=0.22f)),
                  tonalElevation=0.dp,
              ) {
                  Row(
                      modifier=Modifier.clickable(onClick=openPrepKaraoke).padding(horizontal=14.dp,vertical=8.dp),
                      verticalAlignment=Alignment.CenterVertically,
                      horizontalArrangement=Arrangement.spacedBy(10.dp),
                  ) {
                      if(!prepBanner.isReady) {
                          CircularProgressIndicator(
                              progress={prepBanner.progress.coerceIn(0f,1f)},
                              modifier=Modifier.size(16.dp),
                              color=lx.accent,
                              trackColor=lx.accent.copy(alpha=0.2f),
                              strokeWidth=2.dp,
                          )
                          Text(
                              text=if(prepBanner.error!=null) "《${prepBanner.track.title}》K 歌伴奏准备失败 · 查看"
                                  else "《${prepBanner.track.title}》K 歌伴奏 ${(prepBanner.progress.coerceIn(0f,1f)*100).roundToInt()}%",
                              style=MaterialTheme.typography.labelMedium,
                              color=lx.textPrimary,
                              maxLines=1,
                              overflow=TextOverflow.Ellipsis,
                              modifier=Modifier.weight(1f),
                          )
                          IconButton(onClick={prepManager.cancel()},modifier=Modifier.size(28.dp)) {
                              Icon(Icons.Rounded.Close,"取消 K 歌伴奏准备",tint=lx.textSecondary,modifier=Modifier.size(16.dp))
                          }
                      } else {
                          Icon(Icons.Rounded.Mic,null,tint=lx.accent,modifier=Modifier.size(16.dp))
                          Text(
                              text="《${prepBanner.track.title}》伴奏已就绪 · 去K歌",
                              style=MaterialTheme.typography.labelMedium,
                              color=lx.textPrimary,
                              maxLines=1,
                              overflow=TextOverflow.Ellipsis,
                              modifier=Modifier.weight(1f),
                          )
                          IconButton(onClick={prepManager.dismissBanner()},modifier=Modifier.size(28.dp)) {
                              Icon(Icons.Rounded.Close,"关闭伴奏提示",tint=lx.textSecondary,modifier=Modifier.size(16.dp))
                          }
                      }
                  }
              }
          }
          if(!expanded && state.currentTrack!=null) FloatingMiniPlayer(state,session.progress,
              onExpand={player=true},onTogglePlayPause={session.toggle()},onNext={session.move(true)},
              onPrevious={session.move(false)},onOpenQueue={queue=true},
              onSeek={session.seek(it)},
              volume=profile.gain,
              onVolumeChange={session.volume(it)},
              isFavorite=state.currentTrack?.id in favorites || state.currentTrack?.id in loved,
              onToggleFavorite={
                  state.currentTrack?.let { track ->
                      if(privateTrack(track) || track.source==MusicSource.SODA) session.toggleLocalFavorite(track.id)
                      else if(syncHost!=null) syncEdit { syncHost.ledger.setFavorite(track,track.id !in loved) }
                  }
              },
              onCycleRepeat={session.repeat()},
              queueCount=state.queue.size)
          }
          }
          if(expanded) {
              SharedMobilePlayer(state,session.progress,
                  isFavorite=state.currentTrack?.id in favorites || state.currentTrack?.id in loved,
                  preferredQuality=preference,animatedBackground=profile.animatedCover,
                  showingTranslation=profile.showLyricTranslation,
                  readySources=if(state.currentTrack?.source==MusicSource.HTTPS)emptyList() else playerSources,
                  onSource={session.trySource(it)},
                  onSwap={session.trySource(null)},
                  onArtist={name->selectDestination(DesktopDestination.Search);searchSeed=name
                      mobileSearchRequest=PendingSearchRequest(++searchRequestId,name)
                  },
                  onAlbum={track->openAlbumDetail(track)},
                  downloadRecord=downloadRows.firstOrNull { it.trackId==state.currentTrack?.id },
                  onCollapse={ player=false },
                  onToggle={ session.toggle() },
                  onNext={ session.move(true) },onPrevious={ session.move(false) },
                  onSeek={ session.seek(it) },onRepeat={ session.repeat() },
                  onFavorite={
                      state.currentTrack?.let { track ->
                          if (privateTrack(track) || track.source==MusicSource.SODA) session.toggleLocalFavorite(track.id)
                          else if (syncHost!=null) syncEdit { syncHost.ledger.setFavorite(track,track.id !in loved) }
                      }
                  },onQueue={ queue=true },onSleep={ session.sleep(it) },
                  onAddToPlaylist={ state.currentTrack?.let { track ->
                      choosePlaylist=track
                  } },
                  onDownload={ download(state.currentTrack) },
                  onOpenKaraoke=onOpenKaraoke?.let { open -> { state.currentTrack?.let { track ->
                      session.pauseIfPlaying()
                      open(track)
                  } } },
                  onQuality={ if(state.currentTrack?.let(::privateTrack)==true) alert="本机或网络歌单使用原始音质。" else session.selectQuality(it) })
          }
            if(showNetworkImport)DesktopNetworkPlaylistDialog(session,{showNetworkImport=false}) {id,created->
                showNetworkImport=false
                networkListId=id
                if(!created)alert="此网络歌单已经在音乐库内。"
            }
            removeNetworkList?.let { wanted -> AlertDialog(onDismissRequest={removeNetworkList=null},
                title={Text("移除网络歌单？")},
                text={Text("只移除本机歌单，不会删除网站音频或改动同步资料。")},
                confirmButton={TextButton({
                    removeNetworkList=null
                    pending.launch {
                        runCatching{session.removeNetworkPlaylist(wanted.id)}.onSuccess{networkListId=null}
                            .onFailure{alert=it.message?:"没有移除网络歌单。"}
                    }
                }){Text("移除")}},dismissButton={TextButton({removeNetworkList=null}){Text("取消")}})
            }
            if(shareVisible) SimpleTextInputDialog(
                title="导入外部歌单",
                placeholder="粘贴网易云、QQ 音乐或酷我歌单链接与分享文案",
                supportingText="直接导入网易云、QQ 音乐和酷我公开歌单，不需要账号。仅网易云和 QQ 音乐支持官方短链。",
                confirmLabel="立即导入",
                singleLine=false,
                onDismiss={shareVisible=false},
                onConfirm={raw->
                    shareVisible=false
                    if(!mobileSaving) {
                        mobileSaving=true
                        pending.launch {
                            val result=suspendRunCatching {
                                persistMobilePlaylist(readMobileSharedPlaylist(raw,mobileCatalogue))
                            }
                            mobileSaving=false
                            result.onSuccess {created->
                                if(created==null) alert="这份歌单已经导入。"
                                else {
                                    selectDestination(DesktopDestination.Library)
                                    requestedList=created
                                }
                            }.onFailure {alert=it.message?:"导入失败，现有歌单未修改。"}
                        }
                    }
                })
            m3uProposal?.let { proposal -> AlertDialog(
                onDismissRequest={m3uProposal=null},title={Text("导入本地歌单")},
                text={DesktopLocalPlaylistSummary(proposal)},confirmButton={TextButton({
                    m3uProposal=null;m3uBusy=true
                    pending.launch {
                        val outcome=runCatching {session.saveLocalPlaylist(proposal)}
                        m3uBusy=false
                        outcome.onSuccess {
                            localListId=proposal.playlist.id
                            if(!it)alert="这个本地歌单已经在库中，没有重复导入。"
                        }.onFailure {alert=it.message ?: "没有导入本地歌单。"}
                    }
                }){Text("导入到本机")}},dismissButton={TextButton({m3uProposal=null}){Text("取消")}})
            }
            removeLocalList?.let { wanted -> AlertDialog(
                onDismissRequest={removeLocalList=null},title={Text("移除本地歌单？")},
                text={Text("只移除应用里的歌单名称和顺序。不删除音频、M3U 文件、音乐库曲目或同步歌单。")},
                confirmButton={TextButton({
                    removeLocalList=null
                    pending.launch {
                        runCatching {session.removeLocalPlaylist(wanted.id)}
                            .onSuccess {localListId=null}
                            .onFailure {alert="没有移除本地歌单。"}
                    }
                }){Text("移除")}},dismissButton={TextButton({removeLocalList=null}){Text("取消")}})
            }
            trackMenu?.let { (list,track) -> TrackActionSheet(track,track.id in favorites || track.id in loved,
                onDismiss={trackMenu=null},onPlayNext={session.enqueue(track,true)},onAddToQueue={session.enqueue(track,false)},
                onToggleFavorite={
                    if(privateTrack(track) || track.source==MusicSource.SODA)session.toggleLocalFavorite(track.id)
                    else if(syncHost!=null)syncEdit { syncHost.ledger.setFavorite(track,track.id !in loved) }
                },
                onAddToPlaylist={choosePlaylist=track},
                onDownload={download(track)},
                onRemoveFromPlaylist=if(list!=null) { {removeSong=list to track} } else null,
                onMoveWithinPlaylist=if(list!=null && filter.isBlank()) {
                    { direction -> moveWithinPlaylist(list,track,direction) }
                } else null,
                onPrepareKaraoke=karaokePrepManager?.let { manager ->
                    {
                        if (requireKaraokeConfigured()) {
                            manager.startOrReuse(track) { session.resolveAudioPathForKaraoke(track) }
                            showMusicNotice("已在后台准备《${track.title}》K 歌伴奏")
                        }
                    }
                },
                isInKaraokePlaylist=karaokePlaylist.any { it.songKey==karaokeSongKey(track.title,track.artist) },
                onToggleKaraokePlaylist=karaokePrepManager?.let { manager ->
                    {
                        val songKey=karaokeSongKey(track.title,track.artist)
                        if(karaokePlaylist.any { it.songKey==songKey }) {
                            manager.removeFromKaraokePlaylist(songKey)
                            showMusicNotice("已从卡拉OK歌单移除《${track.title}》")
                        } else if (requireKaraokeConfigured()) {
                            manager.addToKaraokePlaylist(track) { session.resolveAudioPathForKaraoke(it) }
                            showMusicNotice("已加入卡拉OK歌单，正在后台排队解析…")
                        }
                    }
                },
                onStartBatchSelect=if(!track.isLocal && track.source!=MusicSource.HTTPS && collection!="本地音乐") {
                    { batchSelectSeedTrackId=track.id }
                } else null)
            }
            pendingDownloadTracks?.let { targets ->
                val dialogTitle = if (targets.size == 1) "选择下载音质 · ${targets.first().title}" else "批量下载 ${targets.size} 首歌曲"
                DownloadQualityDialog(
                    title = dialogTitle,
                    defaultQuality = preference,
                    onDismiss = { pendingDownloadTracks = null },
                    onConfirm = { chosenQuality ->
                        pendingDownloadTracks = null
                        executeDownloadWithQuality(targets, chosenQuality)
                    }
                )
            }
            choosePlaylist?.let {track->
                val targets=userLists.filter{it.id!="love"}
                AddToPlaylistSheet(track,targets.map{
                    PlaylistSheetEntry(it.id,it.title,it.tracks.firstOrNull()?.coverUrl,null,it.tracks.size,it.detached)
                },targets.filter{list->list.tracks.any{it.id==track.id}}.mapTo(hashSetOf(),DesktopPlaylistView::id),
                    forceDarkStatusBar=expanded,onDismiss={choosePlaylist=null},
                    onSelectPlaylist={addToNamedPlaylist(it.id,track)},onCreateNewPlaylist={newPlaylistWithTrack(it,track)})
            }
            removeSong?.let { (id,track) ->
                val localOnly=userLists.firstOrNull{it.id==id}?.isPrivate(track.id)==true
                AlertDialog(onDismissRequest={removeSong=null},title={Text("从歌单移除？")},
                text={Text(if(localOnly)"只从本机歌单移除「${track.title}」，不会删除音频文件。"
                    else "「${track.title}」会从此歌单和已同步设备移除，不会删除音频文件。")},
                confirmButton={TextButton({
                    removeSong=null
                    syncEdit {playlistEditor().remove(id,track.id)}
                }){Text("移除")}},dismissButton={TextButton({removeSong=null}){Text("取消")}})
            }
            naming?.let { id -> AlertDialog(
                onDismissRequest={naming=null},title={Text(if(id=="new") "新建歌单" else "编辑歌单")},
                text={Column {
                    OutlinedTextField(titleInput,{titleInput=it},singleLine=true,label={Text("歌单名")})
                    if(id!="new" && syncHost!=null) {
                        val order=cloud.lists.drop(2).map { it.id }
                        val index=order.indexOf(id)
                        Row {
                            TextButton({syncEdit { syncHost.ledger.shiftList(id,-1) }},
                                enabled=index>0){Text("上移歌单")}
                            TextButton({syncEdit { syncHost.ledger.shiftList(id,1) }},
                                enabled=index>=0 && index<order.lastIndex){Text("下移歌单")}
                        }
                    }
                }},
                confirmButton={TextButton({
                    val edited=titleInput
                    naming=null
                    if(syncHost!=null && edited.isNotBlank()) syncEdit {
                        if(id=="new")requestedList=playlistEditor().create(edited).id
                        else playlistEditor().rename(id,edited)
                    }
                }){Text("保存")}},dismissButton={TextButton({naming=null}){Text("取消")}})
            }
            if(clearRecentAsk) AlertDialog(
                onDismissRequest={clearRecentAsk=false},title={Text("清空播放历史？")},
                text={Text("只清除本机播放记录，不会删除歌单、下载或音频，也不会中断当前播放。")},
                confirmButton={TextButton({clearRecentAsk=false;session.clearRecentPlayback()}){Text("清空")}},
                dismissButton={TextButton({clearRecentAsk=false}){Text("取消")}}
            )
            deleteAsk?.let { id -> AlertDialog(
                onDismissRequest={deleteAsk=null},title={Text("删除歌单？")},
                text={Text(if(userLists.firstOrNull{it.id==id}?.detached==true)"只移除本机歌单，不会删除音频文件。"
                    else "删除会同步给其他设备。不会删除你电脑上的音频文件。")},
                confirmButton={TextButton({
                    deleteAsk=null
                    syncEdit {
                        playlistEditor().delete(id)
                        requestedList=null
                    }
                }){Text("删除")}},dismissButton={TextButton({deleteAsk=null}){Text("取消")}})
            }
            backupPreview?.let { proposal -> AlertDialog(
                onDismissRequest={backupPreview=null},title={Text("导入洛雪歌单")},
                text={DesktopBackupSummary(proposal)},
                confirmButton={TextButton({
                    backupPreview=null
                    if(syncHost!=null) {
                        backupBusy=true
                        pending.launch {
                            val result=withContext(Dispatchers.IO) { runCatching { syncHost.ledger.importBackup(proposal) } }
                            backupBusy=false
                            result.onSuccess {
                                requestedList=it.created.firstOrNull()
                                filter=""
                                alert=if(it.created.isEmpty()) "这些歌单已在库中，没有重复导入。"
                                    else "已创建 ${it.created.size} 个歌单。已存在的 ${it.alreadyPresent} 个歌单未重复导入。"
                            }.onFailure {
                                alert=if(it is com.lxpure.music.core.sync.LxSyncException) it.message
                                    else "没有保存歌单备份；现有歌单未修改。"
                            }
                        }
                    }
                }){Text("建立副本")}},dismissButton={TextButton({backupPreview=null}){Text("取消")}})
            }
            (availableRelease ?: pendingRelease)?.let { update ->
                DesktopUpdateDialog(
                    result=update,
                    onDismiss={availableRelease=null;pendingRelease=null},
                    onOpenPage={page->pending.launch {
                        if(!withContext(Dispatchers.IO){runCatching{
                            val desktop=java.awt.Desktop.getDesktop()
                            desktop.browse(page)
                        }.isSuccess}) alert="无法打开浏览器。请在 GitHub 项目的 Releases 查看。"
                    }},
                    onAlert={alert=it}
                )
            }
            if(showKeys && shortcuts!=null && keyPrefs!=null) DesktopHotkeyDialog(shortcuts,keyPrefs) { showKeys=false }
            if(queue) QueueBottomSheet(state=state,onDismiss={queue=false},onSelectIndex={session.select(it)},
                onRemoveIndex={session.remove(it)},onClearQueue={session.clear()},onCycleRepeat={session.repeat()},onOpenQueueSource=::openQueueSource)
            if (showKaraokeConfigDialog) AlertDialog(
                onDismissRequest = { showKaraokeConfigDialog = false },
                title = { Text("尚未配置 K 歌服务") },
                text = { Text("请先在「设置 → K 歌服务」填写服务地址与访问令牌，或开启「本机电脑 AI 算力」，配置完成后即可使用 K 歌功能。") },
                confirmButton = {
                    TextButton({
                        showKaraokeConfigDialog = false
                        player = false
                        selectDestination(DesktopDestination.Settings)
                    }) { Text("去设置") }
                },
                dismissButton = {
                    TextButton({ showKaraokeConfigDialog = false }) { Text("暂不") }
                }
            )
            alert?.let {warning->AlertDialog(
                onDismissRequest={alert=null},text={Text(warning)},confirmButton={TextButton({alert=null}){Text("知道了")}})}
            SnackbarHost(snackbar,Modifier.align(Alignment.BottomCenter).widthIn(max=560.dp).padding(12.dp)) {
                DesktopGlassSnackbar(it)
            }
          }
        }
    }
}

// Android v1.1.19's music feedback, constrained to the desktop content width.
@Composable
private fun DesktopGlassSnackbar(data: SnackbarData) {
    val lxColors = LocalLxColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (lxColors.isDark) Color(0xF01C202E) else Color(0xF21E293B),
        border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.12f)),
        shadowElevation = 10.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = data.visuals.message,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = Color(0xFFF8FAFC),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            data.visuals.actionLabel?.let { action ->
                TextButton(onClick = { data.performAction() }) {
                    Text(
                        text = action,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = Color(0xFF38BDF8)
                    )
                }
            }
        }
    }
}
