package com.lxpure.music.core.userapi

import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import kotlin.test.*

class DesktopScriptImportTest {
    @Test fun honorsWindowsManualHttpsProxyAndExceptionsWithoutSharingCredentials() {
        val raw=java.net.URI("https://raw.githubusercontent.com/example/music/main/source.js")
        val tested=parseWindowsManualSourceProxy(raw,"http=127.0.0.1:81;https=127.0.0.1:4321","<local>;local.example")
        assertEquals(java.net.Proxy.Type.HTTP,tested.type())
        assertEquals(4321,(tested.address() as java.net.InetSocketAddress).port)
        assertEquals(java.net.Proxy.NO_PROXY,parseWindowsManualSourceProxy(raw,"127.0.0.1:8080","*.githubusercontent.com"))
        assertFailsWith<DesktopScriptImportFailure>{parseWindowsManualSourceProxy(raw,"http://secret@127.0.0.1:81","")}
        assertFailsWith<DesktopScriptImportFailure>{parseWindowsManualSourceProxy(raw,"https://127.0.0.1:81","")}
    }

    @Test fun systemProxyAppliesToEveryValidHttpLinkAndConnectDenialsStayReadable() {
        val origin="https://raw.githubusercontent.com/example/sources/main/track/latest.js"
        val mirror="https://gh-proxy.org/raw.githubusercontent.com/example/sources/main/track/latest.js"
        for(value in listOf(origin,mirror,origin+"?token=private","http://example.test:8080/source.js",
            "https://cdn.synthetic.example/path/source.json?x=1"))
            assertTrue(desktopSystemProxyImportAllowed(java.net.URI(value)))
        for(value in listOf("file:///tmp/source.js","ftp://example.test/source.js"))
            assertFalse(desktopSystemProxyImportAllowed(java.net.URI(value)))
        assertTrue(desktopProxyConnectDenial(java.io.IOException("Unexpected response code for CONNECT: 403"))!!.contains("HTTP 403"))
        assertTrue(desktopProxyConnectDenial(java.io.IOException("Failed to authenticate with proxy"))!!.contains("HTTP 407"))
        assertNull(desktopProxyConnectDenial(java.io.IOException("Unrelated text")))
    }

    @Test fun systemProxyRedirectMayFollowAnyValidHttpTarget() {
        val mirror="https://gh-proxy.org/raw.githubusercontent.com/example/sources/main/source.js"
        val other="https://other.synthetic.example/script.js"
        var calls=0
        val fetched=receiveDesktopScriptLink(mirror) {
            calls++
            if(calls==1) DesktopScriptResponse.Redirect(other,true)
            else DesktopScriptResponse.Document("redirected script")
        }
        assertEquals("redirected script",fetched.text)
        assertEquals(other,fetched.origin.toString())
        assertEquals(2,calls)
    }

    @Test fun userChosenAddressAcceptsOrdinaryHttpLinksAndConvertsGithubBlob() {
        val explicit="https://proxy.synthetic.example/raw.githubusercontent.com/example/sources/main/track/latest.js"
        assertEquals(explicit,desktopScriptImportAddress(explicit).toString())
        assertEquals("https://raw.githubusercontent.com/example/sources/main/track/latest.js",
            desktopScriptImportAddress("https://github.com/example/sources/blob/main/track/latest.js").toString())
        for(value in listOf("http://github.com/example/source.js","http://example.test:8080/script.js?v=1",
            "https://127.0.0.1/fixture.js","https://github.com:8443/fixture.js",
            "https://user:password@github.com/fixture.js","https://cdn.synthetic.example/a/b?x=1"))
            assertEquals(value,desktopScriptImportAddress(value).toString())
        listOf("file:///tmp/source.js","ftp://example.test/source.js",
            "https://example.test/"+"a".repeat(4096),
            "https://github.com/example/sources/blob/main/%2e%2e/fixture.js")
            .forEach {assertFailsWith<DesktopScriptImportFailure> {desktopScriptImportAddress(it)}}
    }

