package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.ParsedLyrics
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl

/** Exact mobile parser and its verified public fallback. The separate encrypted endpoint is not used here. */
internal class MobilePublicNetEaseLyrics(private val transport:MobilePublicTransport=MobilePublicTransport()) {
    private val json = Json {ignoreUnknownKeys=true;isLenient=true}
    suspend fun getLyric(songmid:String):ParsedLyrics {
        val id=songmid.takeIf{it.matches(Regex("[1-9][0-9]{0,18}"))}?:return ParsedLyrics()
        val fallback="https://music.163.com/api/song/lyric".toHttpUrl().newBuilder()
            .addQueryParameter("id",id).addQueryParameter("lv","-1")
            .addQueryParameter("kv","-1").addQueryParameter("tv","-1")
            .addQueryParameter("yv","1").addQueryParameter("ytv","1").build().toString()
        return parseLyricResponse(transport.read(fallback))
    }

    internal fun parseLyricResponse(body: String?): ParsedLyrics {
        if (body.isNullOrBlank()) return ParsedLyrics()
        return runCatching {
            val root = json.parseToJsonElement(body).asJsonObjectOrNull() ?: return@runCatching ParsedLyrics()
            val code = root["code"].asIntOrNull()
            if (code != null && code != 200) return@runCatching ParsedLyrics()

            val yrcText = root["yrc"].asJsonObjectOrNull()?.get("lyric").asNonBlankStringOrNull()
            val lrcText = root["lrc"].asJsonObjectOrNull()?.get("lyric").asNonBlankStringOrNull()
            val ytlrcText = root["ytlrc"].asJsonObjectOrNull()?.get("lyric").asNonBlankStringOrNull()
            val tlyricText = root["tlyric"].asJsonObjectOrNull()?.get("lyric").asNonBlankStringOrNull()

            if (yrcText != null) {
                val yrcParsed = LrcParser.parse(yrcText, ytlrcText ?: tlyricText)
                if (!yrcParsed.isEmpty) return@runCatching yrcParsed
            }
            LrcParser.parse(lrcText, tlyricText ?: ytlrcText)
        }.getOrDefault(ParsedLyrics())
    }

}
