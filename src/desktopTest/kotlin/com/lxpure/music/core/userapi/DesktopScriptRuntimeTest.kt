package com.lxpure.music.core.userapi

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.*

class DesktopScriptRuntimeTest {
    private val track = Track("wy-fixture", "合成测试曲", "测试乐手", source = MusicSource.WY, songmid = "fixture-0123")
    private val url = "https://audio.synthetic.example/fixture.flac"
    private val hosts = setOf("audio.synthetic.example")
    private fun js(name: String, body: String, qualities: String = "'flac','320k'") = DesktopScript(name, """
        /** @name $name */
        if (lx.currentScriptInfo.name !== '$name') throw Error('metadata order changed');
        lx.on(lx.EVENT_NAMES.request, function(o) {
            if (o.source !== 'wy' || o.action !== 'musicUrl') throw Error('unexpected');
            if (o.info.musicInfo.songmid !== 'fixture-0123') throw Error('song identity changed');
            $body
        });
        lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:'music', actions:['musicUrl'], qualitys:[$qualities]}}});
    """.trimIndent(), hosts)

    @Test fun networkTimeoutAndBadReturnsAreNotReportedAsNoSong() = runBlocking {
        val outcomes=linkedSetOf<DesktopSourceFailure>()
        val requested=mutableListOf<String>()
        val bridge=ScriptRequest { _,address,options ->
            requested.add(address)
            assertTrue(boundedDesktopScriptTimeout(options) in 1..30_000)
            throw java.net.SocketTimeoutException()
        }
        val bad=js("无效返回", "return 'not-a-url';")
        val deniedApi=js("脚本请求超时", """
            return new Promise(function(ok,fail){
                lx.request('https://unapproved.synthetic.example/a',{},function(err){fail(err);});
            });
        """.trimIndent())
        val slow=js("慢请求","""
            return new Promise(function(ok,fail){lx.request('$url',{timeout:8000},function(err){fail(err);});});
        """.trimIndent())
        val fallback=DesktopSourceFallback(DesktopScriptRuntime(bridge))
        assertNull(fallback.firstPlayable(track,AudioQuality.FLAC,listOf(bad,deniedApi,slow),
            onFailure={outcomes.add(it)}) { it })
        assertTrue(DesktopSourceFailure.TIMEOUT in outcomes)
        assertFalse(DesktopSourceFailure.UNSUPPORTED in outcomes)
        assertTrue("https://unapproved.synthetic.example/a" in requested)
    }

    @Test fun arbitraryHttpQueryAndPortSourceRequestsAndMusicUrlsStayAllowed() = runBlocking {
        val requests=mutableListOf<String>()
        val bridge=ScriptRequest { _,address,options ->
            requests.add(address)
            val headers=options["headers"] as? JsonObject
            assertEquals("token-value",(headers?.get("X-Token") as? JsonPrimitive)?.content)
            assertEquals("custom",(headers?.get("User-Agent") as? JsonPrimitive)?.content)
            buildJsonObject {
                put("statusCode",200);put("statusMessage","OK");put("binary",false);put("body","ok")
                put("headers",buildJsonObject {});put("finalUrl",address)
            }
        }
        val script=DesktopScript("任意网络音源","""
            /** @name 任意网络音源 */
            lx.on(lx.EVENT_NAMES.request,function(o) {
                return new Promise(function(ok,fail){
                    lx.request('http://api.synthetic.example:8080/lookup?q=1',
                        {headers:{'X-Token':'token-value','User-Agent':'custom'}},function(err,reply,body){
                        if(err || reply.statusCode!==200 || body!=='ok') fail(new Error('script request failed'));
                        else ok('http://cdn.synthetic.example:9000/audio.flac?sign=abc');
                    });
                });
            });
            lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['flac']}}});
        """.trimIndent(),emptySet())
        val candidate=DesktopSourceFallback(DesktopScriptRuntime(bridge))
            .firstPlayable(track,AudioQuality.FLAC,listOf(script)){it}
        assertNotNull(candidate)
        assertEquals("http://cdn.synthetic.example:9000/audio.flac?sign=abc",candidate.uri.toString())
        assertEquals(listOf("http://api.synthetic.example:8080/lookup?q=1"),requests)
    }

