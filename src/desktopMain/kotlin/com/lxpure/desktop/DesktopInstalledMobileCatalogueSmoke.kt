package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.MobilePublicCatalogue
import com.lxpure.music.core.musicsdk.MobilePublicTransport
import com.lxpure.music.core.musicsdk.PublicReadObservation
import com.lxpure.music.core.catalog.MobileShareResolver
import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.sun.jna.Platform
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

internal fun verifyMobileShareTransport(stamp:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    val fixtures=listOf(
        Triple("NetEase",MusicSource.WY,"http://163cn.tv/i5SAG4"),
        Triple("QQ",MusicSource.TX,"https://c6.y.qq.com/base/fcgi-bin/u?__=9tLR5DUC9Yus")
    )
    var active="startup"
    try {
        runBlocking {
            val mobileResolver=MobileShareResolver()
            for((name,site,url) in fixtures) {
                active=name
                Files.writeString(stamp,"TEST official $name short-link")
                val result=mobileResolver.resolve(url)
                    ?:error("First-party response did not contain a recognized public playlist.")
                check(result.site==site && result.remoteId!=null)
            }
        }
        Files.writeString(stamp,"PASS real Windows application transport resolved both official mobile short-links")
    } catch(error:Exception) {
        val message=error.message.orEmpty().filterNot(Char::isISOControl).take(150)
        Files.writeString(stamp,"FAIL official $active short-link: $message")
        exitProcess(69)
    }
}

