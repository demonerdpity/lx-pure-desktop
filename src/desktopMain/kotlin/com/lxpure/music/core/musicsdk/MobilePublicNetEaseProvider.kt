package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl

/** The mobile 1.1.19 track decoder and parameters, with first-party public HTTPS metadata. */
internal class MobilePublicNetEaseProvider(private val transport:MobilePublicTransport=MobilePublicTransport()) {
    private val json=Json{ignoreUnknownKeys=true;isLenient=true}
    val leaderboards: List<LeaderboardItem> = listOf(
        LeaderboardItem("wy_bsb", "19723756", "飙升榜", "每日更新 · 网易云", MusicSource.WY, 0xFFF43F5E),
        LeaderboardItem("wy_rgb", "3778678", "热歌榜", "全站热门 · 网易云", MusicSource.WY, 0xFFFB7185),
        LeaderboardItem("wy_xgb", "3779629", "新歌榜", "近期新曲 · 网易云", MusicSource.WY, 0xFF38BDF8),
        LeaderboardItem("wy_ycb", "2884035", "原创榜", "独立原创 · 网易云", MusicSource.WY, 0xFFA855F7),
        LeaderboardItem("wy_dyb", "2250011882", "抖音热歌榜", "潮流爆款 · 网易云", MusicSource.WY, 0xFFEC4899),
        LeaderboardItem("wy_scb", "991319590", "说唱榜", "中文说唱 · 网易云", MusicSource.WY, 0xFFF59E0B),
        LeaderboardItem("wy_dy", "1978921795", "电音榜", "节拍律动 · 网易云", MusicSource.WY, 0xFF06B6D4),
        LeaderboardItem("wy_gd", "71384707", "古典榜", "经典器乐 · 网易云", MusicSource.WY, 0xFF6366F1)
    )


    suspend fun search(query:String,page:Int=1,limit:Int=25):List<Track> {
        val term=query.trim().takeIf{it.isNotBlank() && it.length<=120 && it.none(Char::isISOControl)}?:return emptyList()
        require(page in 1..50 && limit in 1..35)
        return read("/api/search/get",listOf("s" to term,"type" to "1","limit" to limit.toString(),
            "offset" to ((page-1)*limit).toString(),"total" to "true"))
            .get("result").asJsonObjectOrNull()?.get("songs").asJsonArrayOrNull().orEmpty()
            .take(limit).mapNotNull{it.asJsonObjectOrNull()?.let(::parsePublicSong)}.distinctBy(Track::id)
    }

    suspend fun getHotPlaylists(page:Int=1,limit:Int=20):List<OnlinePlaylist> {
        require(page in 1..50 && limit in 1..25)
        return read("/api/playlist/list",listOf("cat" to "全部","order" to "hot",
            "limit" to limit.toString(),"offset" to ((page-1)*limit).toString(),"total" to "true"))
            .get("playlists").asJsonArrayOrNull().orEmpty().take(limit)
            .mapNotNull{it.asJsonObjectOrNull()?.let(::playlistMeta)}.distinctBy(OnlinePlaylist::id)
    }

    suspend fun getPlaylistDetail(id:String):MobilePlaylistDetail {
        require(validId(id)){"无法识别网易云歌单 ID。"}
        val public=read("/api/playlist/detail",listOf("id" to id))
        val result=(public["playlist"] ?: public["result"]).asJsonObjectOrNull()
            ?:error("网易云没有返回公开歌单。")
        val playlist=playlistMeta(result)?:error("无法读取网易云歌单。")
        val raw=result["tracks"].asJsonArrayOrNull().orEmpty()
        require(raw.size<=LibraryLimits.MAX_TRACKS_PER_PLAYLIST) {"歌单曲目超过允许的上限。"}
        val tracks=raw.mapNotNull{it.asJsonObjectOrNull()?.let(::parsePublicSong)}.distinctBy(Track::id)
        require(playlist.trackCount<=raw.size && tracks.isNotEmpty()){"网易云没有返回完整曲目，未导入任何内容。"}
        return MobilePlaylistDetail(playlist.copy(trackCount=tracks.size),tracks)
    }

    suspend fun getAlbumDetail(albumId:String):MobilePlaylistDetail? {
        val id=albumId.trim().takeIf{it.matches(Regex("[0-9]+"))}?:return null
        val root=read("/api/album/$id",emptyList())
        val album=root["album"].asJsonObjectOrNull()?:return null
        val name=FormatUtils.decodeHtml(album["name"].asStringOrNull()).takeIf{it.isNotBlank()}?:return null
        val albumCover=album["picUrl"].asStringOrNull().orEmpty().replace("http://","https://")
        val tracks=root["songs"].asJsonArrayOrNull().orEmpty()
            .mapNotNull{it.asJsonObjectOrNull()?.let{song->
                parseSongObj(normalizeSongKeys(song),song["privilege"].asJsonObjectOrNull())?.let{parsed->
                    parsed.copy(
                        album=parsed.album.ifBlank{name},
                        albumId=parsed.albumId?.takeIf(String::isNotBlank)?:id,
                        coverUrl=parsed.coverUrl?.takeIf(String::isNotBlank)?:albumCover.takeIf(String::isNotBlank)
                    )
                }
            }}
            .distinctBy(Track::id)
        val playlist=OnlinePlaylist(id=id,name=name,
            coverUrl=albumCover,
            author=album["artist"].asJsonObjectOrNull()?.get("name").asStringOrNull().orEmpty(),
            playCount="",
            description=FormatUtils.decodeHtml(album["description"].asStringOrNull()),
            trackCount=tracks.size,source=MusicSource.WY)
        return MobilePlaylistDetail(playlist,tracks)
    }

