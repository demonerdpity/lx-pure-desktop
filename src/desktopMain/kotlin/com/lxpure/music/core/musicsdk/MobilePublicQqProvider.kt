package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.userapi.LxCrypto
import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl

internal data class MobilePlaylistDetail(val playlist:OnlinePlaylist,val tracks:List<Track>,val hasMore:Boolean=false,val rawCount:Int=tracks.size)

/** Android 1.1.19 QQ discovery and track parser. Only the verified anonymous operations are exposed. */
internal class MobilePublicQqProvider(private val transport:MobilePublicTransport=MobilePublicTransport()) {
    private val json=Json {ignoreUnknownKeys=true;isLenient=true}
    val leaderboards: List<LeaderboardItem> = listOf(
        LeaderboardItem("tx_lxb", "4", "流行指数榜", "实时飙升 · QQ", MusicSource.TX, 0xFF10B981),
        LeaderboardItem("tx_rgb", "26", "热歌榜", "全网热门 · QQ", MusicSource.TX, 0xFF14B8A6),
        LeaderboardItem("tx_xgb", "27", "新歌榜", "最新发行 · QQ", MusicSource.TX, 0xFF38BDF8),
        LeaderboardItem("tx_bsb", "62", "飙升榜", "热度暴涨 · QQ", MusicSource.TX, 0xFF22C55E),
        LeaderboardItem("tx_dyb", "60", "抖快榜", "短视频热曲 · QQ", MusicSource.TX, 0xFFEC4899),
        LeaderboardItem("tx_ndb", "5", "内地榜", "华语精选 · QQ", MusicSource.TX, 0xFF6366F1),
        LeaderboardItem("tx_omb", "3", "欧美榜", "Billboard · QQ", MusicSource.TX, 0xFF8B5CF6),
        LeaderboardItem("tx_hgb", "16", "韩国榜", "K-Pop · QQ", MusicSource.TX, 0xFFF59E0B)
    )

    val availableDiscoverySources=setOf(MusicSource.TX)
    fun getLeaderboards(source:MusicSource)=if(source==MusicSource.TX)leaderboards else emptyList()
    suspend fun getHotPlaylists(source:MusicSource)=if(source==MusicSource.TX)getHotPlaylists() else emptyList()

    /** The ordinary first-party public catalogue, normalized into the mobile variant's song record. */
    suspend fun search(query:String,page:Int=1,limit:Int=20):List<Track> {
        val term=query.trim().takeIf{it.isNotBlank() && it.length<=120 && it.none(Char::isISOControl)}?:return emptyList()
        require(page in 1..50 && limit in 1..35)
        val url="https://c.y.qq.com/soso/fcgi-bin/client_search_cp".toHttpUrl().newBuilder()
            .addQueryParameter("w",term).addQueryParameter("format","json")
            .addQueryParameter("p",page.toString()).addQueryParameter("n",limit.toString()).build().toString()
        val text=transport.read(url,stopOnRefusal=true)?:error("QQ 音乐未返回公开搜索结果。")
        val root=json.parseToJsonElement(text).asJsonObjectOrNull()?:error("QQ 音乐没有返回可读取的数据。")
        require(root["code"].asIntOrNull()==0){"QQ 音乐没有开放这项内容。"}
        val data=root["data"].asJsonObjectOrNull()?.get("song").asJsonObjectOrNull()
        return data?.get("list").asJsonArrayOrNull().orEmpty().take(limit)
            .mapNotNull { it.asJsonObjectOrNull()?.let(::parsePublicSong) }.distinctBy(Track::id)
    }

    suspend fun fetchLyrics(songmid:String):ParsedLyrics {
        val mid=songmid.trim().takeIf{it.isNotEmpty() && it.none(Char::isISOControl)}?:return ParsedLyrics()
        val url="https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("songmid",mid).addQueryParameter("format","json")
            .addQueryParameter("nobase64","0").build().toString()
        return parseQqLyricJson(transport.read(url))
    }

