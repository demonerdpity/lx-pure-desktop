package com.lxpure.music.core.userapi

import java.net.InetAddress
import java.nio.file.Files
import kotlin.io.path.readBytes
import kotlin.test.*

class DesktopSourceLibraryTest {
    @Test fun importsDeDupesAndPersistsEncryptedOrderedSources() {
        val root=Files.createTempDirectory("lx-source-test")
        try {
            val library=DesktopSourceLibrary(root)
            val hosts=DesktopSourceLibrary.parseHosts("  AUDIO.synthetic.example，audio2.synthetic.example ")
            val a=library.parse("\uFEFF/** @name 一号 */\r\nlx.send(lx.EVENT_NAMES.inited,{sources:{}});").single()
            val b=library.parse("/** @name 二号 */\nlx.send(lx.EVENT_NAMES.inited,{sources:{}});").single()
            assertEquals(2,library.import(listOf(a,b,a),hosts))
            assertEquals(0,library.import(listOf(a),hosts))
            assertFalse(root.resolve("sources.v1.protected").readBytes().toString(Charsets.UTF_8).contains("lx.EVENT_NAMES"))
            library.order(library.sources.value.last().script.id,-1)
            library.enabled(library.sources.value.last().script.id,false)
            val next=DesktopSourceLibrary(root)
            assertEquals(listOf("二号","一号"),next.sources.value.map { it.name })
            assertEquals(listOf("二号"),next.active().map { it.name })
            assertEquals(hosts,next.sources.value.last().hosts)
            next.remove(next.sources.value.first().script.id)
            assertTrue(DesktopSourceLibrary(root).active().isEmpty())
        } finally { root.toFile().deleteRecursively() }
    }
    @Test fun rejectsRawIpWildcardAndPrivateDnsAnswers() {
        for (bad in listOf("*","*.synthetic.example","127.0.0.1","https://audio.example/path","localhost","audio.example:8080"))
            assertFails { DesktopSourceLibrary.parseHosts(bad) }
        for (address in listOf("127.0.0.1","10.2.4.19","192.168.0.3","100.64.0.1","169.254.169.254","::1","fe80::1","fc00::1","2001:db8::1"))
            assertFalse(DesktopSourceHttp.publicInternetAddress(InetAddress.getByName(address)),address)
        for (address in listOf("8.8.4.4","2606:4700::1111"))
            assertTrue(DesktopSourceHttp.publicInternetAddress(InetAddress.getByName(address)),address)
    }
}
