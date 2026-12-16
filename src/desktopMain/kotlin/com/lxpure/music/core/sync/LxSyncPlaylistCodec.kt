package com.lxpure.music.core.sync

import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class LxRemoteList(
    val id: String,
    val name: String,
    val tracks: List<JsonObject>,
    val raw: JsonObject? = null
) {
    fun importableTracks(): List<Track> = tracks.mapNotNull(::fromLxTrack)
}

internal data class LxListPreview(
    val lists: List<LxRemoteList>,
    val writtenDataGuard: String?,
    val raw: JsonObject
)

internal fun parseLxPreview(snapshot: JsonObject): LxListPreview {
    fun array(parent: JsonObject, key: String): JsonArray = parent[key] as? JsonArray
        ?: throw LxSyncException("服务器响应缺少有效的歌单字段。")
    fun songs(parent: JsonObject, key: String): List<JsonObject> =
        array(parent, key).map { row ->
            (row as? JsonObject)?.takeIf { !it.string("id").isNullOrEmpty() }
                ?: throw LxSyncException("服务器歌单包含缺少 ID 的歌曲，不能安全使用。")
        }

    val all = buildList {
        add(LxRemoteList("default", "试听列表", songs(snapshot, "defaultList")))
        add(LxRemoteList("love", "我的收藏", songs(snapshot, "loveList")))
        array(snapshot, "userList").forEach { row ->
            val item = row as? JsonObject ?: throw LxSyncException("服务器返回了不支持的歌单格式。")
            val id = item.string("id")?.takeIf { it.isNotBlank() && it.length <= 256 && it != "temp" }
                ?: throw LxSyncException("服务器歌单缺少有效的 ID。")
            add(LxRemoteList(id, item.string("name").orEmpty().take(140).ifBlank { "未命名歌单" }, songs(item, "list"), item))
        }
    }
    val guard = when {
        all.size - 2 > LibraryLimits.MAX_TOTAL_PLAYLISTS ->
            "服务器自建歌单超过 200 个，已禁止上传。"
        all.any { it.tracks.size > LibraryLimits.MAX_TRACKS_PER_PLAYLIST } ->
            "服务器有歌单超过 5000 首，已禁止上传。"
        all.map { it.id }.toSet().size != all.size ||
            all.any { it.tracks.map { t -> t.string("id") }.toSet().size != it.tracks.size } ->
            "服务器数据含重复 ID，已禁止上传；不会自动去重。"
        else -> null
    }
    return LxListPreview(all, guard, snapshot)
}

internal data class LxAddBatch(val listId: String, val items: JsonArray, val skipped: Int)

internal fun planLxAdd(preview: LxListPreview, listId: String, tracks: List<Track>): LxAddBatch {
    preview.writtenDataGuard?.let { throw LxSyncException(it) }
    val list = preview.lists.firstOrNull { it.id == listId }
        ?: throw LxSyncException("选中的歌单已不存在，请重新读取。")
    val seen = list.tracks.mapNotNull { it.string("id") }.toMutableSet()
    val items = tracks.mapNotNull { toLxTrack(it)?.takeIf { song -> seen.add(song.string("id")!!) } }
    if (items.size > 200) throw LxSyncException("一次最多可上传 200 首；这次没有上传。")
    if (items.size + list.tracks.size > LibraryLimits.MAX_TRACKS_PER_PLAYLIST) {
        throw LxSyncException("添加后会超过 5000 首，已取消上传。")
    }
    return LxAddBatch(listId, JsonArray(items), tracks.size - items.size)
}

private val supportedSources = setOf(MusicSource.WY, MusicSource.TX, MusicSource.KW, MusicSource.KG, MusicSource.MG)
private fun scalar(value: JsonElement?): String? = (value as? JsonPrimitive)?.contentOrNull

private fun pictureUrl(value: String?): String? {
    val raw = value?.takeIf { it.length <= 4096 } ?: return null
    val parsed = raw.toHttpUrlOrNull() ?: return null
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    return parsed.toString()
}