    suspend fun getAlbumDetail(albumMid:String):MobilePlaylistDetail? {
        val mid=albumMid.trim().takeIf{it.matches(Regex("[A-Za-z0-9]{1,32}"))}?:return null
        val url="https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_info_cp.fcg".toHttpUrl().newBuilder()
            .addQueryParameter("albummid",mid).addQueryParameter("format","json").build().toString()
        val text=transport.read(url)?:return null
        val root=runCatching{json.parseToJsonElement(text).asJsonObjectOrNull()}.getOrNull()?:return null
        if(root["code"].asIntOrNull()!=0)return null
        val data=root["data"].asJsonObjectOrNull()?:return null
        val name=FormatUtils.decodeHtml((data["name"]?:data["albumname"]).asStringOrNull())
            .takeIf{it.isNotBlank()}?:return null
        val coverUrl="https://y.gtimg.cn/music/photo_new/T002R300x300M000$mid.jpg"
        val tracks=data["list"].asJsonArrayOrNull().orEmpty().mapNotNull { element ->
            val item=element.asJsonObjectOrNull()?:return@mapNotNull null
            val songmid=item["songmid"].asNonBlankStringOrNull()?:return@mapNotNull null
            val title=FormatUtils.decodeHtml(item["songname"].asNonBlankStringOrNull()?:item["name"].asNonBlankStringOrNull())
                .trim().takeIf{it.isNotEmpty()}?:return@mapNotNull null
            val artistList=item["singer"].asJsonArrayOrNull().orEmpty().mapNotNull { singer ->
                singer.asJsonObjectOrNull()?.get("name").asNonBlankStringOrNull()
                    ?.let{FormatUtils.decodeHtml(it).trim()}?.takeIf{it.isNotEmpty()}
            }
            val artist=artistList.joinToString(" / ").ifBlank {
                FormatUtils.decodeHtml(item["singername"].asNonBlankStringOrNull()).trim().ifBlank { "未知歌手" }
            }
            val songAlbumMid=item["albummid"].asNonBlankStringOrNull()?:mid
            val songAlbumName=FormatUtils.decodeHtml(item["albumname"].asNonBlankStringOrNull()).trim().ifBlank { name }
            val qualities=mutableListOf<QualityInfo>()
            val s128=item["size128"].asLongOrNull()?:0L
            val s320=item["size320"].asLongOrNull()?:0L
            val sFlac=item["sizeflac"].asLongOrNull()?:0L
            val sHires=item["sizehires"].asLongOrNull()?:0L
            if(s128>0L)qualities.add(QualityInfo("128k",FormatUtils.formatSize(s128)))
            if(s320>0L)qualities.add(QualityInfo("320k",FormatUtils.formatSize(s320)))
            if(sFlac>0L)qualities.add(QualityInfo("flac",FormatUtils.formatSize(sFlac)))
            if(sHires>0L)qualities.add(QualityInfo("flac24bit",FormatUtils.formatSize(sHires)))
            if(qualities.isEmpty())qualities.add(QualityInfo("128k"))
            Track(
                id="tx_$songmid",
                title=title,
                artist=artist,
                album=songAlbumName,
                source=MusicSource.TX,
                songmid=songmid,
                durationMs=(item["interval"].asLongOrNull()?:0L)*1000L,
                coverUrl=coverUrl,
                albumId=songAlbumMid,
                albumMid=songAlbumMid,
                strMediaMid=item["strMediaMid"].asNonBlankStringOrNull()?:item["media_mid"].asNonBlankStringOrNull()?:songmid,
                songId=item["songid"].asStringOrNull(),
                qualities=qualities,
                artistNames=artistList
            )
        }.distinctBy(Track::id)
        val playlist=OnlinePlaylist(id=mid,name=name,coverUrl=coverUrl,
            author=FormatUtils.decodeHtml(data["singername"].asStringOrNull()),
            playCount="",
            description=FormatUtils.decodeHtml(data["desc"].asStringOrNull()),
            trackCount=tracks.size,source=MusicSource.TX)
        return MobilePlaylistDetail(playlist,tracks)
    }

