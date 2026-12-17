package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.suspendRunCatching
import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** User-entry actions over Android-style local membership and the existing LX wire ledger. */
internal class DesktopPlaylistCoordinator(
    private val session:DesktopSession,
    private val ledger:DesktopLxLedger
) {
    private val edits=Mutex()
    fun views():List<DesktopPlaylistView> =desktopPlaylistViews(ledger.view.value.lists,session.settings.value.privatePlaylistRows)
    private fun find(id:String):DesktopPlaylistView=views().firstOrNull{it.id==id}?:error("该歌单已不存在。")
    private fun ensureNewList() {
        require(views().count{it.id !in setOf("default","love")}<LibraryLimits.MAX_TOTAL_PLAYLISTS) {
            "歌单总数已达上限，请先删除不需要的歌单。"
        }
    }
    data class Created(val id:String,val message:String?=null)
    suspend fun create(name:String,track:Track?=null):Created=edits.withLock {
        ensureNewList()
        val title=ledger.normalizedPlaylistTitle(name)
        if(track==null)return@withLock Created(ledger.create(title))
        if(toLxTrack(track)!=null)return@withLock Created(ledger.create(title,firstTrack=track),"已创建《$title》并加入歌曲")
        // Android sync excludes private audio. Commit it to the encrypted profile before touching
        // the LX ledger so a guarded/declined sync list creation can never drop the user's track.
        val id=ledger.reservePlaylistId()
        session.addPrivatePlaylistTrack(DesktopPlaylistView(id,title,null,null,null),track)
        val shared=suspendRunCatching{ledger.create(title,requestedId=id)}
        return@withLock Created(id,if(shared.isSuccess)"已创建《$title》并加入歌曲 · 这首歌仅保存在本机"
            else "已创建《$title》并保存在本机；同步列表没有创建。")
    }
    suspend fun add(id:String,track:Track):String=edits.withLock {
        val list=find(id)
        if(list.tracks.any{it.id==track.id})return@withLock "《${track.title}》已在《${list.title}》中"
        require(list.tracks.size<LibraryLimits.MAX_TRACKS_PER_PLAYLIST) {"歌单已达 5000 首上限。"}
        val needsPrivate=list.detached || toLxTrack(track)==null
        if(needsPrivate) {
            if(session.addPrivatePlaylistTrack(list,track)==PrivatePlaylistChange.DUPLICATE)
                return@withLock "《${track.title}》已在《${list.title}》中"
        } else ledger.addTrack(id,track,prepend=true)
        return@withLock if(needsPrivate)"已添加到《${list.title}》 · 这首歌仅保存在本机" else "已添加到《${list.title}》"
    }
    suspend fun move(id:String,trackId:String,direction:Int):Boolean=edits.withLock {
        require(direction==1 || direction==-1)
        val list=find(id)
        val position=list.tracks.indexOfFirst{it.id==trackId}
        if(position<0)return@withLock false
        val neighbor=list.tracks.getOrNull(position+direction)?:return@withLock false
        if(list.isPrivate(trackId) || list.isPrivate(neighbor.id))
            session.movePrivatePlaylistTrack(list,trackId,direction)==PrivatePlaylistChange.MOVED
        else {ledger.shiftTrack(id,trackId,direction);true}
    }
    suspend fun remove(id:String,trackId:String)=edits.withLock {
        val list=find(id)
        val row=list.tracks.firstOrNull{it.id==trackId}?:return@withLock
        if(list.isPrivate(row.id))session.removePrivatePlaylistTrack(list,row.id)
        else ledger.removeTrack(id,row.id)
        Unit
    }
    suspend fun rename(id:String,name:String)=edits.withLock {
        val list=find(id)
        require(list.editable)
        val title=ledger.normalizedPlaylistTitle(name)
        if(!list.detached)ledger.rename(id,title)
        if(list.privateRows!=null)session.updatePrivatePlaylistTitle(list,title)
    }
    suspend fun delete(id:String)=edits.withLock {
        val list=find(id)
        require(list.editable)
        if(!list.detached)ledger.removeList(id)
        session.deletePrivatePlaylist(id)
    }
}
