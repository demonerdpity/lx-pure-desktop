package com.lxpure.music.core.sync

import com.lxpure.music.domain.model.LibraryLimits
import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Official v2.1.2 list action envelope. Guard information is local only, never sent. */
internal fun lxAction(action: String, data: JsonElement) =
    buildJsonObject { put("action", action); put("data", data) }

internal fun lxStrings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
internal fun lxObjects(values: List<JsonObject>) = JsonArray(values)
internal fun lxMetadata(id: String, name: String) =
    buildJsonObject { put("id", id); put("name", name); put("locationUpdateTime", JsonNull) }

internal fun lxCreate(id: String, name: String) = lxAction("list_create", buildJsonObject {
    put("position", 0); put("listInfos", lxObjects(listOf(lxMetadata(id, name))))
})

internal fun lxTrackAdd(id: String, songs: List<JsonObject>, prepend: Boolean) =
    lxAction("list_music_add", buildJsonObject {
        put("id", id); put("musicInfos", lxObjects(songs))
        put("addMusicLocationType", if (prepend) "top" else "bottom")
    })

internal fun lxTrackRemove(id: String, ids: List<String>) = lxAction("list_music_remove", buildJsonObject {
    put("listId", id); put("ids", lxStrings(ids))
})

internal fun lxMove(listId: String?, position: Int, ids: List<String>) =
    lxAction(if (listId == null) "list_update_position" else "list_music_update_position", buildJsonObject {
        if (listId != null) put("listId", listId)
        put("position", position); put("ids", lxStrings(ids))
    })

internal fun lxList(snapshot: JsonObject, id: String): LxRemoteList? = parseLxPreview(snapshot).lists.find { it.id == id }
internal fun lxUserLists(snapshot: JsonObject): List<JsonObject> = snapshot.array("userList").objects()
internal fun lxTrackIds(list: LxRemoteList): List<String> = list.tracks.map { it.id() }

internal fun LxListPreview.hasCloudContent(): Boolean =
    lists.any { it.id != "default" && it.id != "love" || it.tracks.isNotEmpty() }

/** The fingerprint covers track identities/order and playlist name. Do not erase new peer edits. */
internal fun lxListFingerprint(name: String, ids: List<String>): String =
    MessageDigest.getInstance("SHA-256").digest(JsonArray(listOf(JsonPrimitive(name), lxStrings(ids)))
        .toString().toByteArray(Charsets.UTF_8)).joinToString("") { it.toUByte().toString(16).padStart(2, '0') }

internal sealed interface LxDecision {
    data class Send(val action: JsonObject) : LxDecision
    data object Done : LxDecision
    data class Conflict(val text: String) : LxDecision
}

