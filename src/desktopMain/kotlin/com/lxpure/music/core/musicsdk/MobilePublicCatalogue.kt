package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.musicsdk.LxTrackMatch.artistTokens
import com.lxpure.music.core.musicsdk.LxTrackMatch.hasVariantMismatch
import com.lxpure.music.core.musicsdk.LxTrackMatch.isTrackMatch
import com.lxpure.music.core.musicsdk.LxTrackMatch.normalizeText
import com.lxpure.music.core.musicsdk.LxTrackMatch.platformPriority
import com.lxpure.music.core.musicsdk.LxTrackMatch.selectPrimaryAndAlternates
import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.ParsedLyrics
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.math.abs

internal data class MobileCatalogueSearchResult(val tracks:List<Track>,val unavailable:List<MusicSource>)

/** Mobile MusicAggregator behaviour, limited to providers with verified ordinary anonymous routes. */
internal class MobilePublicCatalogue(private val transport:MobilePublicTransport=MobilePublicTransport()) {
    val qq=MobilePublicQqProvider(transport)
    val netEase=MobilePublicNetEaseProvider(transport)
    val qishui=MobilePublicQishuiProvider(transport)
    val kuwo=MobilePublicKuwoProvider(transport)
    private val netEaseLyrics=MobilePublicNetEaseLyrics(transport)
    private val kugouLyrics=MobilePublicKugouLyrics(transport)
    suspend fun getDirectLyrics(track:Track):ParsedLyrics=when(track.source) {
        MusicSource.WY -> netEaseLyrics.getLyric(track.songmid)
        MusicSource.TX -> qq.fetchLyrics(track.songmid)
        MusicSource.KG -> kugouLyrics.getLyric(track)
        MusicSource.KW -> kuwo.getLyric(track.songmid)
        MusicSource.SODA -> qishui.getLyric(track.songmid)
        else -> ParsedLyrics()
    }
    /** Original Android order: direct, resolved track and attached alternatives, then bounded same-song search. */
    suspend fun fetchLyrics(track:Track,resolvedTrack:Track?=null):ParsedLyrics {
        if(track.isLocal || track.source==MusicSource.HTTPS)return ParsedLyrics()
        val attemptedKeys=HashSet<String>()
        suspend fun fetchDirect(target:Track):ParsedLyrics {
            if(target.isLocal || target.source !in setOf(MusicSource.WY,MusicSource.TX,MusicSource.KG,MusicSource.KW,MusicSource.SODA))return ParsedLyrics()
            val id=target.songmid.trim().ifEmpty {if(target.source==MusicSource.KG)target.hash.orEmpty() else ""}
            if(id.isEmpty() || !attemptedKeys.add("${target.source.code}:$id"))return ParsedLyrics()
            return getDirectLyrics(target)
        }
        val direct=fetchDirect(track)
        if(!direct.isEmpty)return direct
        for(candidate in listOfNotNull(resolvedTrack)+track.alternates) {
            val parsed=fetchDirect(candidate)
            if(!parsed.isEmpty)return parsed
        }
        if(track.title.isBlank())return ParsedLyrics()
        val primaryArtist=ArtistParser.extractArtists(track).firstOrNull().orEmpty()
        val query="${track.title} $primaryArtist".trim()
        if(query.isEmpty())return ParsedLyrics()

        // Keep the phone's top-two compatible matches per platform.
        suspend fun tryPlatform(candidates:List<Track>):ParsedLyrics {
            val matched=candidates.filter { candidate ->
                candidate.songmid.isNotBlank() &&
                    "${candidate.source.code}:${candidate.songmid}" !in attemptedKeys &&
                    isTrackMatch(track,candidate,maxDurationDiffMs=10_000L)
            }.take(2)
            for(candidate in matched) {
                val parsed=fetchDirect(candidate)
                if(!parsed.isEmpty)return parsed
            }
            return ParsedLyrics()
        }
        val wyCandidates=suspendRunCatching{netEase.search(query,1,5)}.getOrDefault(emptyList())
        val wyLyrics=tryPlatform(wyCandidates)
        if(!wyLyrics.isEmpty)return wyLyrics
        val qqCandidates=suspendRunCatching{qq.search(query,1,5)}.getOrDefault(emptyList())
        return tryPlatform(qqCandidates)
    }

