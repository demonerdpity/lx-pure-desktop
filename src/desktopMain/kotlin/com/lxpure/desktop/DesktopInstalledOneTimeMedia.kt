package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFailure
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.permittedSourceUri
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.sun.jna.Platform
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

internal fun verifyInstalledOneTimeMedia(address:String,proof:Path) {
    require(Platform.isWindows() && System.getenv("GITHUB_ACTIONS")=="true" &&
        System.getenv("RUNNER_ENVIRONMENT")=="github-hosted" && System.getenv("LX_CI_SYNTHETIC")=="1")
    require(address=="https://raw.githubusercontent.com/demonerdpity/lx-pure-desktop/"+
        System.getenv("GITHUB_SHA")+"/tools/fixtures/public-online/synth.flac")
    val scratch=Files.createTempDirectory("lx-test-once-media")
    val reads=AtomicInteger()
    val source=DesktopScript("Authorized test file","""
        /** @name Authorized test file */
        lx.on(lx.EVENT_NAMES.request,function(req){
            if(req.action!=='musicUrl' || req.info.musicInfo.songmid!=='synthetic001') throw Error('Invalid fixture')
            return '$address';
        });
        lx.send(lx.EVENT_NAMES.inited,{sources:{tx:{type:'music',actions:['musicUrl'],qualitys:['flac']}}});
    """.trimIndent(),setOf("metadata.synthetic.example"))
    val track=Track("tx_synthetic001","Synthetic authorized clip","LX Synthetic",source=MusicSource.TX,songmid="synthetic001")
    try {
        check(permittedSourceUri(address,source.hosts)==null)
        val silentDiagnostics=mutableListOf<DesktopSourceFailure>()
        val backgroundAddress=DesktopScriptRuntime().use(source,{silentDiagnostics.add(it)}) {
            musicUrl(track,AudioQuality.FLAC)
        }
        check(backgroundAddress==null && silentDiagnostics==listOf(DesktopSourceFailure.MEDIA_PERMISSION)) {
            "A background lookup may not ask for, authorize, or blame script API for a new playback domain."
        }
        check(!DesktopSourceHttp.verifyOneTimeMediaOrigin(java.net.URI("https://127.0.0.1/a")))
        check(!DesktopSourceHttp.verifyOneTimeMediaOrigin(java.net.URI("https://raw.githubusercontent.com/a?secret=fixture")))
        DesktopSession(silent=true,scripts={listOf(source)},range={candidate->
            reads.incrementAndGet()
            check(candidate.oneTimeAudioHost=="raw.githubusercontent.com" && candidate.source.hosts==setOf("metadata.synthetic.example"))
            DesktopSourceHttp.range(candidate)
        },stage={candidate->
            reads.incrementAndGet();DesktopSourceHttp.stage(candidate,scratch)
        },deleteStaged={Files.deleteIfExists(it)}).use {session->
            runBlocking {
                suspend fun pending():DesktopMediaApproval=withTimeout(12000) {
                    while(session.mediaApproval.value==null)delay(45)
                    requireNotNull(session.mediaApproval.value)
                }
                val first=session.playRows(listOf(track),0)
                val ask=pending()
                check(ask.host=="raw.githubusercontent.com" && reads.get()==0)
                session.answerMediaApproval("not-the-current-request",true)
                delay(200)
                check(!first.isCompleted && reads.get()==0)
                session.answerMediaApproval(ask.id,false)
                withTimeout(10000){first.join()}
                check(reads.get()==0 && !session.state.value.isPlaying && session.notice.value.orEmpty().contains("本次播放授权"))
                val second=session.playRows(listOf(track),0)
                val approved=pending()
                check(approved.id!=ask.id && reads.get()==0)
                session.answerMediaApproval(approved.id,true)
                withTimeout(20000){second.join()}
                withTimeout(6000){while(session.progress.value.positionMs<280)delay(50)}
                check(session.state.value.isPlaying && reads.get()>0)
                val third=session.playRows(listOf(track),0)
                val later=pending()
                check(later.id!=approved.id)
                session.answerMediaApproval(later.id,false)
                withTimeout(10000){third.join()}
                check(!session.state.value.isPlaying)
            }
        }
        Files.writeString(proof,"PASS installed playback: no media before exact consent; rejection and stale approval sent no media; accepted once decoded real authorised FLAC; scripts unchanged and next playback asks again.")
    } catch(e:Throwable) {
        Files.writeString(proof,"FAIL one-time media: "+(e.message?:e::class.simpleName));throw e
    } finally {scratch.toFile().deleteRecursively()}
}