/** Replay a single local intent against the most recent authoritative server view. */
internal fun planLxDelta(snapshot: JsonObject, action: JsonObject, expected: String?): LxDecision {
    val preview = parseLxPreview(snapshot)
    preview.writtenDataGuard?.let { return LxDecision.Conflict(it) }
    fun list(id: String) = preview.lists.firstOrNull { it.id == id }
    fun conflict(text: String) = LxDecision.Conflict(text)
    val verb = action.string("action")
    val data = action.getValue("data")
    when (verb) {
        "list_create" -> {
            val info = data.obj().array("listInfos").objects().single()
            val existing = list(info.id())
            if (existing != null) {
                return if (existing.name == info.string("name")) LxDecision.Done else conflict("歌单 ID 在另一端已被使用。")
            }
            if (preview.lists.size - 2 >= LibraryLimits.MAX_TOTAL_PLAYLISTS) return conflict("服务器歌单数量已达上限。")
        }
        "list_music_add" -> {
            val input = data.obj()
            val current = list(input.id()) ?: return conflict("服务器上的目标歌单已被删除；本地歌曲未上传。")
            val known = current.tracks.mapTo(hashSetOf()) { it.id() }
            val additions = input.array("musicInfos").objects().filter { known.add(it.id()) }
            if (additions.isEmpty()) return LxDecision.Done
            if (current.tracks.size + additions.size > LibraryLimits.MAX_TRACKS_PER_PLAYLIST) {
                return conflict("服务器歌单曲目已达上限；本地歌曲未上传。")
            }
            return LxDecision.Send(lxTrackAdd(current.id, additions, input.string("addMusicLocationType") == "top"))
        }
        "list_music_remove" -> {
            val input = data.obj()
            val current = list(input.id("listId")) ?: return LxDecision.Done
            val known = current.tracks.mapTo(hashSetOf()) { it.id() }
            val ids = input.array("ids").ids().filter(known::contains)
            return if (ids.isEmpty()) LxDecision.Done else LxDecision.Send(lxTrackRemove(current.id, ids))
        }
        "list_remove" -> {
            val id = (data as JsonArray).ids().single()
            if (id == "default" || id == "love") return conflict("不能删除内置歌单。")
            val current = list(id) ?: return LxDecision.Done
            if (expected != lxListFingerprint(current.name, lxTrackIds(current))) {
                return conflict("另一端已改动待删除的歌单，已保留云端内容。")
            }
        }
        "list_update" -> {
            val info = (data as JsonArray).objects().single()
            val current = list(info.id()) ?: return conflict("另一端已删除待改名的歌单。")
            val name = requireNotNull(info.string("name"))
            if (current.name == name) return LxDecision.Done
            if (expected != current.name) return conflict("另一端也修改了歌单名称，已保留云端名称。")
            // The official server updates known metadata fields as a group. Keep server-owned values.
            val raw = requireNotNull(current.raw)
            return LxDecision.Send(lxAction("list_update",
                lxObjects(listOf(JsonObject(raw.filterKeys { it != "list" } + ("name" to JsonPrimitive(name)))))))
        }
        "list_update_position", "list_music_update_position" -> {
            val input = data.obj()
            val target = if (verb == "list_update_position") null else input.id("listId")
            val before = if (target == null) lxUserLists(snapshot).map { it.id() }
                else lxTrackIds(list(target) ?: return conflict("另一端已删除要排序的歌单。"))
            val ids = input.array("ids").ids()
            if (!before.containsAll(ids)) return conflict("另一端已删除要移动的项目。")
            val after = moveAt(before, input.position(), ids) { it }
            if (after == before) return LxDecision.Done
            if (expected != lxListFingerprint(target.orEmpty(), before)) {
                return conflict("另一端也改变了排序或列表成员，已保留云端顺序。")
            }
        }
        else -> return conflict("未发送无法保证安全的同步操作。")
    }
    return LxDecision.Send(action)
}

