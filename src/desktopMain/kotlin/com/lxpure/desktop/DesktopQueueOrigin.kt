package com.lxpure.desktop

import com.lxpure.music.domain.model.LeaderboardItem
import com.lxpure.music.domain.model.OnlinePlaylist
import com.lxpure.music.domain.model.PlaybackQueueSource
import com.lxpure.music.domain.model.QueueSourceType

private val collectionOrigins=mapOf(
    "我喜欢的" to QueueSourceType.FAVORITES,"本地音乐" to QueueSourceType.LOCAL,
    "离线下载" to QueueSourceType.DOWNLOADS,"最近播放" to QueueSourceType.HISTORY
)
internal fun collectionOrigin(title:String):PlaybackQueueSource? =
    collectionOrigins[title]?.let{PlaybackQueueSource(it,title)}

internal fun desktopPlaylistOrigin(id:String,title:String)=
    PlaybackQueueSource(QueueSourceType.USER_PLAYLIST,title,desktopPlaylistKey=id).normalizedDesktopOrigin()

private fun safeCaption(raw:String)=raw.trim().filterNot(Char::isISOControl).take(400)
private fun safePlaylistKey(raw:String?)=raw?.takeIf{it.length in 1..256 && it.none(Char::isISOControl)}
internal fun PlaybackQueueSource.normalizedDesktopOrigin():PlaybackQueueSource? {
    val caption=safeCaption(title)
    return when(type) {
        QueueSourceType.USER_PLAYLIST->safePlaylistKey(desktopPlaylistKey)?.let {
            PlaybackQueueSource(type,caption,desktopPlaylistKey=it)
        }
        QueueSourceType.ONLINE_PLAYLIST->onlinePlaylist?.takeIf{safePlaylistKey(it.id)!=null}?.let {
            PlaybackQueueSource(type,caption,onlinePlaylist=it.copy(name=safeCaption(it.name),
                author=safeCaption(it.author),description=it.description.take(4000),coverUrl=it.coverUrl.take(1500)))
        }
        QueueSourceType.LEADERBOARD->leaderboard?.takeIf{safePlaylistKey(it.id)!=null && safePlaylistKey(it.bangId)!=null}?.let {
            PlaybackQueueSource(type,caption,leaderboard=it.copy(name=safeCaption(it.name),subtitle=safeCaption(it.subtitle)))
        }
        QueueSourceType.UNKNOWN->null
        else->PlaybackQueueSource(type,caption)
    }
}
internal sealed interface DesktopQueueOrigin {
    data class Collection(val title:String):DesktopQueueOrigin
    data class SyncedList(val id:String):DesktopQueueOrigin
    data class LocalList(val id:String):DesktopQueueOrigin
    data class NetworkList(val id:String):DesktopQueueOrigin
    data class PublicPlaylist(val data:OnlinePlaylist):DesktopQueueOrigin
    data class Chart(val data:LeaderboardItem):DesktopQueueOrigin
}
/** Use current catalogues for saved IDs; absent sources must never pick a different list. */
internal fun PlaybackQueueSource.resolveDesktopOrigin(synced:Set<String>,local:Set<String>,network:Set<String>):DesktopQueueOrigin? =
    when(type) {
        QueueSourceType.USER_PLAYLIST->desktopPlaylistKey?.let {id->when {
            id in synced->DesktopQueueOrigin.SyncedList(id)
            id in local->DesktopQueueOrigin.LocalList(id)
            id in network->DesktopQueueOrigin.NetworkList(id)
            else->null
        }}
        QueueSourceType.ONLINE_PLAYLIST->onlinePlaylist?.let{DesktopQueueOrigin.PublicPlaylist(it)}
        QueueSourceType.LEADERBOARD->leaderboard?.let{DesktopQueueOrigin.Chart(it)}
        else->collectionOrigins.entries.firstOrNull{it.value==type}?.key?.let(DesktopQueueOrigin::Collection)
    }
