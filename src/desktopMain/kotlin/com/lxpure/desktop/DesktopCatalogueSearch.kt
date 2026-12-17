package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.LxTrackMatch
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track

/** Searches only songs available in the user's already synced/imported catalogues. */
internal object DesktopCatalogueSearch {
    fun query(raw: String, source:MusicSource?, songs:Sequence<Track>):List<Track> {
        val terms = raw.trim().split(Regex("\\s+")).map(LxTrackMatch::normalizeText).filter(String::isNotBlank)
        if (terms.isEmpty()) return emptyList()
        val combined = terms.joinToString("")
        val candidates = songs.take(6_000).distinctBy(Track::id).filter { source==null || it.source==source }
            .mapNotNull { song ->
                val title=LxTrackMatch.normalizeText(song.title)
                val artist=LxTrackMatch.normalizeText(song.artist)
                val album=LxTrackMatch.normalizeText(song.album)
                if(terms.any { it !in title && it !in artist && it !in album }) null
                else {
                    val score=(if(combined==title)100 else if(title.startsWith(combined))55 else if(combined in title)35 else 0) +
                        (if(combined==artist)40 else if(combined in artist)25 else 0) +
                        (if(combined==album)10 else 0)
                    song to score
                }
            }.sortedByDescending { it.second }.take(350).map { it.first }.toList()
        if(source!=null) return candidates.take(250)
        return candidates.groupBy { LxTrackMatch.normalizeText(it.title) }.values.flatMap { exactTitles->
            val groups=mutableListOf<MutableList<Track>>()
            for(track in exactTitles) {
                if(track.isLocal || track.source==MusicSource.HTTPS) {groups+=mutableListOf(track);continue}
                val existing=groups.firstOrNull { same->same.first().let { first->
                    !first.isLocal && first.source!=MusicSource.HTTPS && LxTrackMatch.artistTokens(first.artist).isNotEmpty() &&
                        LxTrackMatch.artistTokens(track.artist).isNotEmpty() && LxTrackMatch.isTrackMatch(first,track)
                } }
                if(existing==null) groups+=mutableListOf(track) else existing.add(track)
            }
            groups.map { fit-> if(fit.size==1)fit.first() else LxTrackMatch.selectPrimaryAndAlternates(fit) }
        }.take(250)
    }
}
