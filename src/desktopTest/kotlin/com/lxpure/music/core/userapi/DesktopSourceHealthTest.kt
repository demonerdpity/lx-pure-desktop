package com.lxpure.music.core.userapi

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopSourceHealthTest {
    @Test fun usesOriginalMobileHealthOrderAndRunsAnyEnabledScriptWithoutHostWhitelist()=runBlocking {
        val searches=mutableListOf<Pair<MusicSource,String>>()
        var byteReads=0
        val code="""
            /** @name CI synthetic health source */
            lx.on(lx.EVENT_NAMES.request,function(req) {
              if(req.source!=="wy")throw new Error("Incorrect expected platform");
              return "https://audio.example/fixture.flac";
            });
            lx.send(lx.EVENT_NAMES.inited,{sources:{
                wy:{type:"music",actions:["musicUrl"],qualitys:["128k"]}
            }});
        """.trimIndent()
        val fixture=StoredSource("CI synthetic health source",code,setOf("audio.example"),true)
        val health=DesktopSourceHealth(find={source,term->
            searches+=source to term
            if(term=="海阔天空") Track("wy_391","合成测试","合成",source=source,songmid="391") else null
        },runtime=DesktopScriptRuntime(),accepts={request->
            byteReads++
            assertEquals("https://audio.example/fixture.flac",request.uri.toString())
            assertEquals(AudioQuality.Q128K,request.quality)
            true
        })
        val good=health.test(fixture)
        assertNotNull(good.latencyMs)
        assertNull(good.warning)
        assertEquals(listOf(MusicSource.WY to "海阔天空"),searches)
        assertEquals(1,byteReads)
        assertFailsWith<IllegalArgumentException>{health.test(fixture.copy(enabled=false))}
        val otherHosts=health.test(fixture.copy(hosts=setOf("other.example")))
        assertNull(otherHosts.warning)
        assertNotNull(otherHosts.latencyMs)
        assertEquals(2,byteReads)
        assertEquals(2,searches.size)
        val noHosts=health.test(fixture.copy(hosts=emptySet()))
        assertNull(noHosts.warning)
        assertEquals(3,byteReads)
        assertEquals(3,searches.size)
    }
}
