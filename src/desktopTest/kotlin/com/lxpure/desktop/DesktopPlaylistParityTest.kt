package com.lxpure.desktop

import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.core.sync.LxSyncClient
import com.lxpure.music.core.sync.LxSyncException
import com.lxpure.music.core.sync.emptyLxSnapshot
import com.lxpure.music.core.sync.runLxAutoSession
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import kotlin.test.*

class DesktopPlaylistParityTest {
    private fun public(number:Int)=Track("wy_$number","合成曲 $number","合成作者",source=MusicSource.WY,songmid="$number")
    private fun soda()=Track("soda_951411","合成汽水曲","合成作者",source=MusicSource.SODA,songmid="951411")
    private fun local()=assertNotNull(LocalMusicReader.track(Path.of("build/native/24-bit-fixture.flac")))
        .copy(title="synthetic-private-track-do-not-sync")

    @Test fun userActionsCreateAndPrependWithoutDuplicatingAndSplitLocalRowsFromWire()=runBlocking {
        val root=Files.createTempDirectory("lx-desktop-mixed-list")
        try {
            val wire=DesktopLxLedger(root.resolve("wire"))
            val store=DesktopPlaybackStore(root.resolve("protected"))
            val first=public(193541);val second=public(193542);val local=local()
            var id=""
            DesktopSession(silent=true,store=store).use { player ->
                val edit=DesktopPlaylistCoordinator(player,wire)
                id=edit.create("合成歌单",first).id
                assertTrue(edit.add(id,second).contains("已添加"))
                assertTrue(edit.add(id,local).contains("仅保存在本机"))
                assertTrue(edit.add(id,local).contains("已在"))
                assertEquals(listOf(local.id,second.id,first.id),edit.views().single{it.id==id}.tracks.map(Track::id))
                assertTrue(edit.move(id,local.id,1))
                assertEquals(listOf(second.id,local.id,first.id),edit.views().single{it.id==id}.tracks.map(Track::id))
                assertEquals(listOf(second.id,first.id),wire.view.value.lists.single{it.id==id}.importableTracks().map(Track::id))
                assertFalse(wire.view.value.raw.toString().contains(local.title))
                assertFalse(Files.readAllBytes(root.resolve("protected/playback.v1.protected")).decodeToString().contains(local.title))
            }
            DesktopSession(silent=true,store=store).use { player ->
                val edit=DesktopPlaylistCoordinator(player,wire)
                assertEquals(listOf(second.id,local.id,first.id),edit.views().single{it.id==id}.tracks.map(Track::id))
                edit.remove(id,local.id)
                assertEquals(listOf(second.id,first.id),edit.views().single{it.id==id}.tracks.map(Track::id))
                assertEquals(listOf(second.id,first.id),wire.view.value.lists.single{it.id==id}.importableTracks().map(Track::id))
                assertTrue(Files.exists(Path.of(assertNotNull(local.localUri))))
            }
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun createCannotSaveHalfAPlaylistOrPutPrivateTrackInDelta()=runBlocking {
        val root=Files.createTempDirectory("lx-player-new-list-atomic")
        try {
            val ledger=DesktopLxLedger(root.resolve("wire"))
            // An invalid initial track must fail before either action changes the ledger.
            val before=ledger.view.value.raw
            assertFailsWith<LxSyncException>{ledger.create("合成列表",local())}
            assertEquals(before,ledger.view.value.raw)
            ledger.activate("synthetic-account",emptyLxSnapshot)
            val shared=ledger.create("共享首曲",public(193543))
            assertEquals(2,ledger.count.value)
            assertEquals(listOf("wy_193543"),ledger.view.value.lists.single{it.id==shared}.importableTracks().map(Track::id))
            DesktopSession(silent=true,store=DesktopPlaybackStore(root.resolve("private"))).use{player->
                val edit=DesktopPlaylistCoordinator(player,ledger)
                val local=local()
                val privateId=edit.create("仅本机首曲",local).id
                assertEquals(3,ledger.count.value) // metadata only for the second playlist
                assertTrue(ledger.view.value.lists.single{it.id==privateId}.tracks.isEmpty())
                assertEquals(local.id,edit.views().single{it.id==privateId}.tracks.single().id)
                edit.delete(privateId)
                assertTrue(edit.views().none{it.id==privateId})
                assertTrue(Files.exists(Path.of(assertNotNull(local.localUri))))
            }
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun realSyncKeepsLocalAndSodaRowsWhenAnIndependentPeerMovesAndDeletes()=runBlocking {
        val endpoint=System.getenv("LX_FIXTURE_URL")
        assumeTrue(endpoint=="http://127.0.0.1:19527")
        val root=Files.createTempDirectory("lx-player-private-peer")
        val first=DesktopLxLedger(root.resolve("first"))
        val second=DesktopLxLedger(root.resolve("second"))
        val profile=DesktopPlaybackStore(root.resolve("playback"))
        val client=LxSyncClient(allowInsecureLoopbackForTests=true)
        val local=local();val soda=soda();val firstShared=public(193569);val nextShared=public(193570)
        try {
            DesktopSession(silent=true,store=profile).use { player ->
                val action=DesktopPlaylistCoordinator(player,first)
                val localPair=client.pair(requireNotNull(endpoint),"fixture-only-0195")
                val remotePair=client.pair(endpoint,"fixture-only-0195")
                client.open(localPair,liveUpdates=true).use{left->
                    client.open(remotePair,liveUpdates=true).use{right->
                        coroutineScope {
                            val l=launch{runLxAutoSession(localPair.serverId,left,first){}}
                            val r=launch{runLxAutoSession(remotePair.serverId,right,second){}}
                            try {
                                val id=action.create("合成双端歌单",firstShared).id
                                withTimeout(12_000){second.view.first{v->v.lists.any{it.id==id && it.tracks.size==1}}}
                                withTimeout(12_000){first.count.first{it==0}}
                                action.add(id,local)
                                action.add(id,soda)
                                assertEquals(0,first.count.value)
                                assertEquals(listOf(soda.id,local.id,firstShared.id),action.views().single{it.id==id}.tracks.map(Track::id))
                                second.addTrack(id,nextShared,prepend=true)
                                withTimeout(12_000){first.view.first{v->v.lists.any{it.id==id && it.tracks.size==2}}}
                                assertEquals(listOf(nextShared.id,firstShared.id,soda.id,local.id),
                                    action.views().single{it.id==id}.tracks.map(Track::id))
                                assertFalse(second.view.value.raw.toString().contains(local.title))
                                assertFalse(second.view.value.raw.toString().contains(soda.id))
                                second.removeList(id)
                                withTimeout(12_000){first.view.first{v->v.lists.none{it.id==id}}}
                                val kept=action.views().single{it.id==id}
                                assertTrue(kept.detached)
                                assertEquals(listOf(soda.id,local.id),kept.tracks.map(Track::id))
                                action.add(id,firstShared)
                                assertEquals(0,first.count.value)
                                assertTrue(second.view.value.lists.none{it.id==id})
                            } finally {l.cancel();r.cancel()}
                        }
                    }
                }
            }
        } finally {root.toFile().deleteRecursively()}
    }
}
