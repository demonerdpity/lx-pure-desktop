package com.lxpure.music.core.sync

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import kotlin.test.*
import org.junit.Assume.assumeTrue

class DesktopLxBackupTest {
    private fun codec(id:Int)=buildJsonObject {
        put("id","wy_"+id);put("name","合成曲 "+id);put("singer","示例")
        put("source","wy");put("interval","02:04")
        put("meta",buildJsonObject {
            put("songId",id);put("albumName","虚构专辑")
            put("picUrl","https://art.fixture.example/a.jpg?test=discard")
            put("token","fixture-unused-setting")
        })
    }
    private fun local()=buildJsonObject {
        put("id","local_synthetic");put("source","local");put("name","合成私人本地曲")
        put("meta",buildJsonObject { put("songId","not-a-network-uri");put("filePath","fixture-only") })
    }
    private fun row(id:String,name:String,vararg tracks:JsonObject)=buildJsonObject {
        put("id",id);put("name",name);put("list",lxObjects(tracks.toList()))
    }
    private fun file(root:Path,name:String,type:String,payload:JsonElement,gzip:Boolean=false):Path {
        val path=root.resolve(name)
        val value=buildJsonObject { put("type",type);put("data",payload) }.toString()
        if(gzip) GZIPOutputStream(Files.newOutputStream(path)).use { it.write(value.encodeToByteArray()) }
        else Files.writeString(path,value)
        return path
    }
    private suspend fun sandbox(block:suspend(Path)->Unit) {
        val folder=Files.createTempDirectory("lx-playlist-backup-proof")
        try { block(folder) } finally { folder.toFile().deleteRecursively() }
    }

    @Test fun officialGzipSingleAndJsonAllAreBoundedAndIgnoreNonMusicFields()=runBlocking {
        sandbox { p ->
            val gzip=file(p,"合成歌单.lxmc","playListPart_v2",row("synthetic","迁移测试",codec(635),local(),codec(635),codec(638)),true)
            val preview=readLxPlaylistBackup(gzip)
            assertEquals(listOf("迁移测试"),preview.lists.map { it.name })
            assertEquals(2,preview.songCount)
            assertEquals(2,preview.skippedTracks)
            assertEquals(listOf("wy_635","wy_638"),preview.lists.single().songs.map { it.string("id") })
            assertTrue(preview.lists.single().songs.none { it.toString().contains("fixture-only") ||
                it.toString().contains("fixture-unused-setting") || it.toString().contains("?test") })
            val all=file(p,"all.json","playList_v2",lxObjects(listOf(row("default","",codec(637)),row("existing","歌单",codec(639)))))
            assertEquals(listOf("试听列表","歌单"),readLxPlaylistBackup(all).lists.map { it.name })
            val setting=file(p,"settings.json","allData_v2",row("ignored","应拒绝混合备份",codec(638)))
            assertFailsWith<LxSyncException> { readLxPlaylistBackup(setting) }
            assertFailsWith<LxSyncException> { parseLxPlaylistBackup("[".repeat(33)+"0"+"]".repeat(33)) }
            val large=p.resolve("large.lxmc")
            GZIPOutputStream(Files.newOutputStream(large)).use { stream ->
                repeat(9) { stream.write(ByteArray(1024*1024)) }
            }
            assertFailsWith<LxSyncException> { readLxPlaylistBackup(large) }
        }
    }

    @Test fun importingMakesOrderedCopiesOnceAndNeverEditsAnExistingList()=runBlocking {
        sandbox { p ->
            val ledger=DesktopLxLedger(p.resolve("profile"))
            val old=ledger.create("同名的现有歌单")
            val proposed=readLxPlaylistBackup(file(p,"import.json","playList_v2",lxObjects(listOf(
                row(old,"同名的现有歌单",codec(621),codec(620)),row("synthetic-other","第二个",codec(629))
            ))))
            assertEquals(listOf(old),ledger.view.value.lists.drop(2).map { it.id })
            val import=ledger.importBackup(proposed)
            assertEquals(2,import.created.size)
            assertEquals(listOf("同名的现有歌单","第二个"),ledger.view.value.lists.drop(2).take(2).map { it.name })
            assertEquals(listOf("wy_621","wy_620"),lxTrackIds(ledger.view.value.lists.single { it.id==import.created.first() }))
            assertTrue(ledger.view.value.lists.single { it.id==old }.tracks.isEmpty())
            val reopened=DesktopLxLedger(p.resolve("profile"))
            assertEquals(LxBackupResult(emptyList(),2),reopened.importBackup(proposed))
            assertEquals(3,reopened.view.value.lists.size-2)
        }
    }

    @Test fun actualSyncSendsOnlyCreateAndAddsToAnIndependentOfficialPeer()=runBlocking {
        val endpoint=System.getenv("LX_FIXTURE_URL")
        assumeTrue(endpoint=="http://127.0.0.1:19527")
        sandbox { p ->
            val a=DesktopLxLedger(p.resolve("a"));val b=DesktopLxLedger(p.resolve("b"))
            val wire=LxSyncClient(allowInsecureLoopbackForTests=true)
            val device=wire.pair(requireNotNull(endpoint),"fixture-only-0195")
            val peer=wire.pair(endpoint,"fixture-only-0195")
            val synthetic="synthetic-backup-"+UUID.randomUUID().toString()
            val preview=readLxPlaylistBackup(file(p,"合成.lxmc","playListPart_v2",row(synthetic,synthetic,codec(629),codec(625)),true))
            wire.open(device,liveUpdates=true).use { sender ->
                wire.open(peer,liveUpdates=true).use { receiver ->
                    coroutineScope {
                        val first=launch { runLxAutoSession(device.serverId,sender,a) {} }
                        val second=launch { runLxAutoSession(peer.serverId,receiver,b) {} }
                        try {
                            val newId=a.importBackup(preview).created.single()
                            val sync=withTimeout(9000) { b.view.first { view -> view.lists.any {
                                it.id==newId && lxTrackIds(it)==listOf("wy_629","wy_625")
                            } } }
                            assertEquals(synthetic,sync.lists.single { it.id==newId }.name)
                            assertEquals(LxBackupResult(emptyList(),1),a.importBackup(preview))
                            b.removeList(newId)
                            withTimeout(9000) { a.view.first { v -> v.lists.none { it.id==newId } } }
                        } finally { first.cancel();second.cancel() }
                    }
                }
            }
        }
    }
}