    @Test fun immediateStartupNetworkCannotConsumeTheSongRequestBudget() = runBlocking {
        val boot=js("启动检查夹具","""
            return new Promise(function(ok,fail){
                lx.request('$url?step=song',{},function(err,resp,data){
                    if(err || data!=='green') fail(new Error('blocked song request'));
                    else ok('$url');
                });
            });
        """.trimIndent()).let { source->source.copy(code=source.code+"""
            for(let i=0;i<4;i++) lx.request('$url?step=background'+i,{},function(){});
        """.trimIndent().prependIndent("\n")) }
        val calls=mutableListOf<String>()
        val bridge=ScriptRequest { _,address,_ ->
            calls.add(address)
            buildJsonObject {
                put("statusCode",200);put("statusMessage","OK");put("binary",false);put("body","green")
                put("headers",buildJsonObject {});put("finalUrl",address)
            }
        }
        val result=DesktopSourceFallback(DesktopScriptRuntime(bridge)).firstPlayable(track,AudioQuality.FLAC,listOf(boot)){it}
        assertEquals(url,result?.uri.toString())
        assertEquals(listOf("$url?step=song"),calls)
    }

    @Test fun slowReadySourceIsReusedAcrossSongsAndReinitializesAfterInvalidate() = runBlocking {
        val calls=mutableListOf<String>()
        val threads=linkedSetOf<Long>()
        val source=DesktopScript("慢初始化隔离验证","""
            /** @name 慢初始化隔离验证 */
            const link='$url';
            lx.on(lx.EVENT_NAMES.request, function(o) {
                return new Promise(function(ok,fail){
                    lx.request(link+'?song='+o.info.musicInfo.songmid,{},function(err){
                        if(err)fail(err);else ok(link);
                    });
                });
            });
            setTimeout(function() {
                lx.request(link+'?boot=1',{},function(err){
                    if(!err)lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['flac']}}});
                });
            },1850);
        """.trimIndent(), hosts)
        val bridge=ScriptRequest { _,address,_ ->
            calls.add(address)
            threads.add(Thread.currentThread().id)
            buildJsonObject {
                put("statusCode",200);put("statusMessage","OK");put("binary",false);put("body","ok")
                put("headers",buildJsonObject {});put("finalUrl",address)
            }
        }
        val resolver=DesktopSourceFallback(DesktopScriptRuntime(bridge,reuseReady=true))
        try {
            val started=System.nanoTime()
            assertEquals(url,resolver.firstPlayable(track,AudioQuality.FLAC,listOf(source)){it}?.uri.toString())
            assertTrue((System.nanoTime()-started)/1_000_000L>=1_650L)
            val next=track.copy(id="wy-second",songmid="second-0123")
            assertEquals(url,resolver.firstPlayable(next,AudioQuality.FLAC,listOf(source)){it}?.uri.toString())
            assertEquals(listOf("$url?boot=1","$url?song=fixture-0123","$url?song=second-0123"),calls)
            assertEquals(1,threads.size)
            resolver.invalidateReady()
            assertEquals(url,resolver.firstPlayable(next,AudioQuality.FLAC,listOf(source)){it}?.uri.toString())
            assertEquals(listOf("$url?boot=1","$url?song=fixture-0123","$url?song=second-0123","$url?boot=1","$url?song=second-0123"),calls)
            assertEquals(2,calls.count { it.endsWith("?boot=1") })
        } finally {resolver.closeReady()}
    }

    @Test fun firstScriptErrorFallsBackThroughOriginalPreload() = runBlocking {
        val one = js("一号","throw Error('unavailable');")
        val two = js("二号","return '$url';")
        val candidate = DesktopSourceFallback(DesktopScriptRuntime()).firstPlayable(track,AudioQuality.FLAC,listOf(one,two)) { it }
        assertNotNull(candidate)
        assertEquals(two.id,candidate.source.id)
        assertEquals(AudioQuality.FLAC,candidate.quality)
        assertEquals(url,candidate.uri.toString())
    }

    @Test fun rejectsFailedDecoderAndContinuesWithoutLowerQuality() = runBlocking {
        val one = js("一号","return '$url?from=1';")
        val two = js("二号","return '$url?from=2';")
        val attempted = mutableListOf<String>()
        val candidate = DesktopSourceFallback(DesktopScriptRuntime()).firstPlayable(track,AudioQuality.FLAC,listOf(one,two)) {
            attempted.add(it.source.id)
            it.takeUnless { it.source.id == one.id }
        }
        assertEquals(two.id,candidate?.source?.id)
        assertEquals(AudioQuality.FLAC,candidate?.quality)
        assertEquals(listOf(one.id,two.id),attempted)
    }

