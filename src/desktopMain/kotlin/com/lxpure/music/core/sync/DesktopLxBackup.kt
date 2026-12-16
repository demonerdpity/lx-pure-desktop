package com.lxpure.music.core.sync

import com.lxpure.music.domain.model.LibraryLimits
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Playlist-only adapters for the upstream playListPart_v2 and playList_v2 exports. */
internal data class LxBackupList(val sourceId:String,val name:String,val songs:List<JsonObject>)
internal data class LxBackupPreview(val lists:List<LxBackupList>,val skippedTracks:Int) {
    val songCount:Int get()=lists.sumOf { it.songs.size }
}
internal data class LxBackupResult(val created:List<String>,val alreadyPresent:Int)

private const val BACKUP_BYTES=8*1024*1024
private const val NESTING_LIMIT=32
private const val MAX_BACKUP_ROWS=15_000

internal fun readLxPlaylistBackup(path:Path):LxBackupPreview {
    val original=readBoundedFile(path,BACKUP_BYTES.toLong())
        ?: throw LxSyncException("没有找到选中的歌单备份。")
    val raw=try {
        if(original.size>=2 && original[0]==0x1f.toByte() && original[1]==0x8b.toByte()) {
            GZIPInputStream(ByteArrayInputStream(original)).use { it.readNBytes(BACKUP_BYTES+1) }
        } else original
    } catch (_:java.io.IOException) {
        throw LxSyncException("歌单备份已损坏，未导入任何内容。")
    }
    if(raw.size>BACKUP_BYTES) throw LxSyncException("解压后的歌单备份超过 8 MB。")
    val text=try { raw.decodeToString(throwOnInvalidSequence=true).removePrefix("\ufeff") }
        catch (_:java.nio.charset.CharacterCodingException) { throw LxSyncException("歌单备份不是有效的 UTF-8。") }
    return parseLxPlaylistBackup(text)
}

internal fun parseLxPlaylistBackup(text:String):LxBackupPreview {
    fun invalid():Nothing=throw LxSyncException("不支持这个备份格式。请选择洛雪 v2 的歌单导出（.lxmc 或 .json），不要选择设置或全量备份。")
    var depth=0
    var quoted=false
    var backslash=false
    // Enforce a resource bound before handing untrusted nested input to the JSON decoder.
    for(c in text) {
        when {
            backslash -> backslash=false
            quoted && c=='\\' -> backslash=true
            c=='"' -> quoted=!quoted
            !quoted && (c=='{' || c=='[') -> if(++depth>NESTING_LIMIT) invalid()
            !quoted && (c=='}' || c==']') -> if(--depth<0) invalid()
        }
    }
    val root=try { Json.parseToJsonElement(text) as? JsonObject ?: invalid() }
    catch (_:IllegalArgumentException) { invalid() }
    val rows=when(root.string("type")) {
        "playListPart_v2" -> listOf(root["data"] as? JsonObject ?: invalid())
        "playList_v2" -> (root["data"] as? JsonArray ?: invalid()).map { it as? JsonObject ?: invalid() }
        else -> invalid()
    }
    if(rows.isEmpty() || rows.size>LibraryLimits.MAX_TOTAL_PLAYLISTS+2)
        throw LxSyncException("歌单备份超过可导入数量或没有任何歌单。")
    var skipped=0
    var totalRows=0
    val lists=rows.mapNotNull { list ->
        val id=list.string("id")?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) } ?: invalid()
        val title=(list.string("name") ?: "").replace(Regex("\\p{Cc}+")," ").trim().take(120).ifBlank {
            when(id) {"default" -> "试听列表";"love" -> "我的收藏";else -> "导入的歌单"}
        }
        val tracks=list["list"] as? JsonArray ?: invalid()
        if(tracks.size>LibraryLimits.MAX_TRACKS_PER_PLAYLIST)
            throw LxSyncException("单个备份歌单不能超过 5000 首；未导入任何内容。")
        totalRows+=tracks.size
        if(totalRows>MAX_BACKUP_ROWS)
            throw LxSyncException("一个备份最多导入 15000 首；可从洛雪分批导出歌单。")
        val known=hashSetOf<String>()
        val songs=tracks.mapNotNull { row ->
            val original=row as? JsonObject
            val track=original?.let(::fromLxTrack)
            // Allow only fields understood by the client, no file paths, alternate URLs or settings.
            // A signed or query-bearing cover URL should never be sent to another device via import.
            val cover=track?.coverUrl?.toHttpUrlOrNull()?.takeIf {
                it.isHttps && it.query==null && it.fragment==null
            }?.toString()
            val clean=track?.takeIf { it.songmid.none { c -> c.isISOControl() || c=='/' || c=='\\' || c==':' } }
                ?.copy(coverUrl=cover)?.let(::toLxTrack)
                ?.takeIf { known.add(requireNotNull(it.string("id"))) }
            if(clean==null) skipped++
            clean
        }
        if(songs.isEmpty() && (tracks.isNotEmpty() || id=="default" || id=="love")) null
        else LxBackupList(id,title,songs)
    }
    if(lists.isEmpty()) throw LxSyncException("没有可导入的歌单或曲目。本地文件及无法识别的曲目不会导入。")
    return LxBackupPreview(lists,skipped)
}
