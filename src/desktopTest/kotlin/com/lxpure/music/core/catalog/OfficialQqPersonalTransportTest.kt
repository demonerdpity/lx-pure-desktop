package com.lxpure.music.core.catalog

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.*

class OfficialQqPersonalTransportTest {
    @Test fun itsOnlyNetworkTargetIsDocumentedAndRateLimitDoesNotTriggerAutomaticRetries()=runBlocking {
        var count=0
        val transport=OfficialQqPersonalTransport(execute={req->
            count++
            assertEquals("https://a.y.qq.com/charts",req.url.toString())
            assertEquals("POST",req.method)
            assertEquals("Bearer qmk-local-fixture-01",req.header("Authorization"))
            assertNull(req.header("Cookie"))
            OfficialQqPersonalTransport.Reply(429,null,8)
        },credential={"qmk-local-fixture-01"})
        repeat(2) { assertFailsWith<CatalogUnavailable> { transport.query(QqCatalogAction.Charts,buildJsonObject {}) } }
        assertEquals(1,count)
    }

    @Test fun unauthorizedOrUnknownResponseBodyCannotLeakTheServersText() { runBlocking {
        val denied=OfficialQqPersonalTransport(execute={
            OfficialQqPersonalTransport.Reply(403,"fake confidential upstream response")
        },credential={"qmk-local-fixture-02"})
        val error=assertFailsWith<CatalogUnavailable> { denied.query(QqCatalogAction.Daily,buildJsonObject {}) }
        assertFalse(error.message.orEmpty().contains("fake confidential"))
        assertFailsWith<CatalogUnavailable> {
            OfficialQqPersonalTransport(execute={ error("must not request") },credential={null})
                .query(QqCatalogAction.Charts,buildJsonObject {})
        }
        val malformed=OfficialQqPersonalTransport(execute={
            OfficialQqPersonalTransport.Reply(200,"[".repeat(37)+"]".repeat(37))
        },credential={"qmk-local-fixture-03"})
        assertFailsWith<CatalogUnavailable> { malformed.query(QqCatalogAction.Daily,buildJsonObject {}) }
    } }

    @Test fun settingsStoreEncryptedBytesAndAllowForgettingWithoutTouchingPlaybackConfig() {
        val folder=Files.createTempDirectory("lx-qq-synthetic")
        try {
            val generated="qmk-fixture-key-0102030405"
            val live=QqPersonalCatalogueSettings(folder)
            assertFalse(live.configured.value)
            live.save(generated)
            assertTrue(live.configured.value)
            val encoded=Files.readAllBytes(folder.resolve("qq-personal-key.v1.protected"))
            assertFalse(encoded.decodeToString().contains(generated))
            val restored=QqPersonalCatalogueSettings(folder)
            assertTrue(restored.configured.value)
            restored.forget()
            assertFalse(restored.configured.value)
            assertFalse(Files.exists(folder.resolve("qq-personal-key.v1.protected")))
        } finally {folder.toFile().deleteRecursively()}
    }
}