    internal fun parseQqLyricJson(body:String?):ParsedLyrics {
        if(body.isNullOrBlank())return ParsedLyrics()
        return runCatching {
            val root=json.parseToJsonElement(body).asJsonObjectOrNull()?:return@runCatching ParsedLyrics()
            val rawLrc=decodeQqLyricText(root["lyric"].asNonBlankStringOrNull())
            val rawTrans=decodeQqLyricText(root["trans"].asNonBlankStringOrNull())
            LrcParser.parse(rawLrc,rawTrans)
        }.getOrDefault(ParsedLyrics())
    }

    private fun decodeQqLyricText(encoded:String?):String? {
        if(encoded==null)return null
        val bytes=LxCrypto.decodeBase64Flexible(encoded)?:return null
        val decoded=runCatching{bytes.decodeToString(throwOnInvalidSequence=true)}.getOrNull()?:return null
        return FormatUtils.decodeHtml(decoded.replace("&#10;","\n"))
    }

    private fun parsePublicSong(item:JsonObject):Track? {
        if(item["mid"].asNonBlankStringOrNull()!=null)return safeParseSong(item)
        val publicId=item["songmid"].asNonBlankStringOrNull()?:return null
        val normalized=buildJsonObject {
            item.forEach { (key,value)->put(key,value) }
            put("mid",publicId)
            item["songid"]?.let{put("id",it)}
            item["songname"]?.let{put("title",it)}
            if(item["album"].asJsonObjectOrNull()==null)putJsonObject("album") {
                item["albummid"]?.let{put("mid",it)}
                item["albumname"]?.let{put("name",it)}
            }
            if(item["file"].asJsonObjectOrNull()==null)putJsonObject("file") {
                (item["strMediaMid"]?:item["strMediaMid".lowercase()])?.let{put("media_mid",it)}
                item["size128"]?.let{put("size_128mp3",it)}
                item["size320"]?.let{put("size_320mp3",it)}
                item["sizeflac"]?.let{put("size_flac",it)}
            }
        }
        return safeParseSong(normalized)
    }

    suspend fun getHotPlaylists(page:Int=1,limit:Int=20):List<OnlinePlaylist> {
        require(page in 1..50 && limit in 1..25)
        val data=readQq("playlist","playlist.PlayListPlazaServer","get_playlist_by_tag",buildJsonObject {
            put("id",10000000);put("sin",(page-1)*limit);put("size",limit);put("order",5);put("cur_page",page)
        })
        return data["v_playlist"].asJsonArrayOrNull().orEmpty().take(limit).mapNotNull { el ->
            val obj=el.asJsonObjectOrNull()?:return@mapNotNull null
            val id=obj["tid"].asStringOrNull()?.takeIf(::validPlaylistId)?:return@mapNotNull null
            OnlinePlaylist(id,FormatUtils.decodeHtml(obj["title"].asStringOrNull()).take(180),
                coverUrl=obj["cover_url_medium"].asStringOrNull().orEmpty().replace("http://","https://"),
                author=obj["creator_info"].asJsonObjectOrNull()?.get("nick").asStringOrNull().orEmpty(),
                playCount=FormatUtils.formatPlayCount(obj["access_num"].asLongOrNull()?:0L),
                description=FormatUtils.decodeHtml(obj["desc"].asStringOrNull()),
                trackCount=obj["song_ids"].asJsonArrayOrNull()?.size?:0,
                source=MusicSource.TX)
        }.distinctBy(OnlinePlaylist::id)
    }