internal fun fromLxTrack(row: JsonObject): Track? {
    val source = supportedSources.firstOrNull { it.code == row.string("source") } ?: return null
    val meta = row["meta"] as? JsonObject ?: return null
    val id = row.string("id")?.takeIf { it.length in 1..512 } ?: return null
    val songId = scalar(meta["songId"])?.takeIf { it.length in 1..512 } ?: return null
    val title = row.string("name")?.takeIf { it.length in 1..512 } ?: return null
    val duration = row.string("interval")?.split(":")?.takeIf { it.size in 2..3 }
        ?.map { it.toLongOrNull()?.takeIf { part -> part in 0..10000 } ?: return@map 0L }
        ?.fold(0L) { result, part -> result * 60 + part }?.times(1000) ?: 0L
    val qualities = (meta["qualitys"] as? JsonArray)?.take(16)?.mapNotNull { element ->
        val q = element as? JsonObject ?: return@mapNotNull null
        QualityInfo(q.string("type")?.take(32)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null,
            scalar(q["size"]).orEmpty().take(64), q.string("hash")?.take(128))
    }.orEmpty()
    return Track(
        id = id, title = title, artist = row.string("singer").orEmpty().take(512),
        album = meta.string("albumName").orEmpty().take(512), source = source, songmid = songId,
        durationMs = duration, coverUrl = pictureUrl(meta.string("picUrl")),
        albumId = scalar(meta["albumId"])?.take(512), albumMid = meta.string("albumMid")?.take(512),
        hash = meta.string("hash")?.take(128), strMediaMid = meta.string("strMediaMid")?.take(512),
        songId = scalar(meta["id"])?.take(512), qualities = qualities
    )
}

internal fun toLxTrack(track: Track): JsonObject? {
    if (track.isLocal || track.source !in supportedSources || track.songmid.isBlank() ||
        track.songmid.length > 512 || track.title.isBlank() || track.title.length > 512
    ) return null
    val songId = track.songmid
    val id = when (track.source) {
        MusicSource.KG -> {
            val hash = track.hash?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
            songId + "_" + hash
        }
        else -> track.source.code + "_" + songId
    }
    val sourceFields = track.toLxMusicInfoJson()["meta"] as JsonObject
    val meta = buildJsonObject {
        // The desktop list format differs from the custom-source script envelope.
        val safeNumber = songId.toLongOrNull()?.takeIf { it in 0L..9_007_199_254_740_991L && it.toString() == songId }
        if (track.source == MusicSource.WY && safeNumber != null) put("songId", safeNumber)
        else put("songId", songId)
        put("albumName", track.album.take(512))
        put("picUrl", pictureUrl(track.coverUrl)?.let(::JsonPrimitive) ?: JsonNull)
        track.albumId?.let { put("albumId", it.take(512)) }
        val qualitys = (sourceFields["qualitys"] as? JsonArray)?.take(16).orEmpty()
        put("qualitys", JsonArray(qualitys))
        val supportedKeys = qualitys.mapNotNull { (it as? JsonObject)?.string("type") }.toSet()
        val original = sourceFields["_qualitys"] as? JsonObject
        put("_qualitys", JsonObject(original.orEmpty().filterKeys { it in supportedKeys }))
        when (track.source) {
            MusicSource.TX -> {
                track.strMediaMid?.let { put("strMediaMid", it.take(512)) }
                track.albumMid?.let { put("albumMid", it.take(512)) }
                track.songId?.toLongOrNull()?.let { put("id", it) }
            }
            MusicSource.KG -> put("hash", track.hash!!)
            MusicSource.MG -> put("copyrightId", songId)
            else -> Unit
        }
    }
    return buildJsonObject {
        put("id", id)
        put("name", track.title)
        put("singer", track.artist.take(512))
        put("source", track.source.code)
        put("interval", track.formattedDuration.ifBlank { null }?.let(::JsonPrimitive) ?: JsonNull)
        put("meta", meta)
    }
}
