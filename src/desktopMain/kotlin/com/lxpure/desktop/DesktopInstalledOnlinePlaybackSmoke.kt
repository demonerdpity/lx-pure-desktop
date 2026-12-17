package com.lxpure.desktop

import com.lxpure.music.core.catalog.QqCatalogAction
import com.lxpure.music.core.catalog.QqPersonalCatalog
import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.core.sync.LxBackupList
import com.lxpure.music.core.sync.LxBackupPreview
import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.DesktopSourceHealth
import com.lxpure.music.core.userapi.DesktopScriptLinkImport
import com.lxpure.music.core.userapi.DesktopSourceLibrary
import com.lxpure.music.core.userapi.StoredSource
import com.lxpure.music.domain.model.MusicSource
import com.sun.jna.Platform
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.system.exitProcess

/** Installed binary proof: real HTTPS media, line-time lyrics and source switch, never a user account. */
internal fun verifyInstalledOnlinePlayback(fixture:String,stamp:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    val expected="https://raw.githubusercontent.com/demonerdpity/lx-pure-desktop/"+System.getenv("GITHUB_SHA")+"/tools/fixtures/public-online/"
    require(fixture==expected && fixture.contains(Regex("/[a-f0-9]{40}/")))
    val host=URI(fixture).host
    val root=Files.createTempDirectory("lx-installed-online-proof")
    var stage="loading network playlist"
    fun phase(name:String) {stage=name;Files.writeString(stamp,"TEST "+name)}
    val success=try {
        val staging=Files.createDirectory(root.resolve("temporary-audio"))
        val store=DesktopPlaybackStore(root.resolve("playback"))
        val lookup=DesktopOnlineLyrics {reply->
            check(reply.queryParameter("track_name")=="Synthetic authorized catalogue")
            check(reply.queryParameter("artist_name")=="LX Synthetic")
            DesktopOnlineLyrics.Reply(200,"""{"trackName":"Synthetic authorized catalogue","artistName":"LX Synthetic",
                "duration":8,"syncedLyrics":"[00:00.10]Local authorized catalogue lyric"}""")
        }
        val seen=CopyOnWriteArrayList<String>()
        fun source(name:String,path:String)=DesktopScript(name,"""
            /** @name $name */
            lx.on(lx.EVENT_NAMES.request, function(req) {
              if(req.action!=="musicUrl" || req.source!=="tx" || req.info.musicInfo.songmid!=="fixture001") {
                throw new Error("Wrong synthetic catalogue ID");
              }
              return new Promise(function(resolve,reject) {
                lx.request('${fixture}synth.lrc',{method:'get',timeout:8000},function(err, reply, body) {
                  if(err || reply.statusCode!==200 || !String(body).includes('LX synthetic HTTPS lyric')) {
                    reject(new Error('No authorized metadata response'));
                  } else {
                    resolve('$fixture$path');
                  }
                });
              });
            });
            lx.send(lx.EVENT_NAMES.inited,{sources:{tx:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
        """.trimIndent(),setOf(host))
        val scripts=listOf(source("CI only: unplayable first source","unavailable-fixture-no-asset.flac"),
            source("CI only: authorized HTTPS fallback","synth.flac"))
        DesktopSession(silent=true,store=store,lyricLookup=lookup,scripts={scripts},
            range={candidate->seen.add(candidate.source.name);DesktopSourceHttp.range(candidate)},
            stage={candidate->DesktopSourceHttp.stage(candidate,staging)},
            networkStage={uri->DesktopSourceHttp.stageApprovedAudio(uri,setOf(host),staging)},
            deleteStaged={Files.deleteIfExists(it)}).use { session->
            runBlocking {
                phase("downloading the user-facing HTTPS M3U and importing an encrypted local copy")
                val proposal=previewNetworkPlaylist(fixture+"synth.m3u8")
                check(proposal.playlist.rows.size==1)
                check(session.saveNetworkPlaylist(proposal,lyrics=true))
                check(!session.saveNetworkPlaylist(proposal,lyrics=true))
                val persisted=store.load().networkPlaylists.single()
                val results=DesktopCatalogueSearch.query("Authorized HTTPS Fixture",MusicSource.HTTPS,persisted.tracks().asSequence())
                check(results.size==1 && toLxTrack(results.single())==null)

                phase("playing authorized HTTPS FLAC and matching its real same-origin LRC")
                session.playRows(results,0).join()
                withTimeout(6000) {
                    while(session.progress.value.positionMs<280 || session.state.value.lyrics.lines.isEmpty())delay(45)
                }
                check(session.state.value.isPlaying && session.state.value.activeProviderName=="网络歌单")
                check(session.state.value.lyrics.lines.first().text=="LX synthetic HTTPS lyric")
                session.seek(1600).join()
                withTimeout(3000) {while(session.progress.value.positionMs<1520)delay(45)}
                session.toggle().join()
                check(!session.state.value.isPlaying)

                phase("searching a fake authorized catalogue, previewing and importing through the real playlist ledger")
                val catalogue=QqPersonalCatalog {action,_ ->
                    Json.parseToJsonElement(when(action) {
                        QqCatalogAction.Search -> """{"playlists":[{"dissId":15,"dissName":"Synthetic test library","creatorName":"LX Synthetic"}]}"""
                        QqCatalogAction.PlaylistDetail -> """{"dissId":15,"dissName":"Synthetic test library","trackList":[
                            {"songMid":"fixture001","songName":"Synthetic authorized catalogue","singerName":"LX Synthetic"}]}"""
                        else->error("No external account request")
                    }).jsonObject
                }
                val match=catalogue.playlists("Synthetic test library").items.single()
                val tracks=catalogue.sharedPlaylist(match.id.toString()).songs.map{it.track}
                val ledger=DesktopLxLedger(root.resolve("playlists"))
                val selected=LxBackupPreview(listOf(LxBackupList("ci-qq-15",match.name,tracks.map{requireNotNull(toLxTrack(it))})),0)
                val imported=ledger.importBackup(selected)
                check(ledger.importBackup(selected).created.isEmpty())
                val ready=ledger.view.value.lists.single{it.id==imported.created.single()}.importableTracks()

                phase("direct public script link import without executing downloaded text")
                val sourceLibrary=DesktopSourceLibrary(root.resolve("synthetic-source-library"))
                val scriptProposal=DesktopScriptLinkImport(sourceLibrary).prepare(fixture+"source-fixture.js")
                check(scriptProposal.entries.single().name=="CI synthetic source metadata")
                check(sourceLibrary.import(scriptProposal.entries,emptySet(),false,scriptProposal.address)==1)
                check(!sourceLibrary.sources.value.single().enabled && sourceLibrary.active().isEmpty())

                phase("loading the real HTTPS album artwork as a sized WebP through the app's cover cache")
                val cover=com.lxpure.music.ui.components.DesktopArtworkCache(setOf(host),setOf(host))
                val artwork=requireNotNull(cover.image(fixture+"synth-cover.webp",true))
                check(artwork.width==144 && artwork.height in 60..80 && cover.estimatedCacheBytes()>0)

                phase("mobile source test using an explicitly approved synthetic audio endpoint")
                val tested=scripts.last()
                val health=DesktopSourceHealth(find={platform,_->
                    if(platform==MusicSource.TX)ready.single() else null
                }).test(StoredSource(tested.name,tested.code,tested.hosts,true))
                check(health.latencyMs!=null && health.warning==null)

                phase("selecting the imported track and automatically switching onto the authorized HTTPS source")
                session.setOnlineLyrics(true).join()
                session.playRows(ready,0).join()
                withTimeout(6500) {
                    while(session.progress.value.positionMs<340 || session.state.value.lyrics.lines.isEmpty())delay(45)
                }
                check(session.state.value.isPlaying && session.state.value.activeProviderName==scripts[1].name)
                check(seen.toList()==scripts.map(DesktopScript::name))
                check(session.state.value.lyrics.lines.single().text=="Local authorized catalogue lyric")
                check(store.load().networkPlaylists.size==1)
            }
        }
        Files.writeString(stamp,"PASS installed $DESKTOP_PREVIEW_VERSION real HTTPS M3U import, FLAC play/seek, same-host timed LRC, synthetic catalogue-to-playlist and automatic source failover, direct HTTPS source import, and authorized source test; no third-party account")
        true
    } catch(error:Exception) {
        Files.writeString(stamp,"FAIL installed online flow at "+stage+": "+(error.message?:error::class.simpleName))
        false
    } finally {root.toFile().deleteRecursively()}
    if(!success)exitProcess(76)
}
