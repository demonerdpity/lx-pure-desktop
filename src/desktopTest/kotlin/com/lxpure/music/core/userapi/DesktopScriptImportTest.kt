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

    @Test fun systemProxyCanOnlyReceiveUnambiguousGitHubRawRoutes() {
        val origin="https://raw.githubusercontent.com/example/sources/main/track/latest.js"
        val mirror="https://gh-proxy.org/raw.githubusercontent.com/example/sources/main/track/latest.js"
        for(value in listOf(origin,mirror))
            assertTrue(desktopSystemProxyImportAllowed(java.net.URI(value)))
        for(value in listOf(origin+"?token=private",mirror+"?token=private",mirror.replace("/main/","/%2e%2e/"),
            mirror.replace("gh-proxy.org","static.other.example"),"https://raw.githubusercontent.com/",
            "https://raw.githubusercontent.com.example.test/example/sources/main/latest.js"))
            assertFalse(desktopSystemProxyImportAllowed(java.net.URI(value)))
        assertTrue(desktopProxyConnectDenial(java.io.IOException("Unexpected response code for CONNECT: 403"))!!.contains("HTTP 403"))
        assertTrue(desktopProxyConnectDenial(java.io.IOException("Failed to authenticate with proxy"))!!.contains("HTTP 407"))
        assertNull(desktopProxyConnectDenial(java.io.IOException("Unrelated text")))
    }

    @Test fun systemProxyRedirectCannotSilentlyChangeIntoAnUnapprovedDirectRoute() {
        val mirror="https://gh-proxy.org/raw.githubusercontent.com/example/sources/main/source.js"
        var calls=0
        assertFailsWith<DesktopScriptImportFailure> {
            receiveDesktopScriptLink(mirror) {
                calls++
                DesktopScriptResponse.Redirect("https://other.synthetic.example/script.js",true)
            }
        }
        assertEquals(1,calls)
    }

    @Test fun userChosenProxyShapeAndOfficialGithubRawAreDistinctAndValidated() {
        val explicit="https://proxy.synthetic.example/raw.githubusercontent.com/example/sources/main/track/latest.js"
        assertEquals(explicit,desktopScriptImportAddress(explicit).toString())
        assertEquals("https://raw.githubusercontent.com/example/sources/main/track/latest.js",
            desktopScriptImportAddress("https://github.com/example/sources/blob/main/track/latest.js").toString())
        listOf("file:///tmp/source.js","http://github.com/example/source.js",
            "https://127.0.0.1/fixture.js","https://github.com:8443/fixture.js",
            "https://user:password@github.com/fixture.js","https://github.com/example/sources/blob/main/%2e%2e/fixture.js")
            .forEach {assertFailsWith<DesktopScriptImportFailure> {desktopScriptImportAddress(it)}}
    }

    @Test fun redirectsAccessDenialsHtmlAndOversizedBodiesCannotTurnIntoSourceCode() {
        listOf(206,302,401,403,404,429).forEach {code->
            assertFailsWith<DesktopScriptImportFailure> {
                validateDesktopScriptDocument(code,"text/plain",4){ error("HTTP errors must not even be read") }
            }
        }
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

    @Test fun redirectsAreBoundedAndNeverReachLocalTargetsOrSendCredentials() {
        listOf("https://127.0.0.1/a.js","http://cdn.synthetic.example/a.js",
            "https://user:secret@cdn.synthetic.example/a.js","https://cdn.synthetic.example:8080/a.js")
            .forEach {destination->
                var calls=0
                assertFailsWith<DesktopScriptImportFailure>{
                    receiveDesktopScriptLink("https://src.synthetic.example/source.js"){
                        calls++
                        DesktopScriptResponse.Redirect(destination)
                    }
                }
                assertEquals(1,calls)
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
        assertEquals(4,calls)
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

    @Test fun validImportedSourceCanBeSavedDisabledAndCannotRunUntilExplicitlyAuthorized() {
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
            assertFailsWith<IllegalArgumentException> {saved.enabled(item.script.id,true)}
            saved.configure(item.script.id,setOf("audio.synthetic.example"),true)
            assertEquals(setOf("audio.synthetic.example"),saved.active().single().hosts)
            assertEquals(0,saved.import(pending,emptySet(),activate=false))
        } finally {room.toFile().deleteRecursively()}
    }
}
