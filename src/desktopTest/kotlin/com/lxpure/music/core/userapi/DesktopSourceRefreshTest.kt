package com.lxpure.music.core.userapi

import java.net.URI
import java.nio.file.Files
import kotlin.test.*

class DesktopSourceRefreshTest {
    @Test fun refreshPreservesMobilePriorityPermissionsAndLegacyIdWithoutFetchingAtStartup() {
        val root=Files.createTempDirectory("lx-source-refresh")
        val target="https://updates.example/fixture.js?v=synthetic-local-only"
        val hosts=setOf("audio.example")
        val old=script("1.0","Old")
        val next=script("2.0","Updated")
        var raw=old
        var calls=0
        try {
            val library=DesktopSourceLibrary(root)
            val endpoint=DesktopScriptLinkImport(library) {url->
                assertEquals(target,url)
                calls++
                DesktopScriptDownload(raw,URI(url))
            }
            val proposal=endpoint.prepare(target)
            assertTrue(library.sources.value.isEmpty())
            assertEquals(1,library.import(proposal.entries,hosts,true,proposal.address))
            val configured=library.sources.value.single()
            val originalId=configured.script.id
            library.import(library.parse(script("1.0","Second")),hosts)
            raw=next
            val summary=endpoint.refreshAll()
            assertEquals(DesktopScriptUpdateSummary(1,0,0,1),summary)
            val reopened=DesktopSourceLibrary(root)
            assertEquals(listOf("Updated","Second"),reopened.sources.value.map{it.name})
            val refreshed=reopened.sources.value.first()
            assertEquals(originalId,refreshed.script.id)
            assertNotEquals(configured.script.contentId,refreshed.script.contentId)
            assertEquals(hosts,refreshed.hosts)
            assertTrue(refreshed.enabled)
            assertEquals(target,refreshed.sourceUrl)
            assertEquals(2,calls)
            assertFalse(Files.readAllBytes(root.resolve("sources.v1.protected")).decodeToString().contains("synthetic-local-only"))
            assertFalse(endpoint.refresh(library.sources.value.first()))
            assertEquals(3,calls)
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun refreshCannotResurrectDeletedSourceOrReplaceAnotherDuringNetworkRead() {
        val directory=Files.createTempDirectory("lx-source-refresh-race")
        try {
            val library=DesktopSourceLibrary(directory)
            val url="https://updates.example/fixture.js"
            assertEquals(1,library.import(library.parse(script("1","Old")),emptySet(),false,url))
            val old=library.sources.value.single()
            val handler=DesktopScriptLinkImport(library) {
                library.remove(old.script.id)
                DesktopScriptDownload(script("2","New"),URI(it))
            }
            assertFailsWith<IllegalArgumentException>{handler.refresh(old)}
            assertTrue(library.sources.value.isEmpty())
        } finally {directory.toFile().deleteRecursively()}
    }

    private fun script(version:String,name:String) =
        "/**\n * @name $name\n * @version $version\n */\nlx.send(lx.EVENT_NAMES.inited,{sources:{}});"
}
