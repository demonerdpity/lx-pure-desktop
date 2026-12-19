// Pure Android LX Pure 1.1.19 track matcher, unchanged rules; Unicode lowercase is invariant.
package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.Track
import com.lxpure.music.domain.model.MusicSource
import kotlin.math.abs

internal object LxTrackMatch {
    private val variantMarkers = listOf(
        "伴奏", "纯音乐", "instrumental", "dj", "remix", "live", "现场", "cover", "翻唱", "ktv", "伴唱"
    )
    private val artistSplitRegex = Regex("[/、,，&]")
    private val stripCharsRegex = Regex("[\\s'.,，&\"、()（）`~\\-<>|/\\[\\]!！·]")

    /**
     * Platform priority tuned by real-world playback success rate across community LX sources:
     * WY (4) > TX (3) > KW (2) > KG (1) > MG (0)
     */
    fun platformPriority(source: MusicSource): Int = when (source) {
        MusicSource.LOCAL, MusicSource.HTTPS -> 5
        MusicSource.WY -> 4
        MusicSource.TX -> 3
        MusicSource.KW -> 2
        MusicSource.KG -> 1
        MusicSource.MG -> 0
        MusicSource.SODA -> -1
    }

    /**
     * Picks the primary track and orders alternate platform tracks by real playback reliability first,
     * preserving original search rank within each platform so rank #1 is never demoted by an obscure remaster.
     */
    fun selectPrimaryAndAlternates(group: List<Track>): Track {
        val bestPerPlatform = group.distinctBy { it.source }
        val sorted = bestPerPlatform.sortedWith(
            compareByDescending<Track> { platformPriority(it.source) }
                .thenByDescending { !it.coverUrl.isNullOrBlank() }
                .thenByDescending { it.qualities.size }
        )
        val primary = sorted.first()
        val alternates = sorted.drop(1)
        val resolvedArtistNames = primary.artistNames.ifEmpty {
            alternates.firstOrNull { it.artistNames.isNotEmpty() }?.artistNames.orEmpty()
        }
        val resolvedCoverUrl = primary.coverUrl?.takeIf { it.isNotBlank() }
            ?: alternates.firstNotNullOfOrNull { it.coverUrl?.takeIf { url -> url.isNotBlank() } }
        return primary.copy(
            alternates = alternates,
            artistNames = resolvedArtistNames,
            coverUrl = resolvedCoverUrl
        )
    }

    internal fun normalizeText(str: String): String =
        str.lowercase().replace(stripCharsRegex, "")

    internal fun artistTokens(artist: String): Set<String> =
        artist.split(artistSplitRegex)
            .map { normalizeText(it) }
            .filter { it.isNotEmpty() && it != "未知歌手" && it != "unknown" }
            .toSet()

    internal fun hasVariantMismatch(titleA: String, titleB: String): Boolean {
        val a = titleA.lowercase()
        val b = titleB.lowercase()
        return variantMarkers.any { marker -> a.contains(marker) != b.contains(marker) }
    }

    internal fun isTrackMatch(source: Track, candidate: Track, maxDurationDiffMs: Long = 7_000L): Boolean {
        val fTitle = normalizeText(source.title)
        val cTitle = normalizeText(candidate.title)
        if (fTitle.isEmpty() || cTitle.isEmpty()) return false
        if (hasVariantMismatch(source.title, candidate.title)) return false

        val titleMatch = if (fTitle.length <= 1 || cTitle.length <= 1) {
            fTitle == cTitle
        } else {
            cTitle == fTitle || cTitle.contains(fTitle) || fTitle.contains(cTitle)
        }
        if (!titleMatch) return false

        val fTokens = artistTokens(source.artist)
        val cTokens = artistTokens(candidate.artist)
        val artistMatch = if (fTokens.isEmpty() || cTokens.isEmpty()) {
            true
        } else {
            fTokens.any { ft -> cTokens.any { ct -> ct == ft || ct.contains(ft) || ft.contains(ct) } }
        }
        if (!artistMatch) return false

        return source.durationMs <= 0L || candidate.durationMs <= 0L ||
            abs(source.durationMs - candidate.durationMs) <= maxDurationDiffMs
    }
}