    @Test fun redirectsAccessDenialsHtmlAndOversizedBodiesCannotTurnIntoSourceCode() {
        listOf(302,401,403,404,429).forEach {code->
            assertFailsWith<DesktopScriptImportFailure> {
                validateDesktopScriptDocument(code,"text/plain",4){ error("HTTP errors must not even be read") }
            }
        }
        assertEquals("partial",validateDesktopScriptDocument(206,"application/javascript",7){"partial".toByteArray()})
        assertFailsWith<DesktopScriptImportFailure> {
            validateDesktopScriptDocument(200,"text/html; charset=utf-8",12){"<!doctype html>".encodeToByteArray()}
        }
        assertFailsWith<DesktopScriptImportFailure> {
            validateDesktopScriptDocument(200,"application/javascript",LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES+1L) {
                error("Oversized document must not be read.")
            }
        }
        assertFailsWith<DesktopScriptImportFailure> {
            validateDesktopScriptDocument(200,"text/plain",1){byteArrayOf(0xc0.toByte())}
        }
        assertFailsWith<DesktopScriptImportFailure> {
            validateDesktopScriptDocument(200,"text/plain",0){byteArrayOf()}
        }
        assertFailsWith<DesktopScriptImportFailure> {
            validateDesktopScriptDocument(200,"text/plain",13){"  <!doctype>".encodeToByteArray()}
        }
    }

    @Test fun pastedHttpsLinkFollowsSafeRedirectAndSavesDirectlyWithoutRuntimeAuthorization() {
        val room=Files.createTempDirectory("lx-https-input")
        try {
            val path=room.resolve("profile")
            val library=DesktopSourceLibrary(path)
            val hops=mutableListOf<String>()
            val code="/** @name 合成 HTTPS 源 */\n throw new Error('Must not run'); lx.send(lx.EVENT_NAMES.inited,{sources:{}});"
            val action=DesktopScriptLinkImport(library){paste->
                receiveDesktopScriptLink(paste) {url->
                    hops+=url.toString()
                    if(url.host=="src.synthetic.example") DesktopScriptResponse.Redirect("https://cdn.synthetic.example/latest.js")
                    else DesktopScriptResponse.Document(code)
                }
            }
            val first=action.addDisabled("  https://src.synthetic.example/source.js  ")
            assertEquals(DesktopScriptImportReceipt(1,1,"cdn.synthetic.example"),first)
            assertEquals(listOf("https://src.synthetic.example/source.js","https://cdn.synthetic.example/latest.js"),hops)
            val reloaded=DesktopSourceLibrary(path)
            assertEquals("合成 HTTPS 源",reloaded.sources.value.single().name)
            assertFalse(reloaded.sources.value.single().enabled)
            assertTrue(reloaded.active().isEmpty())
            assertEquals(0,action.addDisabled("https://src.synthetic.example/source.js").saved)
        } finally {room.toFile().deleteRecursively()}
    }

    @Test fun redirectsFollowAnyValidHttpTargetAndAreBounded() {
        listOf("https://127.0.0.1/a.js","http://cdn.synthetic.example/a.js",
            "https://user:secret@cdn.synthetic.example/a.js","https://cdn.synthetic.example:8080/a.js")
            .forEachIndexed { index,destination->
                val hops=mutableListOf<String>()
                val fetched=receiveDesktopScriptLink("https://src.synthetic.example/source.js"){url->
                    hops+=url.toString()
                    if(hops.size==1) DesktopScriptResponse.Redirect(destination)
                    else DesktopScriptResponse.Document("ok-$index")
                }
                assertEquals("ok-$index",fetched.text)
                assertEquals(listOf("https://src.synthetic.example/source.js",destination),hops)
            }
        assertFailsWith<DesktopScriptImportFailure>{
            receiveDesktopScriptLink("https://src.synthetic.example/source.js"){
                DesktopScriptResponse.Redirect("file:///tmp/a.js")
            }
        }
        assertFailsWith<UnknownHostException> {
            DesktopSourceHttp.requirePublicSourceAddresses(
                listOf(InetAddress.getByAddress(byteArrayOf(8,8,8,8)),InetAddress.getLoopbackAddress()))
        }
        var calls=0
        assertFailsWith<DesktopScriptImportFailure>{
            receiveDesktopScriptLink("https://src.synthetic.example/source.js"){
                DesktopScriptResponse.Redirect("/hop-"+(++calls)+".js")
            }
        }
        assertEquals(8,calls)
    }