/** Apply the official action to our view, preserving unrelated and unrecognized JSON fields. */
internal fun applyLxDelta(snapshot: JsonObject, delta: JsonObject): JsonObject {
    val verb = delta.string("action") ?: failDelta()
    val data = delta["data"] ?: failDelta()
    if (verb == "list_data_overwrite") {
        // Official peers can explicitly replace their data. Receive it; never send it.
        return data.obj().also { parseLxPreview(it) }
    }
    val root = snapshot.toMutableMap()
    val user = lxUserLists(snapshot).toMutableList()
    fun songs(id: String): List<JsonObject> = when (id) {
        "default" -> JsonObject(root).array("defaultList").objects()
        "love" -> JsonObject(root).array("loveList").objects()
        else -> user.firstOrNull { it.id() == id }?.array("list")?.objects().orEmpty()
    }
    fun setSongs(id: String, values: List<JsonObject>) {
        when (id) {
            "default", "love" -> root[if (id == "default") "defaultList" else "loveList"] = lxObjects(values)
            else -> {
                val index = user.indexOfFirst { it.id() == id }
                if (index >= 0) user[index] = JsonObject(user[index] + ("list" to lxObjects(values)))
            }
        }
    }
    fun add(id: String, added: List<JsonObject>, prepend: Boolean) {
        val old = songs(id)
        val seen = old.mapTo(hashSetOf()) { it.id() }
        val unique = added.filter { seen.add(it.id()) }
        setSongs(id, if (prepend) unique + old else old + unique)
    }
    when (verb) {
        "list_create" -> {
            val input = data.obj()
            val pos = input.position()
            // Official server inserts each new item at the same offset.
            for (row in input.array("listInfos").objects()) {
                val id = row.id()
                if (id in setOf("default", "love", "temp")) failDelta()
                if (user.none { it.id() == id }) {
                    user.add(if (pos < 0 || pos >= user.size) user.size else pos,
                        JsonObject(row + ("list" to JsonArray(emptyList()))))
                }
            }
        }
        "list_remove" -> {
            val ids = (data as? JsonArray ?: failDelta()).ids().toSet()
            user.removeAll { it.id() in ids }
        }
        "list_update" -> {
            for (row in (data as? JsonArray ?: failDelta()).objects()) {
                val idx = user.indexOfFirst { it.id() == row.id() }
                if (idx >= 0) user[idx] = JsonObject(user[idx] + row.filterKeys { it != "list" })
            }
        }
        "list_update_position" -> {
            val input = data.obj()
            val reordered = moveAt(user, input.position(), input.array("ids").ids(), JsonObject::id)
            user.clear(); user.addAll(reordered)
        }
        "list_music_add" -> {
            val input = data.obj()
            add(input.id(), input.array("musicInfos").objects(), input.string("addMusicLocationType") == "top")
        }
        "list_music_remove" -> {
            val input = data.obj()
            val id = input.id("listId")
            val gone = input.array("ids").ids().toHashSet()
            setSongs(id, songs(id).filterNot { it.id() in gone })
        }
        "list_music_move" -> {
            val input = data.obj()
            val from = input.id("fromId")
            val moved = input.array("musicInfos").objects()
            val ids = moved.mapTo(hashSetOf()) { it.id() }
            setSongs(from, songs(from).filterNot { it.id() in ids })
            add(input.id("toId"), moved, input.string("addMusicLocationType") == "top")
        }
        "list_music_update" -> {
            val updates = (data as? JsonArray ?: failDelta()).objects()
            for ((id, rows) in updates.groupBy { it.id() }) {
                val byTrack = rows.map { it["musicInfo"].obj() }.associateBy { it.id() }
                setSongs(id, songs(id).map { old -> byTrack[old.id()]?.let { JsonObject(old + it) } ?: old })
            }
        }
        "list_music_update_position" -> {
            val input = data.obj()
            val id = input.id("listId")
            setSongs(id, moveAt(songs(id), input.position(), input.array("ids").ids(), JsonObject::id))
        }
        "list_music_overwrite" -> {
            val input = data.obj()
            setSongs(input.id("listId"), input.array("musicInfos").objects())
        }
        "list_music_clear" -> (data as? JsonArray ?: failDelta()).ids().forEach { setSongs(it, emptyList()) }
        else -> failDelta()
    }
    root["userList"] = lxObjects(user)
    return JsonObject(root)
}

private fun failDelta(): Nothing = throw LxSyncException("无法识别同步增量，已暂停以保护歌单。")
private fun JsonElement?.obj(): JsonObject = this as? JsonObject ?: failDelta()
private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: failDelta()
private fun JsonArray.objects(): List<JsonObject> = map { it.obj() }
private fun JsonArray.ids(): List<String> = map {
    (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: failDelta()
}
private fun JsonObject.id(): String = id("id")
private fun JsonObject.id(key: String): String = string(key)?.takeIf { it.isNotBlank() && it.length <= 512 } ?: failDelta()
private fun JsonObject.position(): Int = (this["position"] as? JsonPrimitive)?.intOrNull ?: failDelta()
private fun <T> moveAt(list: List<T>, position: Int, ids: List<String>, key: (T) -> String): List<T> {
    val byId = list.associateBy(key)
    val moved = ids.distinct().mapNotNull(byId::get)
    val movedIds = moved.mapTo(hashSetOf(), key)
    val remaining = list.filterNot { key(it) in movedIds }
    val index = when {
        position < 0 -> (remaining.size + position).coerceAtLeast(0)
        else -> position.coerceAtMost(remaining.size)
    }
    return remaining.take(index) + moved + remaining.drop(index)
}
