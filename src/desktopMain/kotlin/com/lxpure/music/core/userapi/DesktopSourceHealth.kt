package com.lxpure.music.core.userapi

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class SourceHealth(val supported:Map<String,List<String>>,val latencyMs:Long?=null,val warning:String?=null)

/** Mobile's health-test search order and sample titles. Invoked only from the explicit test button. */
internal class DesktopSourceHealth(
    private val find: suspend (MusicSource,String)->Track?,
    private val runtime:DesktopScriptRuntime=DesktopScriptRuntime(DesktopSourceHttp),
    private val accepts:suspend (ScriptCandidate)->Boolean=DesktopSourceHttp::probeAudioCandidate
) {
    suspend fun test(entry:StoredSource):SourceHealth=withContext(Dispatchers.IO) {
        require(entry.enabled && entry.hosts.isNotEmpty()) {"请先启用并授权这个音源。"}
        val source=entry.script
        val supported=runtime.use(source){supported()}
        require(supported.isNotEmpty()){ "音源未声明可用音乐平台。" }
        var tested=false
        val failures=linkedSetOf<DesktopSourceFailure>()
        val match=withTimeoutOrNull(15_000L) {
            for(platform in listOf(MusicSource.KW,MusicSource.KG,MusicSource.TX,MusicSource.WY)) {
                if(platform.code !in supported)continue
                val track=listOf("海阔天空","起风了","晴天").firstNotNullOfOrNull{query->
                    try{find(platform,query)}catch(cancel:CancellationException){throw cancel}catch(_:Exception){null}
                }?:continue
                tested=true
                val start=System.nanoTime()
                val address=try{runtime.use(source,{failures.add(it)}){musicUrl(track,AudioQuality.Q128K,6_000L)}}
                    catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){failures.add(DesktopSourceFailure.SCRIPT);null}
                if(address!=null) {
                    if(accepts(ScriptCandidate(source,track,AudioQuality.Q128K,address)))
                        return@withTimeoutOrNull ((System.nanoTime()-start)/1_000_000).coerceAtLeast(1L)
                    failures.add(DesktopSourceFailure.MEDIA)
                }
            }
            null
        }
        if(match!=null)SourceHealth(supported,match)
        else SourceHealth(supported,warning=if(tested)
            "测速未通过："+(DesktopSourceFailure.entries.firstOrNull{it in failures}?.hint
                ?:DesktopSourceFailure.UNSUPPORTED.hint)
            else "测速未完成：没有找到可用于检测的公开曲目。")
    }
}
