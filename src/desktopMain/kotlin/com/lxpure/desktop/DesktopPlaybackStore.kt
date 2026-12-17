package com.lxpure.desktop

import com.lxpure.music.core.sync.DesktopProfileProtection
import com.lxpure.music.core.sync.privateRoot
import com.lxpure.music.core.sync.readBoundedFile
import com.lxpure.music.core.sync.writeAtomic
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.ThemeMode
import com.lxpure.music.domain.model.RepeatMode
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Path

internal const val DESKTOP_PERSISTED_QUEUE_SIZE=5_000
internal const val DESKTOP_RECENT_PLAYBACK_SIZE=200
internal const val DESKTOP_SEARCH_HISTORY_SIZE=50

// Port Android v1.1.19 PlaybackSessionStore.sliceQueueForPersistence: preserve the active
// track and exact relative order, rather than taking a prefix and shifting the saved cursor.
internal fun sliceDesktopQueueForPersistence(queue:List<Track>,currentIndex:Int):Pair<List<Track>,Int> {
    if(queue.isEmpty())return emptyList<Track>() to -1
    val safeIdx=currentIndex.coerceIn(0,queue.lastIndex)
    if(queue.size<=DESKTOP_PERSISTED_QUEUE_SIZE)return queue to safeIdx
    val half=DESKTOP_PERSISTED_QUEUE_SIZE/2
    var start=(safeIdx-half).coerceAtLeast(0)
    var end=start+DESKTOP_PERSISTED_QUEUE_SIZE
    if(end>queue.size) {
        end=queue.size
        start=(end-DESKTOP_PERSISTED_QUEUE_SIZE).coerceAtLeast(0)
    }
    return queue.subList(start,end) to (safeIdx-start)
}

internal fun restoredAndroidResumePosition(savedMs:Long,durationMs:Long):Long {
    val position=savedMs.coerceAtLeast(0L)
    return if(durationMs>5_000L && position>=durationMs-1_500L)(durationMs-2_000L).coerceAtLeast(0L)
    else if(durationMs>0L && position>durationMs)durationMs
    else position
}

@Serializable
internal data class DesktopPlaybackProfile(
    val local: List<Track> = emptyList(),
    val recent: List<Track> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    val localPlaylists: List<DesktopLocalPlaylist> = emptyList(),
    val networkPlaylists: List<DesktopNetworkPlaylist> = emptyList(),
    val localLoved: Set<String> = emptySet(),
    val queue: List<Track> = emptyList(),
    val queueIndex: Int = -1,
    val resumeMs: Long = 0L,
    val quality: AudioQuality = AudioQuality.FLAC,
    val repeatMode: RepeatMode = RepeatMode.LIST_LOOP,
    val automaticCrossPlatform: Boolean = true,
    val noAutoStart: Boolean = true,
    val theme: ThemeMode = ThemeMode.DARK,
    val showLyricTranslation: Boolean = true,
    val onlineLyrics: Boolean = false,
    val animatedCover: Boolean = true,
    val gain: Float = 1f,
    val queueSource: PlaybackQueueSource? = null,
    val meteredDataSaver: Boolean = true,
    val privatePlaylistRows: List<DesktopPrivatePlaylist> = emptyList()
) {
    fun supported(): DesktopPlaybackProfile {
        val (safe,safeIndex)=sliceDesktopQueueForPersistence(queue,queueIndex)
        return copy(local = local.asSequence().filter(Track::isLocal).distinctBy(Track::id).take(2500).toList(),
            recent = recent.distinctBy(Track::id).take(DESKTOP_RECENT_PLAYBACK_SIZE),
            searchHistory=searchHistory.mapNotNull(::safeSearchTerm).distinct().take(DESKTOP_SEARCH_HISTORY_SIZE),
            localLoved=localLoved.take(2500).toSet(),
            localPlaylists=localPlaylists.mapNotNull(DesktopLocalPlaylist::valid)
                .distinctBy(DesktopLocalPlaylist::id).take(MAX_LOCAL_PLAYLISTS),
            privatePlaylistRows=privatePlaylistRows.mapNotNull(DesktopPrivatePlaylist::valid)
                .distinctBy(DesktopPrivatePlaylist::id).take(com.lxpure.music.domain.model.LibraryLimits.MAX_TOTAL_PLAYLISTS),
            networkPlaylists=networkPlaylists.mapNotNull(DesktopNetworkPlaylist::valid).distinctBy(DesktopNetworkPlaylist::id)
                .take(MAX_NETWORK_PLAYLISTS),
            // Legacy Windows profiles can contain a cursor without a usable queue. Keep the
            // protected value, but do not attach it to a different track on startup.
            queue=safe,queueIndex=safeIndex.takeIf{queueIndex in queue.indices}?:-1,resumeMs=resumeMs.coerceAtLeast(0),
            queueSource=queueSource?.normalizedDesktopOrigin()?.takeIf {safe.isNotEmpty()},
            gain=if(gain.isFinite())gain.coerceIn(0f,1f) else 1f)
    }
}

internal fun safeSearchTerm(raw:String):String? =
    raw.trim().take(120).takeIf { it.isNotBlank() && it.none(Char::isISOControl) }

internal class DesktopPlaybackStore(profile:Path) {
    private val root=privateRoot(profile)
    private val protection=DesktopProfileProtection(root)
    private val file=root.resolve("playback.v1.protected")
    private val maxSize=13_500_000L
    private val json=Json { ignoreUnknownKeys=true }
    @Synchronized fun load():DesktopPlaybackProfile {
        val encrypted=readBoundedFile(file,maxSize) ?: return DesktopPlaybackProfile()
        val bytes=protection.protect(encrypted,false)
        return try { json.decodeFromString<DesktopPlaybackProfile>(bytes.decodeToString()).supported() }
        finally { bytes.fill(0) }
    }
    @Synchronized fun save(value:DesktopPlaybackProfile) {
        val bytes=json.encodeToString(value.supported()).encodeToByteArray()
        try {
            require(bytes.size+1024<=maxSize) {"播放记录超出本机上限。"}
            writeAtomic(file,protection.protect(bytes,true))
        } finally { bytes.fill(0) }
    }
}
