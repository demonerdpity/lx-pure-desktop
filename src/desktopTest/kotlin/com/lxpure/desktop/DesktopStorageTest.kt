package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class DesktopStorageTest {
    @Test fun cleanupDeletesOnlyIdleTemporaryAudioWhileTheCurrentTrackContinues()=runBlocking {
        val profile=Files.createTempDirectory("lx-storage-fixture").toRealPath()
        try {
            val staging=Files.createDirectory(profile.resolve("staged"))
            val active=Files.copy(Path.of("build/native/24-bit-fixture.flac"),staging.resolve("playing-active.audio"))
            val stale=Files.write(staging.resolve("playing-stale.audio"),ByteArray(405) { 7 })
            val unrelated=Files.write(staging.resolve("unrelated.audio"),ByteArray(37) {9})
            val saved=Files.write(profile.resolve("offline-synthetic.audio"),ByteArray(44) {3})
            val script=DesktopScript("isolated", """
                /** @name 合成音源 */
                lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/proof.flac';});
                lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}}});
            """.trimIndent(),setOf("audio.synthetic.example"))
            val row=Track("wy_storage_fixture","合成缓存验收","隔离",source=MusicSource.WY,songmid="storage_fixture")
            DesktopSession(silent=true,scripts={listOf(script)},stage={active}).use { play ->
                play.playRows(listOf(row),0).join()
                assertTrue(play.state.value.isPlaying,play.notice.value)
                val before=play.inspectTemporaryAudio(staging)
                assertEquals(Files.size(active)+405L,before.bytes)
                val deleted=play.inspectTemporaryAudio(staging,clear=true)
                assertEquals(1,deleted.removed)
                assertEquals(405L,deleted.freed)
                assertEquals(0,deleted.failed)
                assertFalse(Files.exists(stale))
                assertTrue(Files.isRegularFile(active))
                assertContentEquals(ByteArray(37) {9},Files.readAllBytes(unrelated))
                assertContentEquals(ByteArray(44) {3},Files.readAllBytes(saved))
                assertTrue(play.state.value.isPlaying)
                withTimeout(4000) {while(play.progress.value.positionMs<500) delay(50)}
            }
        } finally { profile.toFile().deleteRecursively() }
    }
}