    private fun normalizeSongKeys(item:JsonObject):JsonObject {
        val original=item.toMutableMap()
        listOf("ar" to "artists","al" to "album","dt" to "duration","l" to "lMusic","h" to "hMusic")
            .forEach{(mobile,web)->if(mobile !in original)item[web]?.let{original[mobile]=it}}
        return JsonObject(original)
    }

    private fun playlistMeta(item:JsonObject):OnlinePlaylist? {
        val id=item["id"].asStringOrNull()?.takeIf(::validId)?:return null
        return OnlinePlaylist(id,name=item["name"].asStringOrNull().orEmpty(),
            coverUrl=item["coverImgUrl"].asStringOrNull().orEmpty().replace("http://","https://"),
            author=item["creator"].asJsonObjectOrNull()?.get("nickname").asStringOrNull().orEmpty(),
            playCount=FormatUtils.formatPlayCount(item["playCount"].asLongOrNull()?:0L),
            description=item["description"].asStringOrNull().orEmpty(),
            trackCount=item["trackCount"].asIntOrNull()?:0,source=MusicSource.WY)
    }

    private fun parsePublicSong(item:JsonObject):Track? {
        if(item["id"].asStringOrNull()?.let(::validId)!=true)return null
        // Public web JSON spells the same metadata differently from Android's EAPI response.
        return parseSongObj(normalizeSongKeys(item),item["privilege"].asJsonObjectOrNull())
    }

    private suspend fun read(path:String,params:List<Pair<String,String>>):JsonObject {
        val endpoint=("https://music.163.com"+path).toHttpUrl().newBuilder().apply{
            params.forEach{(name,value)->addQueryParameter(name,value)}
        }.build().toString()
        val text=transport.read(endpoint)?:error("网易云未返回公开音乐数据。")
        val root=json.parseToJsonElement(text).asJsonObjectOrNull()
            ?:error("网易云未返回可读取的数据。")
        require(root["code"].asIntOrNull()==200){"网易云没有开放这项内容。"}
        return root
    }
    private fun validId(id:String)=id.matches(Regex("[1-9][0-9]{0,18}"))

    internal fun parseSongObj(item: JsonObject, privilege: JsonObject?): Track? {
        val id = item["id"].asStringOrNull() ?: return null
        val name = item["name"].asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val artistList = item["ar"].asJsonArrayOrNull()
            ?.mapNotNull { it.asJsonObjectOrNull()?.get("name").asNonBlankStringOrNull() }
            .orEmpty()
        val artists = artistList
            .joinToString(" / ")
            .ifBlank { "未知歌手" }
        val albumObj = item["al"].asJsonObjectOrNull()
        val albumName = albumObj?.get("name").asStringOrNull().orEmpty()
        val albumId = albumObj?.get("id").asStringOrNull()
        val coverUrl = albumObj?.get("picUrl").asStringOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.replace("http://", "https://")
        val durationMs = item["dt"].asLongOrNull() ?: 0L

        val qualities = mutableListOf<QualityInfo>()
        val maxBrLevel = privilege?.get("maxBrLevel").asStringOrNull()
        val maxBr = privilege?.get("maxbr").asIntOrNull() ?: 320000

        qualities.add(
            QualityInfo(
                "128k",
                FormatUtils.formatSize(item["l"].asJsonObjectOrNull()?.get("size").asLongOrNull() ?: 0L)
            )
        )
        if (maxBr >= 320000) {
            qualities.add(
                QualityInfo(
                    "320k",
                    FormatUtils.formatSize(item["h"].asJsonObjectOrNull()?.get("size").asLongOrNull() ?: 0L)
                )
            )
        }
        if (maxBr >= 999000) {
            qualities.add(
                QualityInfo(
                    "flac",
                    FormatUtils.formatSize(item["sq"].asJsonObjectOrNull()?.get("size").asLongOrNull() ?: 0L)
                )
            )
        }
        if (maxBrLevel == "hires") {
            qualities.add(
                QualityInfo(
                    "flac24bit",
                    FormatUtils.formatSize(item["hr"].asJsonObjectOrNull()?.get("size").asLongOrNull() ?: 0L)
                )
            )
        }

        return Track(
            id = "wy_$id",
            title = name,
            artist = artists,
            album = albumName,
            source = MusicSource.WY,
            songmid = id,
            durationMs = durationMs,
            coverUrl = coverUrl,
            albumId = albumId,
            qualities = qualities,
            artistNames = artistList
        )
    }

}
