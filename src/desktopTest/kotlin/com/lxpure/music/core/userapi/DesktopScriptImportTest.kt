package com.lxpure.music.core.userapi

import java.nio.file.Files
import kotlin.test.*

class DesktopScriptImportTest {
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
