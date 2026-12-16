package com.lxpure.music.core.sync

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LxSyncPlaylistCodecTest {
    private fun song(id: String, title: String = "测试") = buildJsonObject {
        put("id", "wy_" + id)
        put("name", title)
        put("source", "wy")
        put("singer", "歌手")
        put("interval", "03:14")
        put("meta", buildJsonObject {
            put("songId", id)
            put("albumName", "专辑")
            put("unknownOnline", "不可丢失")
        })
    }
    private fun preview(list: List<JsonObject>) = parseLxPreview(buildJsonObject {
        put("futureRoot", "保留")
        put("defaultList", JsonArray(emptyList()))
        put("loveList", JsonArray(list))
        put("userList", JsonArray(listOf(buildJsonObject {
            put("id", "stable-custom")
            put("name", "自建歌单")
            put("futurePlaylist", "保留")
            put("list", JsonArray(list))
        })))
    })
    private fun local(id: String, source: MusicSource = MusicSource.WY, hash: String? = null) =
        Track("arbitrary-local-id", "测试", "歌手", source = source, songmid = id, hash = hash)

    @Test fun preserveRemoteIdentityOrderAndUnknownFields() {
        val view = preview(listOf(song("0012"), song("9999")))
        val target = view.lists.last()
        assertEquals("stable-custom", target.id)
        assertEquals("保留", target.raw?.string("futurePlaylist"))
        assertEquals("保留", view.raw.string("futureRoot"))
        assertEquals(listOf("wy_0012", "wy_9999"), target.importableTracks().map { it.id })
        assertEquals("不可丢失", (target.tracks[0]["meta"] as JsonObject).string("unknownOnline"))
        val batch = planLxAdd(view, target.id, listOf(local("0012"), local("4321"), local("4321")))
        assertEquals(listOf("wy_4321"), batch.items.map { (it as JsonObject).string("id") })
        assertEquals(2, batch.skipped)
        assertEquals(listOf("wy_0012", "wy_9999"), target.tracks.map { it.string("id") })
    }

    @Test fun unsafeNumericIdsAndProviderCanonicalKeys() {
        val big = toLxTrack(local("9007199254740993"))!!
        assertEquals("9007199254740993", (big["meta"] as JsonObject).string("songId"))
        val padded = toLxTrack(local("00042"))!!
        assertEquals("00042", (padded["meta"] as JsonObject).string("songId"))
        assertEquals("17_HASH", toLxTrack(local("17", MusicSource.KG, "HASH"))?.string("id"))
        assertNull(toLxTrack(local("17", MusicSource.KG)))
        assertNull(toLxTrack(local("17", MusicSource.LOCAL)))
        assertNull(toLxTrack(local("17", MusicSource.SODA)))
    }

    @Test fun refusalRatherThanTruncateOversizeOrDuplicate() {
        val limit = preview((1..5000).map { song(it.toString()) })
        assertNull(limit.writtenDataGuard)
        assertTrue(runCatching { planLxAdd(limit, "love", listOf(local("5001"))) }.isFailure)
        val oversize = preview((1..5001).map { song(it.toString()) })
        assertNotNull(oversize.writtenDataGuard)
        assertTrue(runCatching { planLxAdd(oversize, "love", listOf(local("5002"))) }.isFailure)
        val duplicate = preview(listOf(song("1"), song("1", "新名字")))
        assertNotNull(duplicate.writtenDataGuard)
        assertTrue(runCatching { planLxAdd(duplicate, "love", listOf(local("2"))) }.isFailure)
    }

    @Test fun localCoverPathsDoNotLeaveTheDevice() {
        val payload = toLxTrack(local("18").copy(coverUrl = "file:///private/local-artwork.png"))!!
        assertNull((payload["meta"] as JsonObject).string("picUrl"))
        val row = song("18")
        val metadata = buildJsonObject {
            (row["meta"] as JsonObject).forEach { (k, v) -> put(k, v) }
            put("picUrl", "http://credential:secret@remote.test/photo.png")
        }
        assertNull(fromLxTrack(JsonObject(row + ("meta" to metadata)))!!.coverUrl)
    }
}