/** Run the same public provider, direct share import and private save paths as the installed UI. */
internal fun verifyInstalledMobileCatalogue(stamp:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    val temp=Files.createTempDirectory("lx-public-mobile-proof")
    fun phase(text:String){Files.writeString(stamp,"TEST $text")}
    val verified=try {
        val provider=MobilePublicCatalogue()
        runBlocking {
            withTimeout(125_000) {
                phase("ordinary NetEase catalogue search")
                val search=provider.searchSinglePlatform(MusicSource.WY,"晴天",1,5)
                check(search.isNotEmpty() && search.all {it.source==MusicSource.WY && it.songmid.isNotBlank()})
                phase("ordinary QQ search and original Android grouping")
                val qqSearch=provider.searchSinglePlatform(MusicSource.TX,"晴天",1,5)
                check(qqSearch.isNotEmpty() && qqSearch.all {it.source==MusicSource.TX && it.songmid.isNotBlank()})
                phase("ordinary NetEase and QQ discovery rows")
                check(provider.getHotPlaylists(MusicSource.WY).isNotEmpty())
                check(provider.getHotPlaylists(MusicSource.TX).isNotEmpty())
                phase("official NetEase mobile short-link 302")
                val resolver=MobileShareResolver()
                check(resolver.resolve("http://163cn.tv/i5SAG4")?.site==MusicSource.WY)
                phase("official QQ mobile short-link 302")
                check(resolver.resolve("https://c6.y.qq.com/base/fcgi-bin/u?__=9tLR5DUC9Yus")?.site==MusicSource.TX)
                phase("direct public NetEase share -> read -> dedicated isolated ledger")
                val ledger=DesktopLxLedger(temp.resolve("sync"))
                val share=readMobileSharedPlaylist("https://music.163.com/#/playlist?id=3778678",provider)
                check(share.tracks.isNotEmpty() && share.tracks.all {it.source==MusicSource.WY})
                val target=saveMobileSharedPlaylist(ledger,share)
                check(target!=null && ledger.view.value.lists.any {it.id==target && it.tracks.isNotEmpty()})
                check(saveMobileSharedPlaylist(ledger,share)==null)
                phase("real public QQ chart with original Android decoder")
                val qq=provider.getLeaderboardDetail(provider.getLeaderboards(MusicSource.TX).first())
                check(qq.tracks.isNotEmpty() && qq.tracks.all {it.source==MusicSource.TX})
                phase("Qishui mobile fallback playlists and public chart")
                check(provider.getHotPlaylists(MusicSource.SODA).isNotEmpty())
                val soda=provider.getLeaderboardDetail(provider.getLeaderboards(MusicSource.SODA).first())
                check(soda.tracks.isNotEmpty() && soda.tracks.all{it.source==MusicSource.SODA})
                phase("Qishui private save -> encrypted profile, not the sync ledger")
                val store=DesktopPlaybackStore(temp.resolve("playback"))
                DesktopSession(silent=true,store=store).use {
                    checkNotNull(it.savePrivateCataloguePlaylist(soda,true))
                    check(store.load().localPlaylists.single().publicTracks.map {track->track.id}==soda.tracks.map {track->track.id})
                }
                check(ledger.view.value.lists.none{it.id.startsWith("soda_")})
                phase("ordinary Kuwo Android recommendations, chart and true timed lyric")
                val kuPlaylists=provider.getHotPlaylists(MusicSource.KW)
                check(kuPlaylists.isNotEmpty() && kuPlaylists.all{it.source==MusicSource.KW})
                val kuChart=provider.getLeaderboardDetail(provider.getLeaderboards(MusicSource.KW).first())
                check(kuChart.tracks.isNotEmpty() && kuChart.tracks.all{it.source==MusicSource.KW && it.id=="kw_"+it.songmid})
                val kuTrack=Track("kw_672520743","公开歌词样本","公共资料",source=MusicSource.KW,songmid="672520743")
                check(provider.getDirectLyrics(kuTrack).lines.any{it.timeMs>0})
                val kuSaved=saveMobileSharedPlaylist(ledger,kuChart,true)
                check(kuSaved!=null && ledger.view.value.lists.any{it.id==kuSaved})
                phase("original NetEase lyric fallback: timed original")
                val publicTrack=search.first().copy(songmid="186016")
                val lyric=provider.getDirectLyrics(publicTrack)
                check(lyric.lines.isNotEmpty() && lyric.lines.any{it.timeMs>0})
                phase("public Kugou original two-step timed lyrics")
                val kg=Track("kg_public_fixture","山海","草东没有派对",source=MusicSource.KG,
                    songmid="public-fixture",durationMs=307_000,hash="B3E4E064AEE32AE468DC2C5036C112C6")
                val kgLyric=provider.fetchLyrics(kg)
                check(kgLyric.lines.any{it.timeMs>0})

            }
        }
        Files.writeString(stamp,"PASS installed $DESKTOP_PREVIEW_VERSION anonymous public search, discovery, direct share import, official short links, original lyrics and isolated private catalogue including real Kuwo recommendations, chart and lyrics")
        true
    } catch(error:Exception) {
        // Do not include lyrics, remote user names, track data or response URLs in CI evidence.
        val safePhase=runCatching{Files.readString(stamp)}.getOrDefault("TEST unknown")
        Files.writeString(stamp,"FAIL $safePhase ${error.javaClass.simpleName}")
        false
    } finally {temp.toFile().deleteRecursively()}
    exitProcess(if(verified)0 else 1)
}

/** One ordinary first-party request through the actual application, with no retry or sensitive output. */
internal fun observePublicQqSearch(stamp:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    val latest=java.util.concurrent.atomic.AtomicReference<PublicReadObservation>()
    val started=System.nanoTime()
    val provider=MobilePublicCatalogue(MobilePublicTransport().apply {readObserver={latest.set(it)}})
    val result=runCatching {runBlocking {provider.searchSinglePlatform(MusicSource.TX,"晴天",1,5)}}
    val tracks=result.getOrNull().orEmpty()
    val correct=tracks.isNotEmpty() && tracks.all {it.source==MusicSource.TX && it.songmid.isNotBlank()}
    val last=latest.get()
    val seconds=(System.nanoTime()-started)/1_000_000
    val outcome=if(correct)"PASS" else "NOT_VERIFIED"
    Files.writeString(stamp,"$outcome QQ route=${last?.result ?: "not-observed"} http=${last?.httpStatus ?: "none"} validRows=${if(correct)tracks.size else 0} elapsedMs=$seconds")
    if(!correct)exitProcess(69)
}