    suspend fun getPlaylistDetail(id:String,offset:Int=0,limit:Int=100):MobilePlaylistDetail {
        require(validPlaylistId(id) && offset in 0 until LibraryLimits.MAX_TRACKS_PER_PLAYLIST && limit in 1..100)
        val data=readQq("req_1","music.srfDissInfo.aiDissInfo","uniform_get_Dissinfo",buildJsonObject {
            put("disstid",id.toLong());put("orderlist",1)
            put("song_begin",offset);put("song_num",limit);put("onlysonglist",if(offset==0)0 else 1)
        })
        val first=data["dirinfo"].asJsonObjectOrNull()
        val rows=data["songlist"].asJsonArrayOrNull().orEmpty()
        val parsed=rows.take(limit).mapNotNull{it.asJsonObjectOrNull()?.let(::safeParseSong)}.distinctBy(Track::id)
        val total=(data["total_song_num"].asIntOrNull()?:first?.get("songnum").asIntOrNull()?:0).coerceAtLeast(0)
        val dirTitle=first?.get("title").asNonBlankStringOrNull()
        require(offset!=0 || parsed.isNotEmpty() || dirTitle!=null){"该 QQ 歌单没有可公开读取的内容。"}
        val meta=OnlinePlaylist(id,FormatUtils.decodeHtml(dirTitle?:"QQ 音乐歌单"),
            coverUrl=first?.get("picurl").asStringOrNull().orEmpty().replace("http://","https://"),
            author=first?.get("host_nick").asStringOrNull().orEmpty(),
            playCount=FormatUtils.formatPlayCount(first?.get("listennum").asLongOrNull()?:0L),
            description=FormatUtils.decodeHtml(first?.get("desc").asStringOrNull()),
            trackCount=if(total>0)total else parsed.size,source=MusicSource.TX)
        val hasMore=rows.isNotEmpty() && if(total>0)offset+rows.size<total else rows.size>=limit
        return MobilePlaylistDetail(meta,parsed,hasMore,rows.size.coerceAtMost(limit))
    }

    // Android's pagination: advance by raw row count, not decoded or deduplicated rows.
    suspend fun getCompletePlaylist(id:String):MobilePlaylistDetail {
        val first=getPlaylistDetail(id)
        val tracks=LinkedHashMap<String,Track>()
        first.tracks.forEach{tracks.putIfAbsent(it.id,it)}
        var offset=first.rawCount
        var page=first
        while(page.hasMore && offset < LibraryLimits.MAX_TRACKS_PER_PLAYLIST) {
            page=getPlaylistDetail(id,offset)
            val before=tracks.size
            page.tracks.forEach{tracks.putIfAbsent(it.id,it)}
            if(page.rawCount==0 || tracks.size==before) break
            offset+=page.rawCount
        }
        // Do not silently save or queue a truncated response as if it were the complete playlist.
        require(!page.hasMore) { "这份歌单超出支持范围，或服务器没有返回剩余曲目，未导入任何内容。" }
        return first.copy(tracks=tracks.values.take(LibraryLimits.MAX_TRACKS_PER_PLAYLIST),hasMore=false)
    }

    suspend fun getLeaderboardDetail(board:LeaderboardItem):MobilePlaylistDetail {
        require(board.source==MusicSource.TX && leaderboards.any{it.bangId==board.bangId})
        val data=readQq("toplist","musicToplist.ToplistInfoServer","GetDetail",buildJsonObject {
            put("topid",board.bangId.toInt());put("num",100);put("period","")
        })
        val info=data["data"].asJsonObjectOrNull()
        val tracks=data["songInfoList"].asJsonArrayOrNull().orEmpty().take(100).mapNotNull {
            it.asJsonObjectOrNull()?.let(::safeParseSong)
        }.distinctBy(Track::id)
        val meta=OnlinePlaylist(board.bangId,info?.get("title").asNonBlankStringOrNull()?:board.name,
            coverUrl=info?.get("frontPicUrl").asStringOrNull().orEmpty().replace("http://","https://"),
            author="QQ 音乐官方榜",playCount=info?.get("updateTime").asStringOrNull().orEmpty(),
            description=FormatUtils.decodeHtml(info?.get("intro").asStringOrNull()),
            trackCount=tracks.size,source=MusicSource.TX)
        return MobilePlaylistDetail(meta,tracks)
    }

