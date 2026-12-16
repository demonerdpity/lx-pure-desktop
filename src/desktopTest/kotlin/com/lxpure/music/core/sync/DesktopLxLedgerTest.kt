package com.lxpure.music.core.sync

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.junit.Assume.assumeTrue
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class DesktopLxLedgerTest {
    private fun sandbox()=runCatching { Files.createTempDirectory("lx-kmp-ledger-",PosixFilePermissions.asFileAttribute(
        PosixFilePermissions.fromString("rwx------"))) }.getOrElse { Files.createTempDirectory("lx-kmp-ledger-") }

    @Test fun changesAreJournaledAndSafetyChecksSurviveRestart()= runBlocking {
        val root=sandbox()
        try {
            val local=DesktopLxLedger(root)
            val id=local.create("模拟歌单")
            local.rename(id,"模拟改名")
            local.setFavorite(Track("wy_598902","合成测试标题","示例作者",source=MusicSource.WY,songmid="598902"),true)
            assertEquals(1,local.view.value.lists.single { it.id=="love" }.tracks.size)
            local.activate("isolate-A",emptyLxSnapshot)
            assertEquals(2,local.count.value) // initial merge rewrites no whole server snapshot
            val after=DesktopLxLedger(root)
            assertEquals(2,after.count.value)
            assertEquals("模拟改名",after.view.value.lists.single { it.id==id }.name)
            val pending=assertNotNull(after.next())
            assertFailsWith<LxSyncException> { after.activate("isolate-B",emptyLxSnapshot) }
            assertEquals(pending.sequence,after.next()?.sequence)
            after.disconnect()
            assertEquals(0,after.count.value)
            assertEquals("模拟改名",DesktopLxLedger(root).view.value.lists.single { it.id==id }.name)
        } finally { root.toFile().deleteRecursively() }
        Unit
    }

    @Test fun ackFollowedByEditingKeepsQueueLengthButAdvancesMutationVersion()=runBlocking {
        val folder=sandbox()
        try {
            val ledger=DesktopLxLedger(folder)
            ledger.activate("fixture",emptyLxSnapshot)
            val id=ledger.create("合成一")
            val first=assertNotNull(ledger.next())
            val version=ledger.mutations.value
            assertEquals(1,ledger.count.value)
            ledger.project(applyLxDelta(emptyLxSnapshot,first.action),completed=first.sequence)
            ledger.rename(id,"合成二")
            assertEquals(1,ledger.count.value)
            assertTrue(ledger.mutations.value>version)
        } finally { folder.toFile().deleteRecursively() }
        Unit
    }

    @Test fun playlistOrderMovesLocallyAndNeverMovesBuiltIns()=runBlocking {
        val p=sandbox()
        try {
            val ledger=DesktopLxLedger(p)
            val a=ledger.create("合成歌单甲")
            val b=ledger.create("合成歌单乙")
            val before=ledger.view.value.lists.map { it.id }
            assertEquals(listOf("default","love",b,a),before)
            ledger.shiftList(a,-1)
            assertEquals(listOf("default","love",a,b),ledger.view.value.lists.map { it.id })
            ledger.shiftList(a,-1)
            assertEquals(listOf("default","love",a,b),DesktopLxLedger(p).view.value.lists.map { it.id })
            assertFailsWith<LxSyncException> { ledger.shiftList("love",1) }
        } finally { p.toFile().deleteRecursively() }
        Unit
    }

    @Test fun batchingFollowsTheMobileSizeAndItemBounds() {
        val one=kotlinx.serialization.json.buildJsonObject { put("value",JsonPrimitive("测试曲目".repeat(2000))) }
        val large=List(17) { one }
        val largeBatches=boundedLxBatches(large)
        assertTrue(largeBatches.size>1)
        assertEquals(large,largeBatches.flatten())
        assertTrue(largeBatches.all { batch -> batch.sumOf { it.toString().encodeToByteArray().size }<=128_000 })
        val small=List(201) { kotlinx.serialization.json.buildJsonObject { put("value",JsonPrimitive(it)) } }
        assertEquals(listOf(100,100,1),boundedLxBatches(small).map { it.size })
    }

    @Test fun realDesktopJournalPushesAndPullsFromIndependentPeer()= runBlocking {
        val endpoint=System.getenv("LX_FIXTURE_URL")
        assumeTrue(endpoint=="http://127.0.0.1:19527")
        val a=sandbox(); val b=sandbox()
        try {
            val first=DesktopLxLedger(a); val second=DesktopLxLedger(b)
            val wire=LxSyncClient(allowInsecureLoopbackForTests=true)
            val client=wire.pair(endpoint!!,"fixture-only-0195")
            val peer=wire.pair(endpoint,"fixture-only-0195")
            wire.open(client,liveUpdates=true).use { clientSocket ->
                wire.open(peer,liveUpdates=true).use { peerSocket ->
                    coroutineScope {
                        val own=launch { runLxAutoSession(client.serverId,clientSocket,first) {} }
                        val other=launch { runLxAutoSession(peer.serverId,peerSocket,second) {} }
                        try {
                            val id=first.create("A 合成测试歌单")
                            withTimeout(8_000) { second.view.first { p -> p.lists.any { it.id==id } } }
                            second.rename(id,"B 桌面端回改")
                            withTimeout(8_000) { first.view.first { p -> p.lists.any { it.id==id && it.name=="B 桌面端回改" } } }
                            val otherId=first.create("独立互通测试歌单")
                            withTimeout(8_000) { second.view.first { p -> p.lists.map { it.id }.filter { it==id || it==otherId }==listOf(otherId,id) } }
                            second.shiftList(id,-1)
                            withTimeout(8_000) { first.view.first { p -> p.lists.map { it.id }.filter { it==id || it==otherId }==listOf(id,otherId) } }
                            first.removeList(otherId)
                            withTimeout(8_000) { second.view.first { p -> p.lists.none { it.id==otherId } } }
                            second.removeList(id)
                            withTimeout(8_000) { first.view.first { p ->p.lists.none { it.id==id } } }
                            assertTrue(DesktopLxLedger(a).view.value.lists.none { it.id==id })
                        } finally { own.cancel();other.cancel() }
                    }
                }
            }
        } finally {
            a.toFile().deleteRecursively()
            b.toFile().deleteRecursively()
        }
        Unit
    }
}
