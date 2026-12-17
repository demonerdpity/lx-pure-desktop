package com.lxpure.desktop

import com.lxpure.music.core.sync.LxRemoteList
import com.lxpure.music.core.sync.LxSyncException
import com.lxpure.music.core.sync.lxListFingerprint
import com.lxpure.music.core.sync.lxObjects
import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.Serializable

// Android v1.1.19 keeps rows that cannot be represented on the LX wire in Room. The desktop
// equivalent lives only in the encrypted playback profile, never in the snapshot or queued deltas.
@Serializable
internal data class DesktopPrivatePlaylistRow(val track:Track,val priorWireRows:Int)

@Serializable
internal data class DesktopPrivatePlaylist(
    val id:String,val title:String,val projection:String?,
    val rows:List<DesktopPrivatePlaylistRow>
) {
    fun valid():DesktopPrivatePlaylist? {
        if(!validPrivateListId(id) || title.length !in 1..140 || title.any(Char::isISOControl))return null
        val cleanRows=rows.filter {
            it.priorWireRows in 0..LibraryLimits.MAX_TRACKS_PER_PLAYLIST && validPrivatePlaylistTrack(it.track)
        }.distinctBy{it.track.id}.take(LibraryLimits.MAX_TRACKS_PER_PLAYLIST)
        if(cleanRows.isEmpty())return null
        return copy(rows=cleanRows,projection=projection?.takeIf{it.matches(Regex("[a-f0-9]{64}"))})
    }
}

private fun validPrivateListId(id:String)=id.length in 1..256 && id.any{!it.isWhitespace()} &&
    id !in setOf("love","temp") && id.none(Char::isISOControl)
private fun validPrivatePlaylistTrack(track:Track)=track.id.length in 1..512 && track.id.none(Char::isISOControl) &&
    track.title.trim().length in 1..512 && (track.localUri?.length ?:0)<=8192

internal data class DesktopPlaylistView(
    val id:String,val title:String,val wire:LxRemoteList?,val wireIndex:Int?,val privateRows:DesktopPrivatePlaylist?
) {
    val detached:Boolean get()=wire==null
    val editable:Boolean get()=id !in setOf("default","love")
    val projection:String? by lazy {
        wire?.let {lxListFingerprint(it.name+":"+wireIndex,listOf(lxObjects(it.tracks).toString()))}
    }
    val tracks:List<Track> by lazy {
        val local=visiblePrivateRows
        val remote=wireTracks.take((LibraryLimits.MAX_TRACKS_PER_PLAYLIST-local.size).coerceAtLeast(0))
        if(local.isEmpty())return@lazy remote
        // Android projects shared rows first when a fresh remote view replaces the old view.
        if(projection==null || projection!=privateRows?.projection)return@lazy remote+local.map{it.track}
        val perSlot=local.groupBy{it.priorWireRows.coerceAtMost(remote.size)}
        buildList {
            for(index in 0..remote.size) {
                perSlot[index]?.forEach{add(it.track)}
                remote.getOrNull(index)?.let(::add)
            }
        }
    }
    private val wireTracks:List<Track> by lazy {wire?.importableTracks().orEmpty()}
    private val wireIds:Set<String> by lazy {wireTracks.mapTo(hashSetOf(),Track::id)}
    private val visiblePrivateRows:List<DesktopPrivatePlaylistRow> by lazy {privateRows?.rows.orEmpty().filterNot{it.track.id in wireIds}}
    fun isPrivate(trackId:String):Boolean=visiblePrivateRows.any{it.track.id==trackId}
    val subtitle:String get()=if(detached)"共 ${tracks.size} 首 · 仅本机" else "共 ${tracks.size} 首"
}

internal fun desktopPlaylistViews(
    wire:List<LxRemoteList>,privateLists:List<DesktopPrivatePlaylist>
):List<DesktopPlaylistView> {
    val byId=privateLists.associateBy(DesktopPrivatePlaylist::id)
    val liveIds=wire.mapTo(hashSetOf(),LxRemoteList::id)
    return wire.mapIndexed {index,list->DesktopPlaylistView(list.id,list.name,list,index,byId[list.id])}+
        privateLists.filter{it.id !in liveIds}.map{DesktopPlaylistView(it.id,it.title,null,null,it)}
}

internal enum class PrivatePlaylistChange { ADDED, DUPLICATE, REMOVED, MOVED, BOUNDARY }

internal fun planPrivatePlaylistAdd(list:DesktopPlaylistView,track:Track):DesktopPrivatePlaylist? {
    if(!validPrivatePlaylistTrack(track) || (list.wire!=null && toLxTrack(track)!=null))
        throw LxSyncException("此曲目不能作为当前歌单的本机条目。")
    if(list.tracks.any{it.id==track.id})return null
    if(list.tracks.size>=LibraryLimits.MAX_TRACKS_PER_PLAYLIST)throw LxSyncException("歌单已达 5000 首上限。")
    return privateListFromOrder(list,listOf(track)+list.tracks,
        list.privateRows?.rows.orEmpty().mapTo(hashSetOf()){it.track.id}+track.id)
}

internal fun privateListFromOrder(list:DesktopPlaylistView,tracks:List<Track>,privateIds:Set<String>):DesktopPrivatePlaylist? {
    var wireSeen=0
    val seen=hashSetOf<String>()
    val sharedIds=list.wire?.importableTracks().orEmpty().mapTo(hashSetOf(),Track::id)
    val entries=tracks.mapNotNull {track->
        if(track.id in privateIds && track.id !in sharedIds)DesktopPrivatePlaylistRow(track,wireSeen).also{seen.add(track.id)}
        else {wireSeen++;null}
    }+list.privateRows?.rows.orEmpty().filter {it.track.id in privateIds && it.track.id !in seen}
    if(entries.isEmpty())return null
    return DesktopPrivatePlaylist(list.id,list.title,list.projection,entries).valid()
        ?: throw LxSyncException("无法安全保存本机歌单。")
}