    private suspend fun readQq(key:String,module:String,method:String,params:JsonObject):JsonObject {
        val payload=buildJsonObject {
            put("comm",buildJsonObject{put("format","json")})
            put(key,buildJsonObject {put("module",module);put("method",method);put("param",params)})
        }
        val response=transport.read("https://u.y.qq.com/cgi-bin/musicu.fcg",payload.toString())
        val outer=response?.let {json.parseToJsonElement(it).asJsonObjectOrNull()}
        val operation=outer?.get(key).asJsonObjectOrNull()
        if(outer?.get("code").asIntOrNull()!=0 || operation?.get("code").asIntOrNull()!=0)
            throw IllegalStateException("QQ 音乐没有返回这项公开内容。")
        return operation?.get("data").asJsonObjectOrNull()?:error("QQ 音乐没有返回可读取的数据。")
    }

    private fun safeParseSong(row:JsonObject):Track?=runCatching {parseQqSong(row)}.getOrNull()
        ?.takeIf{it.songmid.matches(Regex("[A-Za-z0-9]{1,32}")) && it.title.length<=512}

    internal fun parseQqSong(item: JsonObject): Track? {
        val mid = item["mid"].asNonBlankStringOrNull() ?: return null
        val file = item["file"].asJsonObjectOrNull()
        val mediaMid = file?.get("media_mid").asNonBlankStringOrNull() ?: mid
        val title = FormatUtils.decodeHtml(item["title"].asNonBlankStringOrNull() ?: item["name"].asNonBlankStringOrNull())
            .ifBlank { return null }
        val singers = item["singer"].asJsonArrayOrNull()
        val artistList = singers?.mapNotNull {
            it.asJsonObjectOrNull()?.get("name").asNonBlankStringOrNull()
                ?.let { rawName -> FormatUtils.decodeHtml(rawName).trim() }
                ?.takeIf { cleaned -> cleaned.isNotEmpty() }
        }.orEmpty()
        val artist = artistList
            .joinToString(" / ")
            .ifBlank { "未知歌手" }
        val albumObj = item["album"].asJsonObjectOrNull()
        val albumName = FormatUtils.decodeHtml(albumObj?.get("name").asStringOrNull())
        val albumMid = albumObj?.get("mid").asStringOrNull().orEmpty()
        val firstSingerMid = singers?.firstOrNull().asJsonObjectOrNull()?.get("mid").asStringOrNull().orEmpty()
        val coverUrl = when {
            albumMid.isNotBlank() && albumMid != "空" -> "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"
            firstSingerMid.isNotBlank() -> "https://y.gtimg.cn/music/photo_new/T001R500x500M000$firstSingerMid.jpg"
            else -> null
        }

        val qualities = mutableListOf<QualityInfo>()
        val s128 = file?.get("size_128mp3").asLongOrNull() ?: 0L
        val s320 = file?.get("size_320mp3").asLongOrNull() ?: 0L
        val sFlac = file?.get("size_flac").asLongOrNull() ?: 0L
        val sHires = file?.get("size_hires").asLongOrNull() ?: 0L
        if (s128 > 0L) qualities.add(QualityInfo("128k", FormatUtils.formatSize(s128)))
        if (s320 > 0L) qualities.add(QualityInfo("320k", FormatUtils.formatSize(s320)))
        if (sFlac > 0L) qualities.add(QualityInfo("flac", FormatUtils.formatSize(sFlac)))
        if (sHires > 0L) qualities.add(QualityInfo("flac24bit", FormatUtils.formatSize(sHires)))
        if (qualities.isEmpty()) qualities.add(QualityInfo("128k"))

        return Track(
            id = "tx_$mid",
            title = title,
            artist = artist,
            album = albumName,
            source = MusicSource.TX,
            songmid = mid,
            durationMs = (item["interval"].asLongOrNull() ?: 0L) * 1000L,
            coverUrl = coverUrl,
            albumId = albumMid,
            albumMid = albumMid,
            strMediaMid = mediaMid,
            songId = item["id"].asStringOrNull(),
            qualities = qualities,
            artistNames = artistList
        )
    }

    private fun validPlaylistId(value:String)=value.matches(Regex("[1-9][0-9]{0,18}")) && value.toLongOrNull()!=null
}
