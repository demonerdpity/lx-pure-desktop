package com.lxpure.music.core.sync

import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LxAutoSessionTest {
    @Test fun officialInitialPullAndDeltasAfterSingleConnection() = runBlocking {
        val url = requireFixture()
        val id = generateId()
        val phone = generateId()
        val client = LxSyncClient(allowInsecureLoopbackForTests = true)
        val credential = client.pair(url, "fixture-only-0195")
        val ledger = TestLedger()
        DesktopPeer().use { peer ->
            peer.send(lxCreate(id, "桌面先建"))
            peer.send(lxTrackAdd(id, listOf(track(101), track(102)), false))

            client.open(credential, liveUpdates = true).use { socket ->
                val worker = launch { runLxAutoSession(credential.serverId, socket, ledger) {} }
                try {
                    waitFor { ledger.list(id)?.name == "桌面先建" && ledger.ids(id) == listOf("wy_101", "wy_102") }
                    assertEquals("future field", (ledger.list(id)!!.tracks[0]["meta"] as JsonObject).string("opaque"))

                    // Incoming server operations immediately populate the same running session.
                    peer.send(lxAction("list_update", lxObjects(listOf(lxMetadata(id, "桌面改名")))))
                    peer.send(lxMove(id, 0, listOf("wy_102")))
                    peer.send(lxTrackRemove(id, listOf("wy_101")))
                    waitFor { ledger.list(id)?.name == "桌面改名" && ledger.ids(id) == listOf("wy_102") }
                    assertTrue(peer.events().none { it.string("action") == "list_update" }) // no echo

                    // Local edits use the production queue worker, not the manual add helper.
                    ledger.add(phone, lxCreate(phone, "手机新建"))
                    ledger.add(phone, lxTrackAdd(phone, listOf(track(103), track(104)), false))
                    ledger.add(phone, lxAction("list_update", lxObjects(listOf(lxMetadata(phone, "手机改名")))), "手机新建")
                    ledger.add(phone, lxMove(phone, 0, listOf("wy_104")),
                        lxListFingerprint(phone, listOf("wy_103", "wy_104")))
                    ledger.add(phone, lxTrackRemove(phone, listOf("wy_103")))
                    waitFor { ledger.count.value == 0 && ledger.ids(phone) == listOf("wy_104") }
                    waitFor { peer.events().count { it.string("action") in setOf("list_create", "list_music_add",
                        "list_update", "list_music_update_position", "list_music_remove") } == 5 }
                    assertEquals("手机改名", ledger.list(phone)?.name)
                    ledger.add(phone, lxAction("list_remove", lxStrings(listOf(phone))),
                        lxListFingerprint("手机改名", listOf("wy_104")))
                    waitFor { ledger.count.value == 0 && ledger.list(phone) == null }
                    waitFor { peer.events().any { it.string("action") == "list_remove" } }

                    peer.send(lxAction("list_remove", lxStrings(listOf(id))))
                    waitFor { ledger.list(id) == null }
                    assertEquals(1, peer.events().count { it.string("action") == "list_remove" })
                } finally { worker.cancelAndJoin() }
            }
        }
    }

    @Test fun reconnectReplaysMissingEditsAndStopsAStaleDeletion() = runBlocking {
        val url = requireFixture()
        val target = generateId()
        val creates = generateId()
        val already = generateId()
        val client = LxSyncClient(allowInsecureLoopbackForTests = true)
        val credential = client.pair(url, "fixture-only-0195")
        val ledger = TestLedger()
        val state = MutableStateFlow<LxSessionUpdate?>(null)
        DesktopPeer().use { peer ->
            peer.send(lxCreate(target, "对照歌单"))
            peer.send(lxTrackAdd(target, listOf(track(201)), false))
            peer.send(lxCreate(already, "幂等目标"))
            client.open(credential, liveUpdates = true).use { initial ->
                val work = launch { runLxAutoSession(credential.serverId, initial, ledger) { state.value = it } }
                try { waitFor { ledger.ids(target) == listOf("wy_201") } }
                finally { work.cancelAndJoin() }
            }
            ledger.add(creates, lxCreate(creates, "离线新建"))
            ledger.add(creates, lxTrackAdd(creates, listOf(track(203)), false))
            ledger.add(already, lxTrackAdd(already, listOf(track(204)), false))
            val expected = lxListFingerprint("对照歌单", listOf("wy_201"))
            val blocked = ledger.add(target, lxAction("list_remove", lxStrings(listOf(target))), expected)
            peer.send(lxTrackAdd(target, listOf(track(202)), false))
            peer.send(lxTrackAdd(already, listOf(track(204)), false))

            client.open(credential, liveUpdates = true).use { reconnect ->
                val work = launch { runLxAutoSession(credential.serverId, reconnect, ledger) { state.value = it } }
                try {
                    waitFor { state.value?.conflict == blocked }
                    assertEquals(listOf("wy_201", "wy_202"), ledger.ids(target))
                    assertEquals(listOf("wy_203"), ledger.ids(creates))
                    assertEquals(listOf("wy_204"), ledger.ids(already))
                    assertEquals(1, ledger.count.value)
                    waitFor { peer.events().size == 2 }
                    assertTrue(peer.events().none { it.string("action") == "list_remove" })
                    ledger.discard(blocked)
                    waitFor { ledger.count.value == 0 && state.value?.conflict == null }
                } finally { work.cancelAndJoin() }
            }
        }
    }

    @Test fun pureDeltaPreservesUnknownFieldsAndRecognizesOfficialClearAndMove() {
        val seed = applyLxDelta(emptyLxSnapshot, lxCreate("custom", "测试"))
        val full = applyLxDelta(seed, lxTrackAdd("custom", listOf(track(301), track(302)), false))
        val move = lxAction("list_music_move", buildJsonObject {
            put("fromId", "custom"); put("toId", "love"); put("musicInfos", lxObjects(listOf(track(301))))
            put("addMusicLocationType", "top")
        })
        val result = applyLxDelta(full, move)
        assertEquals(listOf("wy_302"), lxTrackIds(lxList(result, "custom")!!))
        assertEquals("future field", (lxList(result, "love")!!.tracks.single()["meta"] as JsonObject).string("opaque"))
        assertTrue(lxList(applyLxDelta(result, lxAction("list_music_clear", lxStrings(listOf("love")))), "love")!!.tracks.isEmpty())
    }

    @Test fun pureDeltaProtectsConcurrentNameAndSortAndNeverMakesWholeOverwrite() {
        val snapshot = applyLxDelta(applyLxDelta(emptyLxSnapshot, lxCreate("a", "A")), lxCreate("b", "B"))
        val rename = lxAction("list_update", lxObjects(listOf(lxMetadata("a", "New"))))
        assertTrue(planLxDelta(snapshot, rename, "Old") is LxDecision.Conflict)
        assertTrue(planLxDelta(snapshot, lxMove(null, 1, listOf("b")), lxListFingerprint("", listOf("a", "b")))
            is LxDecision.Conflict)
        assertTrue(planLxDelta(snapshot, lxAction("list_data_overwrite", emptyLxSnapshot), null) is LxDecision.Conflict)
        val staleDelete = lxAction("list_remove", lxStrings(listOf("unused")))
        assertEquals(LxDecision.Done, planLxDelta(snapshot, staleDelete, null))
    }

    @Test fun projectionKeepsPeerOrderAndOpaqueRowsAndFiltersDuplicateResend() {
        val start = applyLxDelta(emptyLxSnapshot, lxCreate("same", "Same"))
        val added = applyLxDelta(start, lxTrackAdd("same", listOf(track(401), track(402)), false))
        val duplicate = LxQueuedDelta(1, "same", lxTrackAdd("same", listOf(track(401), track(403)), false))
        val other = LxQueuedDelta(2, "same", lxMove("same", 0, listOf("wy_403")),
            lxListFingerprint("same", listOf("wy_401", "wy_402", "wy_403")))
        val result = overlayLxDeltas(added, listOf(duplicate, other))
        assertEquals(listOf("wy_403", "wy_401", "wy_402"), lxTrackIds(lxList(result, "same")!!))
        assertEquals(3, lxList(result, "same")!!.tracks.count { it["meta"] is JsonObject })
        assertNull(lxList(result, "missing"))
        assertNotNull((lxList(result, "same")!!.tracks[0]["meta"] as JsonObject)["opaque"])
    }

    private class TestLedger : LxAutoLedger {
        override val count = MutableStateFlow(0)
        private val lock = Mutex()
        private val queue = mutableListOf<LxQueuedDelta>()
        private var seq = 0L
        @Volatile private var visible: JsonObject = emptyLxSnapshot
        override suspend fun activate(serverId: String, snapshot: JsonObject): String? = project(snapshot)
        override suspend fun project(snapshot: JsonObject, completed: Long?): String? = lock.withLock {
            if (completed != null) queue.removeAll { it.sequence == completed }
            visible = overlayLxDeltas(snapshot, queue)
            count.value = queue.size
            null
        }
        override suspend fun next(): LxQueuedDelta? = lock.withLock { queue.firstOrNull() }
        override suspend fun discard(sequence: Long) {
            lock.withLock {
                queue.removeAll { it.sequence == sequence }
                count.value = queue.size
            }
        }
        override suspend fun disconnect() {}
        suspend fun add(target: String, action: JsonObject, expected: String? = null): Long = lock.withLock {
            seq++
            queue.add(LxQueuedDelta(seq, target, action, expected))
            count.value = queue.size
            seq
        }
        fun list(id: String) = lxList(visible, id)
        fun ids(id: String): List<String>? = list(id)?.let(::lxTrackIds)
    }

    private class DesktopPeer : AutoCloseable {
        private val process = ProcessBuilder("node", requireNotNull(System.getenv("LX_AUTO_FIXTURE_PEER")))
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        private val writer = process.outputStream.bufferedWriter()
        private val reader = process.inputStream.bufferedReader()
        init {
            try {
                check(read()["ready"] == JsonPrimitive(true)) { "Independent desktop fixture failed to start" }
            } catch (e: Throwable) {
                process.destroyForcibly()
                throw e
            }
        }
        private fun read(): JsonObject = Json.parseToJsonElement(reader.readLine() ?: error("Desktop fixture stopped")) as JsonObject
        private suspend fun ask(body: JsonObject): JsonObject = withContext(Dispatchers.IO) {
            writer.write(body.toString()); writer.newLine(); writer.flush()
            read().also { assertFalse(it.toString(), it.containsKey("error")) }
        }
        suspend fun send(data: JsonObject) {
            assertEquals(JsonPrimitive(true), ask(buildJsonObject { put("op", "send"); put("data", data) })["ok"])
        }
        suspend fun events(): List<JsonObject> = (ask(buildJsonObject { put("op", "events") })["events"] as JsonArray)
            .map { it as JsonObject }
        override fun close() {
            writer.close()
            if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly()
            reader.close()
        }
    }

    private fun requireFixture(): String {
        val address = System.getenv("LX_FIXTURE_URL")
        assumeTrue(address == "http://127.0.0.1:19527" && System.getenv("LX_FIXTURE_SERVER") != null
            && System.getenv("LX_AUTO_FIXTURE_PEER") != null)
        return requireNotNull(address)
    }

    private fun generateId() = "lx_fixture_" + UUID.randomUUID().toString().replace("-", "")
    private fun track(id: Int) = buildJsonObject {
        put("id", "wy_" + id); put("name", "Fixture " + id); put("source", "wy"); put("singer", "None")
        put("meta", buildJsonObject { put("songId", id); put("opaque", "future field") })
    }
    private suspend fun waitFor(condition: suspend () -> Boolean) = withTimeout(12_000L) {
        while (!condition()) delay(40)
    }
}
