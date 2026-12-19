package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.LyricLine
import com.lxpure.music.domain.model.LyricWord
import com.lxpure.music.domain.model.ParsedLyrics
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object LrcParser {
    private val timeTagRegex = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d+))?]")
    private val offsetTagRegex = Regex("^\\[offset:([+-]?\\d+)]$", RegexOption.IGNORE_CASE)
    private val yrcLineRegex = Regex("^\\[(\\d+),\\d+]")
    private val krcLineRegex = Regex("^\\[(\\d+),(\\d+)]\\s*(.*)$")
    private val krcLanguageRegex = Regex("^\\[language:(.*)]$", RegexOption.IGNORE_CASE)
    private val wordTagRegex = Regex("([<(])(-?\\d+),(-?\\d+)(?:,(-?\\d+))?([)>])")

    private data class InlineText(val text: String, val words: List<LyricWord>)

    fun parse(rawLrc: String?, rawTranslation: String? = null): ParsedLyrics {
        val (primary, primaryOffsetMs) = parseSingle(rawLrc)
        if (primary.isEmpty()) return ParsedLyrics()

        // Inherit primary [offset:] when translation track omits its own [offset:] tag
        val (rawTranslations, _) = parseSingle(rawTranslation, defaultOffsetMs = primaryOffsetMs)
        val translations = rawTranslations
            .filter { it.text.isNotBlank() && it.text != "//" }
        if (translations.isEmpty()) {
            return ParsedLyrics(lines = primary, hasTranslation = false)
        }

        // 1-to-1 nearest timestamp matching prevents a single translation line from bleeding onto neighbors
        val usedTransIndices = HashSet<Int>()
        val merged = primary.map { line ->
            var bestIdx = -1
            var bestDiff = Long.MAX_VALUE
            for (i in translations.indices) {
                if (i in usedTransIndices) continue
                val diff = abs(translations[i].timeMs - line.timeMs)
                if (diff <= 450L && diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = i
                }
            }
            val matchedText = if (bestIdx >= 0) {
                usedTransIndices.add(bestIdx)
                translations[bestIdx].text
            } else {
                null
            }
            line.copy(translation = matchedText)
        }
        return ParsedLyrics(
            lines = merged,
            hasTranslation = merged.any { !it.translation.isNullOrBlank() }
        )
    }

    /** Parses decrypted Kugou KRC text (`[lineStart,lineDur]<wordOffset,wordDur,0>字`) plus embedded translation. */
    fun parseKrc(decryptedText: String): ParsedLyrics {
        if (decryptedText.isBlank()) return ParsedLyrics()
        val cleaned = decryptedText.removePrefix("\uFEFF").replace("\r", "")
        var offsetMs = 0L
        var languageBase64: String? = null
        val entries = mutableListOf<Pair<Int, LyricLine>>()
        var timedIndex = 0

        cleaned.lineSequence().forEach { rawLine ->
            val line = rawLine.removePrefix("\uFEFF").trim()
            if (line.isEmpty()) return@forEach

            val languageMatch = krcLanguageRegex.matchEntire(line)
            if (languageMatch != null) {
                languageBase64 = languageMatch.groupValues[1].trim()
                return@forEach
            }

            val offsetMatch = offsetTagRegex.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                return@forEach
            }

            val krcMatch = krcLineRegex.matchEntire(line) ?: return@forEach
            val rawStart = krcMatch.groupValues[1].toLongOrNull() ?: return@forEach
            val shifted = (rawStart - offsetMs).coerceAtLeast(0L)
            val parsed = parseInlineWords(krcMatch.groupValues[3], shifted, angleRelative = true)
            if (parsed.text.isNotEmpty()) {
                entries.add(timedIndex to LyricLine(timeMs = shifted, text = parsed.text, words = parsed.words))
            }
            timedIndex++
        }
        if (entries.isEmpty()) return ParsedLyrics()

        val translations = parseKrcTranslations(languageBase64)
        var hasTranslation = false
        val lines = entries.map { (index, line) ->
            val translation = translations.getOrNull(index)?.takeIf { it.isNotBlank() }
            if (translation != null) {
                hasTranslation = true
                line.copy(translation = translation)
            } else {
                line
            }
        }.sortedBy { it.timeMs }
        return ParsedLyrics(lines = lines, hasTranslation = hasTranslation)
    }

    private fun parseSingle(raw: String?, defaultOffsetMs: Long = 0L): Pair<List<LyricLine>, Long> {
        if (raw.isNullOrBlank()) return emptyList<LyricLine>() to defaultOffsetMs
        val cleanedRaw = raw.removePrefix("\uFEFF").replace("\r", "")
        val result = mutableListOf<LyricLine>()
        var offsetMs = defaultOffsetMs

        cleanedRaw.lineSequence().forEach { rawLine ->
            val line = rawLine.removePrefix("\uFEFF").trim()
            if (line.isEmpty() || line.startsWith("{\"")) return@forEach

            val offsetMatch = offsetTagRegex.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                return@forEach
            }

            // Support NetEase YRC `[startMs,duration](word...)` and Qishui `[startMs,duration]<word...>` lines
            val yrcMatch = yrcLineRegex.find(line)
            if (yrcMatch != null) {
                val timeMs = yrcMatch.groupValues[1].toLongOrNull() ?: return@forEach
                val parsed = parseInlineWords(line.substring(yrcMatch.range.last + 1), timeMs)
                if (parsed.text.isNotEmpty()) {
                    val words = parsed.words.map { word ->
                        word.copy(startMs = (word.startMs - offsetMs).coerceAtLeast(0L))
                    }
                    result.add(
                        LyricLine(
                            timeMs = (timeMs - offsetMs).coerceAtLeast(0L),
                            text = parsed.text,
                            words = words
                        )
                    )
                }
                return@forEach
            }

            val matches = timeTagRegex.findAll(line).toList()
            if (matches.isEmpty()) return@forEach

            val parsed = parseInlineWords(line.replace(timeTagRegex, ""), lineStartMs = 0L)
            if (parsed.text.isEmpty()) return@forEach

            matches.forEach { m ->
                val min = m.groupValues[1].toLongOrNull() ?: 0L
                val sec = m.groupValues[2].toLongOrNull() ?: 0L
                val fracRaw = m.groupValues[3]
                val ms = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val rawTime = min * 60_000L + sec * 1_000L + ms
                val shifted = (rawTime - offsetMs).coerceAtLeast(0L)
                val words = if (parsed.words.isEmpty()) emptyList() else {
                    val timed = parseInlineWords(line.replace(timeTagRegex, ""), rawTime).words
                    timed.map { word ->
                        word.copy(startMs = (word.startMs - offsetMs).coerceAtLeast(0L))
                    }
                }
                result.add(LyricLine(timeMs = shifted, text = parsed.text, words = words))
            }
        }

        return result.sortedBy { it.timeMs } to offsetMs
    }

    /** Parses inline `(start,dur,0)字` / `<offset,dur,0>字` / `<start,dur>字` tags into timed words. */
    private fun parseInlineWords(content: String, lineStartMs: Long, angleRelative: Boolean = false): InlineText {
        val tagMatches = wordTagRegex.findAll(content).filter { match ->
            val open = match.groupValues[1]
            val close = match.groupValues[5]
            (open == "(" && close == ")") || (open == "<" && close == ">")
        }.toList()
        if (tagMatches.isEmpty()) {
            return InlineText(FormatUtils.decodeHtml(content.trim()), emptyList())
        }

        val plain = StringBuilder(content.length)
        val rawWords = mutableListOf<Pair<MatchResult, String>>()
        tagMatches.forEachIndexed { index, match ->
            if (index == 0 && match.range.first > 0) {
                plain.append(content, 0, match.range.first)
            }
            val nextTagStart = tagMatches.getOrNull(index + 1)?.range?.first ?: content.length
            val chunkStart = match.range.last + 1
            val chunk = if (chunkStart <= nextTagStart) content.substring(chunkStart, nextTagStart) else ""
            plain.append(chunk)
            rawWords.add(match to chunk)
        }
        val text = FormatUtils.decodeHtml(plain.toString().trim())
        val firstNonEmpty = rawWords.indexOfFirst { it.second.isNotEmpty() }
        val lastNonEmpty = rawWords.indexOfLast { it.second.isNotEmpty() }
        val words = rawWords.mapIndexedNotNull { index, (match, rawChunk) ->
            if (rawChunk.isEmpty()) return@mapIndexedNotNull null
            var chunk = rawChunk
            if (index == firstNonEmpty) chunk = chunk.trimStart()
            if (index == lastNonEmpty) chunk = chunk.trimEnd()
            if (chunk.isEmpty()) return@mapIndexedNotNull null
            val rawStart = match.groupValues[2].toLongOrNull() ?: 0L
            val rawDuration = match.groupValues[3].toLongOrNull() ?: 0L
            val isAngle = match.groupValues[1] == "<"
            val startMs = when {
                isAngle && angleRelative -> lineStartMs + rawStart
                rawStart < lineStartMs -> lineStartMs + rawStart
                else -> rawStart
            }
            LyricWord(
                startMs = startMs.coerceAtLeast(0L),
                durationMs = rawDuration.coerceAtLeast(0L),
                text = FormatUtils.decodeHtml(chunk)
            )
        }
        return InlineText(text, words)
    }

    private fun parseKrcTranslations(base64: String?): List<String?> {
        if (base64.isNullOrBlank()) return emptyList()
        val decoded = decodeBase64Text(base64) ?: return emptyList()
        val root = runCatching { Json.parseToJsonElement(decoded) }.getOrNull() as? JsonObject ?: return emptyList()
        val layers = root["content"] as? JsonArray ?: return emptyList()
        val rows = mutableListOf<String?>()
        layers.forEach { layerEl ->
            val layer = layerEl as? JsonObject ?: return@forEach
            val type = (layer["type"] as? JsonPrimitive)?.contentOrNull
            if (type != "1") return@forEach
            val content = layer["lyricContent"] as? JsonArray ?: return@forEach
            content.forEachIndexed { index, rowEl ->
                val row = when (rowEl) {
                    is JsonPrimitive -> rowEl.contentOrNull
                    is JsonArray -> rowEl.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("")
                    else -> null
                }?.trim()
                if (!row.isNullOrEmpty()) {
                    while (rows.size <= index) rows.add(null)
                    if (rows[index].isNullOrBlank()) rows[index] = row
                }
            }
        }
        return rows
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decodeBase64Text(raw: String): String? {
        val cleaned = raw.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return null
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            else -> cleaned
        }
        val bytes = runCatching { Base64.Default.decode(padded) }
            .recoverCatching { Base64.UrlSafe.decode(padded) }
            .getOrNull() ?: return null
        return runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
    }
}
