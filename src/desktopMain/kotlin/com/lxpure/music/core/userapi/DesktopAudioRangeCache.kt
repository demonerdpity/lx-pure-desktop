package com.lxpure.music.core.userapi

import com.lxpure.music.core.sync.privateRoot
import com.lxpure.music.core.sync.readBoundedFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import okhttp3.HttpUrl

/**
 * Desktop equivalent of Android's bounded disk-backed playback cache. Every new stream is
 * authorized and revalidated by the actual source before a matching strong-ETag page is reused.
 * Nothing is downloaded in the background or outside playback. Filenames contain only a hash
 * and a byte offset, never URLs, source names, cookies or tokens.
 */
internal class DesktopAudioRangeCache(root:Path,private val maxBytes:Long=300L*1024*1024) {
    private val path=privateRoot(root)
    private val entries=LinkedHashMap<String,Long>(128,.75f,true)
    private var bytes=0L
    private var loaded=false
    private var generation=0L
    init {require(maxBytes in 1024..300L*1024*1024)}

    inner class VerifiedEntity internal constructor(private val key:String,private val epoch:Long) {
        fun get(offset:Long,length:Int):ByteArray?=this@DesktopAudioRangeCache.thisRead(key,epoch,offset,length)
        fun put(offset:Long,data:ByteArray)=this@DesktopAudioRangeCache.thisWrite(key,epoch,offset,data)
        fun invalidate()=this@DesktopAudioRangeCache.dropEntry(key,epoch)
    }

    @Synchronized fun verifiedEntity(uri:HttpUrl,validator:String,length:Long,partition:String):VerifiedEntity {
        val material=listOf(uri.toString(),validator,length.toString(),partition).joinToString(0.toChar().toString())
        val key=hex(hash(material.encodeToByteArray()))
        return VerifiedEntity(key,generation)
    }

    @Synchronized fun bytes():Long {
        initialize()
        return bytes
    }

    /** Invalidates currently open handles too; an active song continues using its memory buffer. */
    @Synchronized fun clear():Long {
        initialize()
        generation++
        val before=bytes
        entries.keys.toList().forEach(::remove)
        return before-bytes
    }

    @Synchronized private fun thisRead(key:String,epoch:Long,offset:Long,length:Int):ByteArray? {
        if(epoch!=generation || length !in 1..PAGE || offset<0 || offset%PAGE!=0L)return null
        initialize()
        val name=name(key,offset)
        if(entries[name]!=length+32L)return null
        val raw=runCatching{readBoundedFile(path.resolve(name),PAGE+32L)}.getOrNull()
        if(raw==null || raw.size!=length+32) {remove(name);return null}
        val data=raw.copyOfRange(32,raw.size)
        if(!MessageDigest.isEqual(raw.copyOfRange(0,32),hash(data))) {remove(name);return null}
        return data
    }

    @Synchronized private fun thisWrite(key:String,epoch:Long,offset:Long,data:ByteArray) {
        if(epoch!=generation || data.size !in 1..PAGE || offset<0 || offset%PAGE!=0L)return
        val size=data.size+32L
        if(size>maxBytes)return
        initialize()
        val name=name(key,offset)
        if(entries[name]==size)return
        remove(name)
        prune(size)
        if(bytes+size>maxBytes)return
        var temp:Path?=null
        try {
            temp=Files.createTempFile(path,".lxcache-",".tmp")
            Files.newOutputStream(temp).use { out ->out.write(hash(data));out.write(data) }
            Files.move(temp,path.resolve(name),ATOMIC_MOVE,REPLACE_EXISTING)
            entries[name]=size
            bytes+=size
        } catch(_:Exception) {
            // Cache failures must never be playback failures.
        } finally {temp?.let{runCatching{Files.deleteIfExists(it)}}}
    }

    @Synchronized private fun dropEntry(key:String,epoch:Long) {
        if(epoch!=generation)return
        initialize()
        entries.keys.filter{it.startsWith(key+"-")}.forEach(::remove)
    }
    private fun initialize() {
        if(loaded)return
        loaded=true
        runCatching {
            Files.newDirectoryStream(path,"*.lxpage").use { nodes ->
                val sorted=nodes.asSequence().take(10_000).mapNotNull{file ->
                    val name=file.fileName.toString()
                    if(!NAME.matches(name)||!Files.isRegularFile(file,NOFOLLOW_LINKS))return@mapNotNull null
                    val size=Files.size(file)
                    if(size !in 33L..PAGE+32L)return@mapNotNull null
                    Triple(name,size,Files.getLastModifiedTime(file,NOFOLLOW_LINKS).toMillis())
                }.sortedBy {it.third}.toList()
                for((name,size) in sorted){entries[name]=size;bytes+=size}
            }
        }
        prune(0L)
    }
    private fun prune(reserve:Long) {
        while(bytes+reserve>maxBytes) {
            val first=entries.keys.firstOrNull()?:break
            if(!remove(first))break
        }
    }
    private fun remove(name:String):Boolean {
        val previous=entries[name]?:return true
        return try {
            Files.deleteIfExists(path.resolve(name))
            entries.remove(name);bytes-=previous
            true
        } catch(_:Exception){false}
    }
    private fun name(key:String,offset:Long)=key+"-"+offset.toString(16)+".lxpage"
    private fun hash(data:ByteArray)=MessageDigest.getInstance("SHA-256").digest(data)
    private fun hex(bytes:ByteArray)=bytes.joinToString("") {"%02x".format(it)}
    private companion object {
        const val PAGE=65536
        val NAME=Regex("[a-f0-9]{64}-[a-f0-9]{1,16}\\.lxpage")
    }
}
