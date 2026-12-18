package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.LyricLine
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale
import kotlin.math.roundToLong

/** Android 1.1.19 Kuwo metadata decoders and chart IDs using ordinary public HTTPS.
 * No fixed app ID, account, VIP fields, signature, or clear-text requests.
 */
internal class MobilePublicKuwoProvider(private val transport:MobilePublicTransport) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val minfoRegex = Regex("level:(\\w+),bitrate:(\\d+),format:(\\w+),size:([\\w.]+)")
    companion object {
        internal fun validId(id:String)=id.matches(Regex("[1-9][0-9]{0,18}"))
        /** The Android app accepts legacy clear-text and arbitrary cover image URLs. */
        internal fun normalizeCover(raw:String?):String? {
            val value=raw?.trim()?.takeIf {it.isNotEmpty()}?:return null
            val normalized=when {
                value.startsWith("//") -> "https:$value"
                value.startsWith("120/") -> "https://img1.kuwo.cn/star/albumcover/500/"+value.removePrefix("120/")
                value.startsWith("http://",true) -> "https://"+value.substring(7)
                !value.contains("://") -> "https://img1.kuwo.cn/star/albumcover/"+value.trimStart('/')
                else -> value
            }
            val url=normalized.toHttpUrlOrNull()?:return null
            return url.toString()
        }
        internal fun parseKuwoArtist(raw: String?): Pair<String, List<String>> {
            val decoded = FormatUtils.decodeHtml(raw)
            val parsed = ArtistParser.parseRawString(decoded)
            val display = if (parsed.isNotEmpty()) {
                parsed.joinToString(" / ")
            } else {
                ArtistParser.fallbackDisplayName(decoded)
            }
            return display to parsed
        }
    }

    val leaderboards: List<LeaderboardItem> = listOf(
        LeaderboardItem("kw_bsb", "93", "飙升榜", "热门飙升 · 酷我", MusicSource.KW, 0xFFF59E0B),
        LeaderboardItem("kw_rgb", "16", "热歌榜", "全站热播 · 酷我", MusicSource.KW, 0xFFFB923C),
        LeaderboardItem("kw_xgb", "17", "新歌榜", "最新上架 · 酷我", MusicSource.KW, 0xFF38BDF8),
        LeaderboardItem("kw_dyb", "158", "抖音热歌榜", "爆款单曲 · 酷我", MusicSource.KW, 0xFFEC4899),
        LeaderboardItem("kw_hyb", "104", "华语榜", "经典华语 · 酷我", MusicSource.KW, 0xFFEF4444),
        LeaderboardItem("kw_omb", "22", "欧美榜", "潮流欧美 · 酷我", MusicSource.KW, 0xFF6366F1)
    )


    suspend fun search(query:String,page:Int=1,limit:Int=30):List<Track> {
        val term=query.trim().takeIf{it.isNotBlank() && it.length<=120 && it.none(Char::isISOControl)}?:return emptyList()
        require(page in 1..50 && limit in 1..35)
        val url="https://search.kuwo.cn/r.s".toHttpUrl().newBuilder()
            .addQueryParameter("client","kt").addQueryParameter("all",term)
            .addQueryParameter("pn",(page-1).toString()).addQueryParameter("rn",limit.toString())
            .addQueryParameter("uid","794762570").addQueryParameter("ver","kwplayer_ar_9.2.2.1")
            .addQueryParameter("vipver","1").addQueryParameter("show_copyright_off","1")
            .addQueryParameter("newver","1").addQueryParameter("ft","music")
            .addQueryParameter("cluster","0").addQueryParameter("strategy","2012")
            .addQueryParameter("encoding","utf8").addQueryParameter("rformat","json")
            .addQueryParameter("vermerge","1").addQueryParameter("mobi","1")
            .addQueryParameter("issubtitle","1").build().toString()
        val body=transport.read(url,stopOnRefusal=true)?:error("酷我音乐未返回公开搜索结果。")
        val root=json.parseToJsonElement(body).asJsonObjectOrNull()?:return emptyList()
        val absList=root["abslist"].asJsonArrayOrNull()?:return emptyList()
        return absList.mapNotNull { el ->
            runCatching<Track?> {
                val obj=el.asJsonObjectOrNull()?:return@runCatching null
                val rid=obj["MUSICRID"].asNonBlankStringOrNull()?.removePrefix("MUSIC_")
                    ?:return@runCatching null
                val title=FormatUtils.decodeHtml(obj["SONGNAME"].asNonBlankStringOrNull()
                    ?:obj["NAME"].asNonBlankStringOrNull()).ifBlank{return@runCatching null}
                val (artist,artistList)=parseKuwoArtist(obj["ARTIST"].asStringOrNull())
                val durationSec=obj["DURATION"].asLongOrNull()?:0L
                val rawPic=obj["hts_MVPIC"].asNonBlankStringOrNull()
                    ?:obj["web_albumpic_short"].asNonBlankStringOrNull()
                    ?:obj["albumpic"].asNonBlankStringOrNull()
                Track(id="kw_$rid",title=title,artist=artist,
                    album=FormatUtils.decodeHtml(obj["ALBUM"].asStringOrNull()),
                    source=MusicSource.KW,songmid=rid,durationMs=durationSec*1000L,
                    coverUrl=normalizeCover(rawPic),albumId=obj["ALBUMID"].asStringOrNull(),
                    qualities=parseMinfoQualities(obj["N_MINFO"].asNonBlankStringOrNull()
                        ?:obj["n_minfo"].asNonBlankStringOrNull()),
                    artistNames=artistList)
            }.getOrNull()
        }
    }

    suspend fun getHotPlaylists(page:Int=1,limit:Int=20):List<OnlinePlaylist> {
        require(page in 1..30 && limit in 1..30)
        val root=read("https://wapi.kuwo.cn/api/pc/classify/playlist/getRcmPlayList",
            "pn" to "$page","rn" to "$limit","order" to "hot")
            ?:error("酷我没有返回公开推荐歌单。")
        require(root["code"].asIntOrNull()==200) {"酷我未开放这份推荐内容。"}
        val rows=root["data"].asJsonObjectOrNull()?.get("data").asJsonArrayOrNull().orEmpty()
        return rows.take(limit).mapNotNull { value ->
            val obj=value.asJsonObjectOrNull()?:return@mapNotNull null
            val id=obj["id"].asNonBlankStringOrNull()?.takeIf(::validId)?:return@mapNotNull null
            val title=FormatUtils.decodeHtml(obj["name"].asStringOrNull()).trim().take(400).ifBlank{return@mapNotNull null}
            OnlinePlaylist(id=id,name=title,coverUrl=normalizeCover(obj["img"].asStringOrNull()).orEmpty(),
                author=FormatUtils.decodeHtml(obj["uname"].asStringOrNull()).take(300),
                playCount=FormatUtils.formatPlayCount(obj["listencnt"].asLongOrNull()?:0L),
                description=FormatUtils.decodeHtml(obj["desc"].asStringOrNull()).take(4000),
                trackCount=(obj["total"].asIntOrNull()?:0).coerceAtLeast(0),source=MusicSource.KW)
        }.distinctBy(OnlinePlaylist::id)
    }

    suspend fun getLeaderboardDetail(board:LeaderboardItem):MobilePlaylistDetail {
        require(board.source==MusicSource.KW && leaderboards.any{it.bangId==board.bangId})
        // The phone uses this same published endpoint. HTTPS is available without a client account.
        val root=read("https://kbangserver.kuwo.cn/ksong.s","from" to "pc","fmt" to "json",
            "pn" to "0","rn" to "100","type" to "bang","data" to "content","id" to board.bangId,
            "pcmp4" to "1","isbang" to "1")?:error("酷我没有返回公开榜单。")
        val rows=root["musiclist"].asJsonArrayOrNull()?:error("没有找到酷我榜单曲目。")
        val tracks=rows.take(100).mapNotNull {it.asJsonObjectOrNull()?.let(::parseTrack)}.distinctBy(Track::id)
        require(tracks.isNotEmpty()){"没有找到可读取的酷我榜单曲目。"}
        val picture=sequenceOf("pic5","pic2","v9_pic2","pic")
            .firstNotNullOfOrNull{normalizeCover(root[it].asStringOrNull())}.orEmpty()
        val head=OnlinePlaylist(id=board.bangId,name=root["name"].asNonBlankStringOrNull()?.take(400)?:board.name,
            coverUrl=picture,author="酷我音乐官方榜",playCount=root["pub"].asStringOrNull().orEmpty().take(100),
            trackCount=tracks.size,source=MusicSource.KW)
        return MobilePlaylistDetail(head,tracks)
    }

    suspend fun getPlaylistDetail(id:String):MobilePlaylistDetail {
        require(validId(id)){"无法识别酷我歌单 ID。"}
        val pageSize=100
        val tracks=LinkedHashMap<String,Track>()
        var meta:JsonObject?=null
        var total:Int?=null
        var parsedRows=0
        var complete=false
        for(page in 0 until 20) {
            val root=read("https://nplserver.kuwo.cn/pl.svc","op" to "getlistinfo","pid" to id,
                "pn" to "$page","rn" to "$pageSize","encode" to "utf8","keyset" to "pl2012","newver" to "1")
                ?:error("酷我没有返回完整的公开歌单，未导入任何内容。")
            require(!root["result"].asStringOrNull().equals("fail",ignoreCase=true)){"酷我歌单不存在或未公开。"}
            if(page==0 && root["validtotal"].asIntOrNull()==0 && (root["total"].asIntOrNull()?:0)>0)
                error("酷我只返回了歌单简介，未公开曲目；没有导入空歌单。")
            if(meta==null) {
                meta=root
                total=root["total"].asIntOrNull()
                require(total==null || total in 0..LibraryLimits.MAX_TRACKS_PER_PLAYLIST){"酷我歌单曲目超出上限。"}
            }
            val rows=root["musiclist"].asJsonArrayOrNull()?:error("酷我没有返回公开歌单曲目。")
            require(rows.size<=pageSize && parsedRows+rows.size<=LibraryLimits.MAX_TRACKS_PER_PLAYLIST)
            val before=tracks.size
            for(row in rows) {
                val track=row.asJsonObjectOrNull()?.let(::parseTrack)
                    ?:error("酷我返回了不完整的曲目，未导入任何内容。")
                tracks.putIfAbsent(track.id,track)
            }
            parsedRows+=rows.size
            val target=total
            if(target!=null && parsedRows>=target || target==null && rows.size<pageSize) {
                complete=true
                break
            }
            if(rows.isEmpty() || before==tracks.size || rows.size<pageSize)break
        }
        require(complete && tracks.isNotEmpty()){"酷我没有返回完整歌单曲目，未导入任何内容。"}
        val item=checkNotNull(meta)
        val header=OnlinePlaylist(id=id,name=FormatUtils.decodeHtml(item["title"].asStringOrNull()).take(400).ifBlank{"酷我歌单"},
            coverUrl=normalizeCover(item["pic"].asStringOrNull()).orEmpty(),
            author=FormatUtils.decodeHtml(item["uname"].asStringOrNull()).take(300),
            playCount=FormatUtils.formatPlayCount(item["playnum"].asLongOrNull()?:0L),
            description=FormatUtils.decodeHtml(item["info"].asStringOrNull()).take(4000),
            trackCount=tracks.size,source=MusicSource.KW)
        return MobilePlaylistDetail(header,tracks.values.toList())
    }

    /** Original mobile preference: try the official lyric route first, then its public H5 fallback. */
    suspend fun getLyric(songmid:String):ParsedLyrics {
        if(!validId(songmid))return ParsedLyrics()
        val params=arrayOf("musicId" to songmid,"httpsStatus" to "1")
        val first=try {readText("https://www.kuwo.cn/openapi/v1/www/lyric/getlyric",*params)}
            catch(_:PublicCatalogueRefused){return ParsedLyrics()}
        val lyric=parseKuwoLyricJson(first)
        if(!lyric.isEmpty)return lyric
        val second=try {readText("https://m.kuwo.cn/newh5/singles/songinfoandlrc",*params)}
            catch(_:PublicCatalogueRefused){return ParsedLyrics()}
        return parseKuwoLyricJson(second)
    }

    private fun parseTrack(obj:JsonObject):Track? {
        val rid=obj["id"].asNonBlankStringOrNull()?.takeIf(::validId)?:return null
        val title=FormatUtils.decodeHtml(obj["name"].asNonBlankStringOrNull()).trim().take(400).ifBlank{return null}
        val (artist,artists)=parseKuwoArtist(obj["artist"].asStringOrNull())
        val cover=sequenceOf("albumpic","pic","web_albumpic_short","pic120")
            .firstNotNullOfOrNull{normalizeCover(obj[it].asStringOrNull())}
        return Track(id="kw_$rid",title=title,artist=artist.take(400),
            album=FormatUtils.decodeHtml(obj["album"].asStringOrNull()).take(400),
            source=MusicSource.KW,songmid=rid,durationMs=(obj["duration"].asLongOrNull()?:0L).coerceIn(0,86400)*1000L,
            coverUrl=cover,albumId=obj["albumid"].asStringOrNull()?.take(64),
            qualities=parseMinfoQualities(obj["N_MINFO"].asNonBlankStringOrNull()?:obj["n_minfo"].asNonBlankStringOrNull()),
            artistNames=artists)
    }

    private suspend fun readText(endpoint:String,vararg params:Pair<String,String>):String? {
        val url=endpoint.toHttpUrl().newBuilder().apply {
            params.forEach{(key,value)->addQueryParameter(key,value)}
        }.build()
        return transport.read(url.toString(),stopOnRefusal=true)
    }
    private suspend fun read(endpoint:String,vararg params:Pair<String,String>):JsonObject? =
        readText(endpoint,*params)?.let {body->runCatching{json.parseToJsonElement(body).asJsonObjectOrNull()}.getOrNull()}
    internal fun parseKuwoLyricJson(body: String?): ParsedLyrics {
        if (body.isNullOrBlank()) return ParsedLyrics()
        return runCatching {
            val root = json.parseToJsonElement(body).asJsonObjectOrNull() ?: return@runCatching ParsedLyrics()
            val dataObj = root["data"].asJsonObjectOrNull() ?: return@runCatching ParsedLyrics()
            val lrcList = dataObj["lrclist"].asJsonArrayOrNull()
            if (lrcList != null) {
                val lines = mutableListOf<LyricLine>()
                lrcList.forEach { el ->
                    val obj = el.asJsonObjectOrNull() ?: return@forEach
                    val sec = obj["time"].asDoubleOrNull() ?: return@forEach
                    if (!sec.isFinite()) return@forEach
                    val text = FormatUtils.decodeHtml(obj["lineLyric"].asStringOrNull())
                    if (text.isNotEmpty()) {
                        lines.add(
                            LyricLine(
                                timeMs = (sec * 1000.0).roundToLong().coerceAtLeast(0L),
                                text = text
                            )
                        )
                    }
                }
                if (lines.isNotEmpty()) {
                    return@runCatching ParsedLyrics(lines = lines.sortedBy { it.timeMs }, hasTranslation = false)
                }
            }
            val rawLrc = dataObj["lrc"].asNonBlankStringOrNull() ?: return@runCatching ParsedLyrics()
            LrcParser.parse(rawLrc)
        }.getOrDefault(ParsedLyrics())
    }

    private fun parseMinfoQualities(minfo: String?): List<QualityInfo> {
        if (minfo.isNullOrBlank()) return listOf(QualityInfo("128k"), QualityInfo("320k"))
        val seen = mutableSetOf<String>()
        val result = mutableListOf<QualityInfo>()
        minfo.split(";").forEach { segment ->
            val m = minfoRegex.find(segment) ?: return@forEach
            val bitrate = m.groupValues[2]
            val size = m.groupValues[4].uppercase(Locale.ROOT)
            val type = when (bitrate) {
                "4000" -> "flac24bit"
                "2000" -> "flac"
                "320" -> "320k"
                "128" -> "128k"
                else -> null
            }
            if (type != null && seen.add(type)) {
                result.add(QualityInfo(type, size))
            }
        }
        return result.ifEmpty { listOf(QualityInfo("128k")) }
    }

}
