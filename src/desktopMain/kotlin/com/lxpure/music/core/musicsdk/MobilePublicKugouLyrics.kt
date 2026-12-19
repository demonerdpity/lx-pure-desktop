package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.userapi.LxCrypto
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val MAX_KRC_OUTPUT_BYTES = 8 * 1024 * 1024
private val KRC_XOR_KEY = byteArrayOf(
    64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45,
    (-50).toByte(), (-46).toByte(), 110, 105
)

/** Decrypts Kugou KRC bytes (`krc1` + 16-byte cyclic XOR + zlib) into UTF-8 lyric text. */
internal fun decryptKrc(raw: ByteArray): String? {
    if (raw.size <= 4) return null
    if (raw[0] != 'k'.code.toByte() || raw[1] != 'r'.code.toByte() ||
        raw[2] != 'c'.code.toByte() || raw[3] != '1'.code.toByte()
    ) return null
    val payload = ByteArray(raw.size - 4) { index ->
        (raw[index + 4].toInt() xor KRC_XOR_KEY[index % KRC_XOR_KEY.size].toInt()).toByte()
    }
    val inflater = Inflater()
    try {
        return runCatching {
            inflater.setInput(payload)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    total += count
                    if (total > MAX_KRC_OUTPUT_BYTES) return null
                    output.write(buffer, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }.getOrNull()
    } finally {
        inflater.end()
    }
}

/** The original phone's two-step Kugou lyric lookup, using its anonymous public endpoints. */
internal class MobilePublicKugouLyrics(private val transport:MobilePublicTransport=MobilePublicTransport()) {
    private val json=Json {ignoreUnknownKeys=true;isLenient=true}
    suspend fun search(query:String,page:Int=1,limit:Int=30):List<Track> {
        val term=query.trim().takeIf{it.isNotBlank() && it.length<=120 && it.none(Char::isISOControl)}?:return emptyList()
        require(page in 1..50 && limit in 1..35)
        val url="https://songsearch.kugou.com/song_search_v2".toHttpUrl().newBuilder()
            .addQueryParameter("keyword",term).addQueryParameter("page",page.toString())
            .addQueryParameter("pagesize",limit.toString()).addQueryParameter("userid","0")
            .addQueryParameter("clientver","").addQueryParameter("platform","WebFilter")
            .addQueryParameter("filter","2").addQueryParameter("iscorrection","1")
            .addQueryParameter("privilege_filter","0").addQueryParameter("area_code","1")
            .build().toString()
        val body=transport.read(url,stopOnRefusal=true)?:error("酷狗音乐未返回公开搜索结果。")
        val root=json.parseToJsonElement(body).asJsonObjectOrNull()?:return emptyList()
        if(root["error_code"].asIntOrNull()!=0)return emptyList()
        val list=root["data"].asJsonObjectOrNull()?.get("lists").asJsonArrayOrNull()?:return emptyList()
        return list.mapNotNull { el ->
            runCatching<Track?> {
                val obj=el.asJsonObjectOrNull()?:return@runCatching null
                val hash=obj["FileHash"].asNonBlankStringOrNull()?:return@runCatching null
                val audioId=obj["Audioid"].asNonBlankStringOrNull()?:hash
                val baseName=FormatUtils.decodeHtml(obj["OriSongName"].asNonBlankStringOrNull()
                    ?:obj["SongName"].asNonBlankStringOrNull()).ifBlank{return@runCatching null}
                val suffix=FormatUtils.decodeHtml(obj["Suffix"].asStringOrNull())
                val title=if(suffix.isNotBlank())"$baseName $suffix" else baseName
                val artistList=obj["Singers"].asJsonArrayOrNull()?.mapNotNull {
                    it.asJsonObjectOrNull()?.get("name").asNonBlankStringOrNull()
                        ?.let{n->FormatUtils.decodeHtml(n).trim()}
                        ?.takeIf{cleaned->cleaned.isNotEmpty()}
                }.orEmpty()
                val singers=artistList.joinToString(" / ")
                    .ifBlank{FormatUtils.decodeHtml(obj["SingerName"].asStringOrNull())}
                    .ifBlank{"未知歌手"}
                val qualities=mutableListOf<QualityInfo>()
                val fSize=obj["FileSize"].asLongOrNull()?:0L
                val hqSize=obj["HQFileSize"].asLongOrNull()?:0L
                val sqSize=obj["SQFileSize"].asLongOrNull()?:0L
                val resSize=obj["ResFileSize"].asLongOrNull()?:0L
                val hqHash=obj["HQFileHash"].asNonBlankStringOrNull()
                val sqHash=obj["SQFileHash"].asNonBlankStringOrNull()
                val resHash=obj["ResFileHash"].asNonBlankStringOrNull()
                if(fSize>0L)qualities.add(QualityInfo("128k",FormatUtils.formatSize(fSize),hash))
                if(hqSize>0L && hqHash!=null)qualities.add(QualityInfo("320k",FormatUtils.formatSize(hqSize),hqHash))
                if(sqSize>0L && sqHash!=null)qualities.add(QualityInfo("flac",FormatUtils.formatSize(sqSize),sqHash))
                if(resSize>0L && resHash!=null)qualities.add(QualityInfo("flac24bit",FormatUtils.formatSize(resSize),resHash))
                if(qualities.isEmpty())qualities.add(QualityInfo("128k","",hash))
                val img=obj["Image"].asNonBlankStringOrNull()?.replace("{size}","400")?.replace("http://","https://")
                Track(id="kg_${audioId}_$hash",title=title,artist=singers,
                    album=FormatUtils.decodeHtml(obj["AlbumName"].asStringOrNull()),
                    source=MusicSource.KG,songmid=audioId,
                    durationMs=(obj["Duration"].asLongOrNull()?:0L)*1000L,
                    coverUrl=img,albumId=obj["AlbumID"].asStringOrNull(),hash=hash,
                    qualities=qualities,artistNames=artistList)
            }.getOrNull()
        }
    }
    suspend fun getLyric(track:Track):ParsedLyrics {
        if(track.source!=MusicSource.KG || track.isLocal)return ParsedLyrics()
        val hash=track.hash?.takeIf{it.matches(Regex("[0-9a-fA-F]{32}"))}?:return ParsedLyrics()
        val keyword="${track.artist}-${track.title}".take(220)
        if(keyword.isBlank() || keyword.any(Char::isISOControl))return ParsedLyrics()
        return suspendRunCatching {
            val search="https://krcs.kugou.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("ver","1").addQueryParameter("man","yes")
                .addQueryParameter("keyword",keyword).addQueryParameter("duration",track.durationMs.coerceAtLeast(1000L).toString())
                .addQueryParameter("hash",hash).build().toString()
            val searchData=transport.read(search)?:return@suspendRunCatching ParsedLyrics()
            val candidates=json.parseToJsonElement(searchData).asJsonObjectOrNull()?.get("candidates").asJsonArrayOrNull()
            val first=candidates?.firstOrNull().asJsonObjectOrNull()?:return@suspendRunCatching ParsedLyrics()
            val id=first["id"].asNonBlankStringOrNull()?.takeIf{it.matches(Regex("[0-9]{1,20}"))}
                ?:return@suspendRunCatching ParsedLyrics()
            // A short-lived lookup value intentionally returned by Kugou's anonymous search.
            // Keep it in this request only; never persist, log, or expose it to a script.
            val grant=first["accesskey"].asNonBlankStringOrNull()?.takeIf{it.length<=256 && it.none(Char::isISOControl)}
                ?:return@suspendRunCatching ParsedLyrics()
            val krcLyric="https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
                .addQueryParameter("ver","1").addQueryParameter("id",id).addQueryParameter("accesskey",grant)
                .addQueryParameter("fmt","krc").addQueryParameter("charset","utf8").build().toString()
            val krcData=transport.read(krcLyric)
            if(krcData!=null) {
                parseKrcContent(krcData)?.let{ if(!it.isEmpty) return@suspendRunCatching it }
            }
            val lyric="https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
                .addQueryParameter("ver","1").addQueryParameter("id",id).addQueryParameter("accesskey",grant)
                .addQueryParameter("fmt","lrc").addQueryParameter("charset","utf8").build().toString()
            val lyricData=transport.read(lyric)?:return@suspendRunCatching ParsedLyrics()
            val encoded=json.parseToJsonElement(lyricData).asJsonObjectOrNull()?.get("content").asNonBlankStringOrNull()
                ?.takeIf{it.length<=350_000}?:return@suspendRunCatching ParsedLyrics()
            val decoded=LxCrypto.decodeBase64Flexible(encoded)?.decodeToString(throwOnInvalidSequence=true)
                ?:return@suspendRunCatching ParsedLyrics()
            LrcParser.parse(decoded)
        }.getOrDefault(ParsedLyrics())
    }

    private fun parseKrcContent(lyricData:String):ParsedLyrics? = runCatching {
        val encoded=json.parseToJsonElement(lyricData).asJsonObjectOrNull()?.get("content").asNonBlankStringOrNull()
            ?.takeIf{it.length<=1_500_000}?:return@runCatching null
        val bytes=LxCrypto.decodeBase64Flexible(encoded)?:return@runCatching null
        val decrypted=decryptKrc(bytes)?:return@runCatching null
        LrcParser.parseKrc(decrypted)
    }.getOrNull()
}