    /** Title + primary artist online lyrics match, also usable for local tracks without a direct platform id. */
    suspend fun fetchLyricsByQuery(track:Track):ParsedLyrics {
        if(track.title.isBlank())return ParsedLyrics()
        val primaryArtist=ArtistParser.extractArtists(track).firstOrNull().orEmpty()
        val query="${track.title} $primaryArtist".trim()
        if(query.isEmpty())return ParsedLyrics()
        suspend fun tryPlatform(candidates:List<Track>):ParsedLyrics {
            val matched=candidates.filter { candidate ->
                candidate.songmid.isNotBlank() && !candidate.isLocal && candidate.source!=MusicSource.HTTPS &&
                    isTrackMatch(track,candidate,maxDurationDiffMs=10_000L)
            }.take(2)
            for(candidate in matched) {
                val parsed=suspendRunCatching{getDirectLyrics(candidate)}.getOrDefault(ParsedLyrics())
                if(!parsed.isEmpty)return parsed
            }
            return ParsedLyrics()
        }
        val wyLyrics=tryPlatform(suspendRunCatching{netEase.search(query,1,5)}.getOrDefault(emptyList()))
        if(!wyLyrics.isEmpty)return wyLyrics
        return tryPlatform(suspendRunCatching{qq.search(query,1,5)}.getOrDefault(emptyList()))
    }

    val availableDiscoverySources=setOf(MusicSource.WY,MusicSource.TX,MusicSource.KW,MusicSource.SODA)
    val supportedSearchSources=listOf(MusicSource.WY,MusicSource.TX,MusicSource.KW,MusicSource.KG)
    fun getLeaderboards(source:MusicSource):List<LeaderboardItem> = when(source) {
        MusicSource.WY -> netEase.leaderboards
        MusicSource.TX -> qq.leaderboards
        MusicSource.KW -> kuwo.leaderboards
        MusicSource.SODA -> qishui.leaderboards
        else -> emptyList()
    }
    suspend fun getHotPlaylists(source:MusicSource):List<OnlinePlaylist> = when(source) {
        MusicSource.WY -> netEase.getHotPlaylists()
        MusicSource.TX -> qq.getHotPlaylists()
        MusicSource.KW -> kuwo.getHotPlaylists()
        MusicSource.SODA -> qishui.getHotPlaylists()
        else -> emptyList()
    }
    suspend fun getPlaylistDetail(source:MusicSource,id:String):MobilePlaylistDetail = when(source) {
        MusicSource.WY -> netEase.getPlaylistDetail(id)
        MusicSource.TX -> qq.getCompletePlaylist(id)
        MusicSource.KW -> kuwo.getPlaylistDetail(id)
        MusicSource.SODA -> qishui.getPlaylistDetail(id)
        else -> error("这一平台没有可直接读取的公开歌单。")
    }
    suspend fun getLeaderboardDetail(board:LeaderboardItem):MobilePlaylistDetail =
        when(board.source) {
            MusicSource.TX -> qq.getLeaderboardDetail(board)
            MusicSource.KW -> kuwo.getLeaderboardDetail(board)
            MusicSource.SODA -> qishui.getLeaderboardDetail(board)
            MusicSource.WY -> netEase.getPlaylistDetail(board.bangId)
            else -> error("这一平台没有可直接读取的公开榜单。")
        }

