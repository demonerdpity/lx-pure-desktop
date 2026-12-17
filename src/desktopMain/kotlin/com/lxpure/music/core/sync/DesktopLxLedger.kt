package com.lxpure.music.core.sync

import com.lxpure.music.domain.model.LibraryLimits
import com.lxpure.music.domain.model.Track
import java.nio.file.Path
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString

@Serializable private data class StoredDelta(val n:Long,val target:String?,val data:JsonObject,val expected:String?)
@Serializable private data class LedgerDocument(
    val serverId:String?=null,val snapshot:JsonObject=emptyLxSnapshot,val pending:List<StoredDelta> = emptyList(),
    val next:Long=1L,val cloudSeen:Boolean=false
)
internal class DesktopLxLedger(profile:Path):LxAutoLedger {
    private val lock=Mutex()
    private val file=privateRoot(profile).resolve("playlists.v1.json")
    private val json=Json { ignoreUnknownKeys=true }
    private var document=readBoundedFile(file,20L*1024*1024)?.decodeToString()
        ?.let { json.decodeFromString<LedgerDocument>(it) }?:LedgerDocument()
    private val size=MutableStateFlow(document.pending.size)
    override val count=size.asStateFlow()
    // A fast acknowledgement followed by another edit may keep the same queue size.
    // A monotonic version still wakes the sender if that intermediate empty queue was conflated.
    private val changes=MutableStateFlow(0L)
    override val mutations=changes.asStateFlow()
    val view=MutableStateFlow(parseLxPreview(overlay(document)))
    private fun overlay(doc:LedgerDocument)=overlayLxDeltas(doc.snapshot,doc.pending.map { LxQueuedDelta(it.n,it.target,it.data,it.expected) })
    private fun persist(doc:LedgerDocument) {
        val raw=json.encodeToString(doc).encodeToByteArray()
        if(raw.size>20*1024*1024) throw LxSyncException("本机歌单已达安全容量上限。")
        val projected=parseLxPreview(overlay(doc))
        writeAtomic(file,raw)
        val changed=document.pending!=doc.pending
        document=doc
        view.value=projected
        size.value=doc.pending.size
        if(changed) changes.value++
    }

