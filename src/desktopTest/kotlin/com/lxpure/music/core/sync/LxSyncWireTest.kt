package com.lxpure.music.core.sync

import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LxSyncWireTest {
    @Test fun officialLegacyTextHeartbeatDoesNotCloseOrReplyOnRpcStream() {
        var writes=0
        val socket=java.lang.reflect.Proxy.newProxyInstance(okhttp3.WebSocket::class.java.classLoader,
            arrayOf(okhttp3.WebSocket::class.java)) { _,method,_ ->
            when(method.name) {
                "send" -> {writes++;true}
                "cancel" -> null
                else -> error("Unexpected test method: "+method.name)
            }
        } as okhttp3.WebSocket
        val wire=LxSyncConnection(liveUpdates=true)
        wire.onMessage(socket,"ping")
        assertFalse(wire.isEnding)
        assertEquals(0,writes)
        wire.onMessage(socket,"[]")
        assertTrue(wire.isEnding)
    }

    @Test fun gzipRoundTripKeepsUnknownFields() {
        val sample = buildJsonObject { put("future", "保留".repeat(700)) }
        val encoded = encodeLxFrame(sample)
        assertTrue(encoded.startsWith("cg_"))
        assertEquals(sample.toString(), decodeLxFrame(encoded))
    }

    @Test fun onlyHttpsAndNoAccountInUrl() {
        val client = LxSyncClient()
        assertTrue(runCatching { client.normalizeAddress("http://127.0.0.1:19527") }.isFailure)
        assertTrue(runCatching { client.normalizeAddress("https://some-user:secret@example.test") }.isFailure)
        assertTrue(runCatching { client.normalizeAddress("https://example.test/music?token=test") }.isFailure)
        assertEquals("https://example.test/reverse/proxy", client.normalizeAddress("https://example.test/reverse/proxy/").toString())
        assertEquals("https://example.test/", client.normalizeAddress("https://example.test/").toString())
    }

    @Test fun officialServerPullThenExplicitAddDoesNotReplace() = runBlocking {
        val address = System.getenv("LX_FIXTURE_URL")
        assumeTrue("Enable only against isolated official localhost fixture", address == "http://127.0.0.1:19527")
        val client = LxSyncClient(allowInsecureLoopbackForTests = true)
        val paired = client.pair(address!!, "fixture-only-0195")
        assertEquals("My Sync Server", paired.serverName)
        assertEquals(paired.clientId, client.pair(address, "", paired).clientId)
        val wrong = runCatching { client.pair(address, "incorrect-fixture-code") }
        assertTrue(wrong.exceptionOrNull() is LxSyncException)
        assertTrue(wrong.exceptionOrNull()!!.message.orEmpty().contains("验证失败"))

        val songId = (UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE).toString()
        val sample = buildJsonObject {
            put("id", "wy_" + songId)
            put("name", "虚构集成测试单曲")
            put("source", "wy")
            put("singer", "测试")
            put("interval", "03:14")
            put("meta", buildJsonObject {
                put("songId", songId)
                put("albumName", "测试专辑")
                put("qualitys", JsonArray(emptyList()))
                put("_qualitys", buildJsonObject {})
                put("futureVendor", "测试未知字段".repeat(151))
            })
        }
        val initial = client.open(paired).use { it.snapshot }
        assertFalse((initial["loveList"] as JsonArray).contains(sample))
        client.open(paired).use { live -> live.addOnly("love", JsonArray(listOf(sample))) }
        val secondClient = client.pair(address, "fixture-only-0195")
        val received = client.open(secondClient).use { it.snapshot }
        val initialTracks = initial["loveList"] as JsonArray
        val receivedTracks = received["loveList"] as JsonArray
        assertTrue("服务器应按顺序保留原歌曲和新增歌曲的全部字段", initialTracks.toList() + sample == receivedTracks.toList())
        assertEquals(initial["userList"], received["userList"])
        assertEquals(initial["defaultList"], received["defaultList"])
        client.open(secondClient).use { live ->
            val raw = live.snapshot["loveList"] as JsonArray
            assertTrue(raw.contains(sample))
            live.addOnly("love", JsonArray(listOf(sample)))
        }
        val final = client.open(paired).use { it.snapshot }
        assertEquals(received, final)
        assertEquals(sample, (final["loveList"] as JsonArray).last() as JsonObject)
    }

    @Test fun desktopRenameReorderAndRemovalInvalidateOldPreview() = runBlocking {
        val address = System.getenv("LX_FIXTURE_URL")
        val root = System.getenv("LX_FIXTURE_SERVER")
        val peerFile = System.getenv("LX_FIXTURE_PEER")
        assumeTrue(address == "http://127.0.0.1:19527" && root != null && peerFile != null)
        val client = LxSyncClient(allowInsecureLoopbackForTests = true)
        val device = client.pair(address!!, "fixture-only-0195")
        val id = "lx_fixture_" + UUID.randomUUID().toString().replace("-", "")
        val live = client.open(device)
        live.use {
            val original = parseLxPreview(live.snapshot)
            assertFalse(original.lists.any { it.id == id })
            val process = ProcessBuilder("node", peerFile!!, id).redirectErrorStream(true).start()
            try {
                assertTrue("Desktop test peer did not complete", process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS))
                assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())
            } finally { process.destroyForcibly() }
            withTimeout(5000) {
                while (!live.needsRefresh) delay(20)
            }
            assertTrue(runCatching { live.addOnly("love", JsonArray(emptyList())) }.exceptionOrNull() is LxSyncException)
        }
        val latest = client.open(device).use { parseLxPreview(it.snapshot) }
        val actual = latest.lists.first { it.id == id }
        assertEquals("桌面已重命名", actual.name)
        assertEquals(listOf("wy_103", "wy_102"), actual.tracks.map { it.string("id") })
        assertEquals("preserved", (actual.tracks.first()["meta"] as JsonObject).string("testField"))
    }

    @Test fun closedConnectionDoesNotAttemptUpload() = runBlocking {
        val address = System.getenv("LX_FIXTURE_URL")
        assumeTrue(address == "http://127.0.0.1:19527")
        val client = LxSyncClient(allowInsecureLoopbackForTests = true)
        val device = client.pair(address!!, "fixture-only-0195")
        val live = client.open(device)
        live.close()
        assertTrue(live.needsRefresh)
        assertTrue(runCatching { live.addOnly("love", JsonArray(emptyList())) }.exceptionOrNull() is LxSyncException)
    }
}