    suspend fun getAlbumDetail(track:Track,localCandidates:List<Track> = emptyList()):MobilePlaylistDetail {
        if(track.isLocal) {
            val albumKey=normalizeText(track.album)
            val albumId=track.albumId?.takeIf{it.isNotBlank()}
            val matches=localCandidates.filter { candidate ->
                (albumId!=null && candidate.albumId==albumId) ||
                    (albumKey.isNotEmpty() && normalizeText(candidate.album)==albumKey)
            }
            val tracks=(listOf(track)+matches).distinctBy(Track::id)
            return MobilePlaylistDetail(albumPlaylistMeta(track,tracks),tracks)
        }

        val wyAlbumId=track.albumId?.trim().orEmpty()
        val txAlbumMid=track.albumMid?.trim().orEmpty()
        val direct=when {
            track.source==MusicSource.WY && wyAlbumId.isNotEmpty() ->
                suspendRunCatching{netEase.getAlbumDetail(wyAlbumId)}.getOrNull()
            track.source==MusicSource.TX && txAlbumMid.isNotEmpty() ->
                suspendRunCatching{qq.getAlbumDetail(txAlbumMid)}.getOrNull()
            else -> null
        }
        if(direct!=null && direct.tracks.isNotEmpty()) {
            val cover=direct.playlist.coverUrl.takeIf{it.isNotBlank()}?:track.coverUrl?.takeIf{it.isNotBlank()}
            val filled=if(cover!=null) direct.tracks.map{if(it.coverUrl.isNullOrBlank()) it.copy(coverUrl=cover) else it} else direct.tracks
            return MobilePlaylistDetail(direct.playlist.copy(coverUrl=cover.orEmpty(),trackCount=filled.size),filled)
        }

        val primaryArtist=ArtistParser.extractArtists(track).firstOrNull().orEmpty()
        val query="${track.album} $primaryArtist".trim()
        val candidates=suspendRunCatching{searchAggregated(query,limitPerPlatform=15)}.getOrDefault(emptyList())
        val albumKey=normalizeText(track.album)
        val artistKeys=ArtistParser.extractArtists(track).map{it.lowercase()}.toSet()
        fun exactAlbum(candidate:Track):Boolean =
            (!track.albumId.isNullOrBlank() && candidate.albumId==track.albumId) ||
                (!track.albumMid.isNullOrBlank() && candidate.albumMid==track.albumMid) ||
                (albumKey.isNotEmpty() && normalizeText(candidate.album)==albumKey)
        fun keywordMatch(candidate:Track):Boolean {
            val candidateAlbum=normalizeText(candidate.album)
            val albumMatch=albumKey.isNotEmpty() && candidateAlbum.isNotEmpty() &&
                (candidateAlbum.contains(albumKey) || albumKey.contains(candidateAlbum))
            val candidateArtists=ArtistParser.extractArtists(candidate).map{it.lowercase()}
            val artistMatch=artistKeys.any{key->key in candidateArtists || candidate.artist.lowercase().contains(key)}
            return albumMatch || artistMatch
        }
        var picked=candidates.filter(::exactAlbum)
        if(picked.size<2)picked=(picked+candidates.filter(::keywordMatch)).distinctBy(Track::id)
        val dedupedPicked=picked.filter{candidate->
            candidate.id!=track.id && !LxTrackMatch.isTrackMatch(track,candidate)
        }
        val rawTracks=(listOf(track)+dedupedPicked).distinctBy(Track::id)
        val meta=albumPlaylistMeta(track,rawTracks)
        val fallbackCover=meta.coverUrl.takeIf{it.isNotBlank()}
        val tracks=if(fallbackCover!=null) {
            rawTracks.map{if(it.coverUrl.isNullOrBlank()) it.copy(coverUrl=fallbackCover) else it}
        } else rawTracks
        return MobilePlaylistDetail(meta.copy(trackCount=tracks.size),tracks)
    }

    private fun albumPlaylistMeta(track:Track,tracks:List<Track>):OnlinePlaylist {
        val coverUrl=tracks.firstNotNullOfOrNull{it.coverUrl?.takeIf(String::isNotBlank)}?:track.coverUrl.orEmpty()
        val id=when(track.source) {
            MusicSource.WY -> track.albumId?.takeIf{it.isNotBlank()}?:track.id
            MusicSource.TX -> track.albumMid?.takeIf{it.isNotBlank()}?:track.id
            else -> track.album.trim().ifBlank{track.id}
        }
        return OnlinePlaylist(
            id=id,
            name=track.album.trim().ifBlank{"未知专辑"},
            coverUrl=coverUrl,
            author=ArtistParser.extractArtists(track).joinToString(" / ").ifBlank{track.artist},
            playCount="",
            description="",
            trackCount=tracks.size,
            source=track.source
        )
    }