    override suspend fun activate(serverId:String,snapshot:JsonObject):String? = lock.withLock {
        val doc=document
        val remote=parseLxPreview(snapshot)
        val observed=remote.hasCloudContent()
        if(doc.serverId!=null && doc.serverId!=serverId) throw LxSyncException("服务器身份有变化，已保护本机歌单。")
        if(doc.cloudSeen && !observed) throw LxSyncException("服务器突然返回空库，已保留本机数据。")
        var next=doc.next
        val pending=doc.pending.toMutableList()
        if(doc.serverId==null && remote.writtenDataGuard==null) {
            var predicted=snapshot
            fun merge(id:String, action:JsonObject) {
                val plan=planLxDelta(predicted,action,null)
                when(plan) {
                    is LxDecision.Send -> {
                        if(pending.size>=1024) throw LxSyncException("首次合并修改过多，已保留本机歌单。")
                        pending+=StoredDelta(next++,id,plan.action,null)
                        predicted=applyLxDelta(predicted,plan.action)
                    }
                    is LxDecision.Conflict -> throw LxSyncException(plan.text)
                    LxDecision.Done -> Unit
                }
            }
            val local=parseLxPreview(doc.snapshot)
            // Add local custom lists and missing tracks. Never rename cloud lists or omit their unknown fields.
            for (item in local.lists.asReversed()) {
                if(lxList(predicted,item.id)==null) merge(item.id,lxCreate(item.id,item.name))
                boundedLxBatches(item.tracks.filter { fromLxTrack(it)!=null }).forEach { rows ->
                    if(rows.isNotEmpty()) merge(item.id,lxTrackAdd(item.id,rows,prepend=false))
                }
            }
        } else if (doc.serverId==null && parseLxPreview(doc.snapshot).hasCloudContent()) {
            // A malformed remote library must not replace the only copy of local data.
            throw LxSyncException(requireNotNull(remote.writtenDataGuard) + " 本机歌单未修改。")
        }
        persist(doc.copy(serverId=serverId,snapshot=snapshot,pending=pending,next=next,cloudSeen=doc.cloudSeen||observed))
        remote.writtenDataGuard
    }
    override suspend fun project(snapshot:JsonObject,completed:Long?):String?=lock.withLock {
        val remote=parseLxPreview(snapshot)
        persist(document.copy(snapshot=snapshot,pending=document.pending.filterNot { it.n==completed },
            // A legitimate explicit delete can clear the server. A suspicious empty reconnect is handled in activate.
            cloudSeen=remote.hasCloudContent()))
        remote.writtenDataGuard
    }
    override suspend fun next():LxQueuedDelta? = lock.withLock {
        document.pending.firstOrNull()?.let { LxQueuedDelta(it.n,it.target,it.data,it.expected) }
    }
    override suspend fun discard(sequence:Long) = lock.withLock {
        if(document.pending.firstOrNull()?.n!=sequence) return@withLock
        persist(document.copy(pending=document.pending.drop(1)))
    }
    override suspend fun disconnect() = lock.withLock {
        persist(document.copy(serverId=null,snapshot=overlay(document),pending=emptyList(),cloudSeen=false))
    }
    fun reservePlaylistId():String="lx_desk_"+UUID.randomUUID().toString().replace("-","")
    fun normalizedPlaylistTitle(name:String):String = name.trim()
        .takeIf {it.length in 1..120 && it.none(Char::isISOControl)}
        ?:throw LxSyncException("请输入 1 至 120 个字的歌单名。")
    // Match Android's create-with-first-track transaction instead of two unrelated UI writes.
    // The track must be representable before anything is enqueued.
    suspend fun create(name:String,firstTrack:Track?=null,requestedId:String?=null):String {
        val title=normalizedPlaylistTitle(name)
        val id=requestedId?:reservePlaylistId()
        require(id.matches(Regex("lx_desk_[a-f0-9]{32}")))
        val first=firstTrack?.let {toLxTrack(it) ?: throw LxSyncException("此曲目只能保存在本机。")}
        lock.withLock {
            val doc=document
            var snapshot=overlay(doc)
            val changes=buildList {
                add(lxCreate(id,title))
                if(first!=null)add(lxTrackAdd(id,listOf(first),prepend=false))
            }
            parseLxPreview(snapshot).writtenDataGuard?.let{throw LxSyncException(it)}
            if(lxList(snapshot,id)!=null)throw LxSyncException("歌单编号重复，未修改现有资料。")
            val pending=doc.pending.toMutableList()
            var next=doc.next
            for(change in changes) when(val plan=planLxDelta(snapshot,change,null)) {
                is LxDecision.Send -> {
                    if(doc.serverId!=null) {
                        if(pending.size>=1024)throw LxSyncException("待同步修改太多，未创建歌单。")
                        pending+=StoredDelta(next++,id,plan.action,null)
                    }
                    snapshot=applyLxDelta(snapshot,plan.action)
                }
                is LxDecision.Conflict -> throw LxSyncException(plan.text)
                LxDecision.Done -> throw LxSyncException("无法创建歌单，未修改现有资料。")
            }
            if(doc.serverId==null)persist(doc.copy(snapshot=snapshot))
            else persist(doc.copy(pending=pending,next=next))
        }
        return id
    }
    suspend fun importBackup(backup:LxBackupPreview):LxBackupResult=lock.withLock {
        val doc=document
        var predicted=overlay(doc)
        val existing=parseLxPreview(predicted)
        existing.writtenDataGuard?.let { throw LxSyncException(it) }
        val pending=doc.pending.toMutableList()
        var next=doc.next
        val made=mutableListOf<String>()
        var present=0
        fun append(id:String,action:JsonObject) {
            when(val plan=planLxDelta(predicted,action,null)) {
                LxDecision.Done -> Unit
                is LxDecision.Conflict -> throw LxSyncException(plan.text)
                is LxDecision.Send -> {
                    if(doc.serverId!=null) {
                        if(pending.size>=1024) throw LxSyncException("待同步修改太多；未导入任何内容，请先重连。")
                        pending+=StoredDelta(next++,id,plan.action,null)
                    }
                    predicted=applyLxDelta(predicted,plan.action)
                }
            }
        }
        // list_create inserts at the top: process in reverse so the original order remains intact.
        for(list in backup.lists.asReversed()) {
            val ids=list.songs.map { requireNotNull(it.string("id")) }
            val id="lx_desk_import_"+lxListFingerprint(list.sourceId+"\u001f"+list.name,ids).take(32)
            val unchanged=existing.lists.any { it.id==list.sourceId && it.name==list.name && lxTrackIds(it)==ids }
            if(unchanged || lxList(predicted,id)!=null) { present++;continue }
            append(id,lxCreate(id,list.name))
            boundedLxBatches(list.songs).forEach { append(id,lxTrackAdd(id,it,prepend=false)) }
            made.add(0,id)
        }
        if(made.isNotEmpty()) {
            if(doc.serverId==null) persist(doc.copy(snapshot=predicted))
            else persist(doc.copy(pending=pending,next=next))
        }
        LxBackupResult(made,present)
    }
    suspend fun rename(id:String,name:String) {
        require(id!="default" && id!="love")
        val title=normalizedPlaylistTitle(name)
        edit(id) { x -> lxAction("list_update",lxObjects(listOf(lxMetadata(id,title)))) to requireNotNull(lxList(x,id)).name }
    }
    suspend fun removeList(id:String) {
        if(id=="default"||id=="love") throw LxSyncException("不能删除内置歌单。")
        edit(id) { x ->
            val list=lxList(x,id)?:throw LxSyncException("该歌单不存在。")
            lxAction("list_remove",lxStrings(listOf(id))) to lxListFingerprint(list.name,lxTrackIds(list))
        }
    }
    suspend fun shiftList(id:String,offset:Int) {
        require(offset==1 || offset==-1)
        edit(id) { snapshot ->
            val order=lxUserLists(snapshot).map { requireNotNull(it.string("id")) }
            val from=order.indexOf(id)
            if(from<0) throw LxSyncException("找不到要移动的自建歌单。")
            val destination=(from+offset).coerceIn(order.indices)
            lxMove(null,destination,listOf(id)) to lxListFingerprint("",order)
        }
    }
    suspend fun setFavorite(song:Track,active:Boolean) {
        if(active) addTrack("love",song,true) else removeTrack("love",song.id)
    }
    suspend fun addTrack(target:String,song:Track,prepend:Boolean=false) {
        if(song.isLocal) throw LxSyncException("本地音频不上传到洛雪服务器。")
        edit(target) { state ->
            val item=parseLxPreview(state).lists.asSequence().flatMap { it.tracks.asSequence() }
                .firstOrNull { it.string("id")==song.id } ?: toLxTrack(song)
                ?: throw LxSyncException("这首歌没有可同步的平台 ID。")
            lxTrackAdd(target,listOf(item),prepend) to null
        }
    }
    suspend fun removeTrack(target:String,trackId:String) {
        edit(target) { lxTrackRemove(target,listOf(trackId)) to null }
    }
    suspend fun shiftTrack(target:String,trackId:String,delta:Int) {
        require(delta==1 || delta==-1)
        edit(target) { state ->
            val ids=lxTrackIds(lxList(state,target) ?: throw LxSyncException("该歌单不存在。"))
            val index=ids.indexOf(trackId)
            val next=(index+delta).coerceIn(0,ids.lastIndex.coerceAtLeast(0))
            if(index<0) throw LxSyncException("该曲目已不在歌单里。")
            lxMove(target,next,listOf(trackId)) to lxListFingerprint(target,ids)
        }
    }
    private suspend fun edit(target:String,build:(JsonObject)->Pair<JsonObject,String?>) = lock.withLock {
        val doc=document
        val projected=overlay(doc)
        val (e,expected)=build(projected)
        when(val check=planLxDelta(projected,e,expected)) {
            LxDecision.Done -> Unit
            is LxDecision.Conflict -> throw LxSyncException(check.text)
            is LxDecision.Send -> {
                if(doc.serverId==null) persist(doc.copy(snapshot=applyLxDelta(doc.snapshot,check.action)))
                else {
                    if(doc.pending.size>=1024) throw LxSyncException("待同步修改太多，请先重连。")
                    persist(doc.copy(pending=doc.pending+StoredDelta(doc.next,target,check.action,expected),next=doc.next+1))
                }
            }
        }
    }
}

/** Match the Android client's guard on queued list additions and retain input order. */
internal fun boundedLxBatches(songs:List<JsonObject>):List<List<JsonObject>> = buildList {
    var bytes=0
    var batch=mutableListOf<JsonObject>()
    for(item in songs) {
        val size=item.toString().encodeToByteArray().size
        if(batch.isNotEmpty() && (batch.size>=100 || bytes+size>128_000)) {
            add(batch);batch=mutableListOf();bytes=0
        }
        batch.add(item);bytes+=size
    }
    if(batch.isNotEmpty()) add(batch)
}
