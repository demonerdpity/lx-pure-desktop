package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.userapi.LxCrypto
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl

/** The original phone's two-step Kugou lyric lookup, using its anonymous public endpoints. */
internal class MobilePublicKugouLyrics(private val transport:MobilePublicTransport=MobilePublicTransport()) {
    private val json=Json {ignoreUnknownKeys=true;isLenient=true}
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
}