    suspend fun searchSinglePlatform(source:MusicSource,query:String,page:Int,limit:Int):List<Track> =
        when(source) {
            MusicSource.WY -> netEase.search(query,page,limit)
            MusicSource.TX -> qq.search(query,page,limit)
            MusicSource.KW -> kuwo.search(query,page,limit)
            MusicSource.KG -> kugouLyrics.search(query,page,limit)
            else -> emptyList()
        }

    suspend fun searchAggregated(query:String,limitPerPlatform:Int=15):List<Track> =
        searchWithAvailability(query,limitPerPlatform).tracks

    /**
     * Mirror mobile rank interleaving and matching without inventing results for an upstream failure.
     * A platform error is transient UI state, never stored in profiles, in history, or in synchronized lists.
     */
    suspend fun searchWithAvailability(query:String,limitPerPlatform:Int=15):MobileCatalogueSearchResult = coroutineScope {
        val outcomes=supportedSearchSources.map { platform ->
            async { platform to suspendRunCatching { searchSinglePlatform(platform,query,1,limitPerPlatform) } }
        }.awaitAll()
        val batches=outcomes.map{it.second.getOrDefault(emptyList())}
        val unavailable=outcomes.filter{it.second.isFailure}.map{it.first}

        // Interleave by rank so top matches from all platforms surface fairly
        val interleaved = mutableListOf<Track>()
        val maxLen = batches.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            batches.forEach { batch ->
                if (i < batch.size) interleaved.add(batch[i])
            }
        }

        // Group only truly equivalent cross-platform tracks (never collapsing distinct durations or same-platform tracks)
        val groups = mutableListOf<MutableList<Track>>()
        val keyBuckets = HashMap<String, MutableList<MutableList<Track>>>()

        interleaved.forEach { track ->
            val key = normalizeKey(track.title, track.artist)
            val buckets = keyBuckets.getOrPut(key) { mutableListOf() }
            val matchingGroup = buckets.firstOrNull { group ->
                val head = group.first()
                group.none { it.source == track.source } &&
                    !hasVariantMismatch(head.title, track.title) &&
                    (head.durationMs <= 0L || track.durationMs <= 0L || abs(head.durationMs - track.durationMs) <= 12_000L)
            }
            if (matchingGroup != null) {
                matchingGroup.add(track)
            } else {
                val newGroup = mutableListOf(track)
                buckets.add(newGroup)
                groups.add(newGroup)
            }
        }

        MobileCatalogueSearchResult(groups.map { group -> selectPrimaryAndAlternates(group) },unavailable)
    }

    /**
     * Searches other platforms for equivalent tracks to enable silent cross-platform fallback.
     */
    suspend fun findAlternativeTracks(track: Track, allowedPlatformCodes: Set<String>): List<Track> = coroutineScope {
        val targetPlatforms = supportedSearchSources
            .filter { it != track.source && it.code in allowedPlatformCodes }
        if (targetPlatforms.isEmpty()) return@coroutineScope emptyList()

        val fTitle = normalizeText(track.title)
        if (fTitle.isEmpty()) return@coroutineScope emptyList()

        val primaryArtist = ArtistParser.extractArtists(track).firstOrNull().orEmpty()
        val query = "${track.title} $primaryArtist".trim()

        val candidates = targetPlatforms.map { platform ->
            async { suspendRunCatching { searchSinglePlatform(platform, query, 1, 10) }.getOrDefault(emptyList()) }
        }.awaitAll().flatten()

        candidates.filter { candidate ->
            isTrackMatch(track, candidate)
        }.sortedWith(
            compareBy<Track> { if (normalizeText(it.title) == fTitle) 0 else 1 }
                .thenByDescending { platformPriority(it.source) }
                .thenBy { candidate ->
                    if (track.durationMs > 0L && candidate.durationMs > 0L) {
                        abs(track.durationMs - candidate.durationMs)
                    } else {
                        3000L
                    }
                }
        )
    }


    private fun normalizeKey(title: String, artist: String):String {
        val sortedArtists=artistTokens(artist).sorted().joinToString("_")
        return "${normalizeText(title)}_$sortedArtists"
    }
}