    @Test fun manualChoiceTriesItsLowerQualityButNeverBindingFutureSongs() = runBlocking {
        val regular = js("常用","return '$url?preferred=0';","'flac'")
        val manual = js("手选","return '$url?preferred=1';","'320k'")
        val fallback = DesktopSourceFallback(DesktopScriptRuntime())
        val selected = fallback.firstPlayable(track,AudioQuality.FLAC,listOf(regular,manual),preferredSourceId=manual.id){it}
        assertEquals(manual.id,selected?.source?.id)
        assertEquals(AudioQuality.Q320K,selected?.quality)
        val next = fallback.firstPlayable(track,AudioQuality.FLAC,listOf(regular,manual)){it}
        assertEquals(regular.id,next?.source?.id)
        assertEquals(AudioQuality.FLAC,next?.quality)
    }

    @Test fun fallsBackToLowerQualityAndHonorsSourcePriority() = runBlocking {
        val one = js("一号","return '$url';","'320k'")
        val two = js("二号","throw Error('unavailable');","'flac'")
        val candidate = DesktopSourceFallback(DesktopScriptRuntime()).firstPlayable(track,AudioQuality.FLAC24,listOf(one,two)) { it }
        assertEquals(one.id,candidate?.source?.id)
        assertEquals(AudioQuality.Q320K,candidate?.quality)
    }

    @Test fun bridgeTimerAndCryptoAndSandboxIsolation() = runBlocking {
        val mockRequests = mutableListOf<String>()
        val bridge = ScriptRequest { _, requestUrl, _ ->
            mockRequests += requestUrl
            buildJsonObject {
                put("statusCode",200);put("statusMessage","OK");put("binary",false);put("body","fixture")
                put("headers", buildJsonObject {});put("finalUrl",requestUrl)
            }
        }
        val malicious = js("无效地址","return 'file:///not-allowed';")
        val good = js("静态测试", """
            if (typeof require !== 'undefined' || typeof process !== 'undefined') throw Error('unexpected access');
            if (lx.utils.crypto.md5('local-test').length !== 32) throw Error('crypto shim');
            return new Promise(function(resolve,reject) {
                setTimeout(function() {
                    lx.request('$url',{method:'get'},function(e,r,b) { if (e || b !== 'fixture') reject(Error('fixture')); else resolve('$url'); });
                },20);
            });
        """.trimIndent())
        val winner = DesktopSourceFallback(DesktopScriptRuntime(bridge)).firstPlayable(track,AudioQuality.FLAC,listOf(malicious,good)) { it }
        assertEquals(good.id,winner?.source?.id)
        assertEquals(listOf(url),mockRequests)
    }

    @Test fun successDoesNotRunSecondScriptAndLegacyHelpersStillRejectPrivateAddresses() = runBlocking {
        val one = js("一号","return '$url';")
        val two = js("二号","lx.request('$url',{},function(){}); throw Error('should not be asked');")
        var requests=0
        val candidate = DesktopSourceFallback(DesktopScriptRuntime(ScriptRequest { _,_,_ -> requests++; error("not needed") }))
            .firstPlayable(track,AudioQuality.FLAC,listOf(one,two)) { it }
        assertEquals(one.id,candidate?.source?.id)
        assertEquals(0,requests)
        assertNull(permittedSourceUri("https://192.0.2.44/a",setOf("192.0.2.44")))
        assertNull(permittedSourceUri("https://hello:secret@audio.synthetic.example/a",hosts))
        assertNull(permittedSourceUri("http://audio.synthetic.example/a",hosts))
        assertEquals("http://audio.synthetic.example:8080/a?token=1",
            validHttpUri("http://audio.synthetic.example:8080/a?token=1")?.toString())
        assertEquals("https://unapproved.synthetic.example/a",validHttpUri("https://unapproved.synthetic.example/a")?.toString())
        assertNull(validHttpUri("file:///tmp/a"))
        assertNull(validHttpUri("https://example.test/"+"a".repeat(4096)))
        assertNull(validHttpUri("https://"))
    }
}