    @Test fun githubMirrorFallbackIsOnlyForAnUnreachableRouteToTheSamePublicFile() {
        val mirror="https://gh-proxy.org/raw.githubusercontent.com/example/sources/main/track/latest.js"
        val origin="https://raw.githubusercontent.com/example/sources/main/track/latest.js"
        val attempts=mutableListOf<String>()
        val fetched=receiveDesktopScriptLink(mirror){url->
            attempts+=url.toString()
            if(url.host=="gh-proxy.org")throw DesktopScriptRouteUnavailable("blocked/non-public DNS")
            DesktopScriptResponse.Document("same exact path")
        }
        assertEquals(listOf(mirror,origin),attempts)
        assertEquals(origin,fetched.origin.toString())
        listOf(mirror+"?token=example",mirror.replace("/main/","/%2E%2E/"),mirror.replace("gh-proxy.org","other.synthetic.example"))
            .forEach {assertNull(desktopOfficialRawOrigin(desktopScriptImportAddress(it)))}
        listOf(401,403,429).forEach { status ->
            attempts.clear()
            assertFailsWith<DesktopScriptImportFailure> {
                receiveDesktopScriptLink(mirror){
                    attempts+=it.toString()
                    validateDesktopScriptDocument(status,"text/plain",2){ error("Must not read HTTP error body") }
                    error("HTTP denial must stop")
                }
            }
            assertEquals(listOf(mirror),attempts)
        }
    }

    @Test fun validImportedSourceCanBeEnabledWithoutAnyHostList() {
        val room=Files.createTempDirectory("lx-safe-source-import")
        try {
            val code="\uFEFF/** @name 合成导入夹具 */\nconst declared='https://audio.synthetic.example/fixture'; lx.send(lx.EVENT_NAMES.inited,{sources:{}});"
            val text=validateDesktopScriptDocument(200,"text/plain",code.encodeToByteArray().size.toLong()){code.encodeToByteArray()}
            val library=DesktopSourceLibrary(room)
            val pending=library.parse(text)
            assertEquals("合成导入夹具",pending.single().name)
            assertEquals(1,library.import(pending,emptySet(),activate=false))
            val saved=DesktopSourceLibrary(room)
            assertTrue(saved.active().isEmpty())
            val item=saved.sources.value.single()
            assertFalse(item.enabled)
            assertTrue(item.hosts.isEmpty())
            assertEquals(0,library.import(pending,emptySet(),activate=true))
            val enabled=DesktopSourceLibrary(room).sources.value.single()
            assertTrue(enabled.enabled)
            assertTrue(enabled.hosts.isEmpty())
            assertEquals(listOf("合成导入夹具"),DesktopSourceLibrary(room).active().map{it.name})
            saved.enabled(item.script.id,true)
            assertTrue(saved.active().any{it.id==item.script.id})
            saved.enabled(item.script.id,false)
            assertTrue(saved.active().none{it.id==item.script.id})
            saved.configure(item.script.id,setOf("audio.synthetic.example"),true)
            assertEquals(setOf("audio.synthetic.example"),saved.active().single().hosts)
            assertEquals(0,saved.import(pending,emptySet(),activate=false))
        } finally {room.toFile().deleteRecursively()}
    }
}
