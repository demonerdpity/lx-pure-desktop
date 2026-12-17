package com.lxpure.music.core.userapi

import com.sun.jna.Callback
import com.sun.jna.Pointer
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback as HttpCallback
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

internal fun interface NativeReadAt : Callback {
    fun invoke(user:Pointer?,offset:Long,output:Pointer,wanted:Int):Int
}

internal enum class AudioRangeFailure { TRANSIENT, REFUSED, INVALID }
private class AudioRangeFault(val failure:AudioRangeFailure):IOException()

/** Sized, immutable encoded-media byte source, holding at most four 64 KiB chunks. */
internal class DesktopAudioRanges private constructor(
    private val factory:Call.Factory, private val endpoint:HttpUrl, private val stamp:String,
    val length:Long, val format:Int, first:ByteArray,
    private val disk:DesktopAudioRangeCache.VerifiedEntity?
):AutoCloseable {
    private val stopped=AtomicBoolean()
    private val incident=AtomicReference<AudioRangeFailure?>()
    private val active=AtomicReference<Call?>()
    private val pages=LinkedHashMap<Long,ByteArray>(6,.75f,true).also{it[0L]=first}
    val failure:AudioRangeFailure? get()=incident.get()
    val failed get()=failure!=null
    val transferred=java.util.concurrent.atomic.AtomicLong(first.size.toLong())
    val callback=NativeReadAt { _, offset,out,count ->
        try { readAt(offset,out,count) }
        catch (error:Exception) {
            val type=when(error) {
                is AudioRangeFault->error.failure
                is SocketTimeoutException,is ConnectException,is NoRouteToHostException,is EOFException,is SocketException->
                    AudioRangeFailure.TRANSIENT
                else->AudioRangeFailure.INVALID
            }
            if(!stopped.get())incident.compareAndSet(null,type)
            -1
        }
    }
    @Synchronized private fun readAt(offset:Long,out:Pointer,count:Int):Int {
        if(stopped.get() || offset<0 || count<0 || count>262_144 || offset>length || count>length-offset)
            return -1
        var written=0
        while(written<count) {
            if(stopped.get()) return -1
            val position=offset+written
            val begin=(position/PAGE)*PAGE
            val expected=minOf(length-begin,PAGE).toInt()
            val response=pages[begin] ?: (disk?.get(begin,expected) ?: readChunk(begin)).also {
                pages[begin]=it
                while(pages.size>4) pages.entries.iterator().also{entry->entry.next();entry.remove()}
            }
            val start=(position-begin).toInt()
            val window=(response.size-start).coerceAtMost(count-written)
            require(window>0)
            out.write(written.toLong(),response,start,window)
            written+=window
        }
        return written
    }
    private fun readChunk(begin:Long):ByteArray {
        val until=minOf(length-1,begin+PAGE-1)
        val call=factory.newCall(rangeRequest(endpoint,begin,until,stamp))
        active.set(call)
        try {
            if(stopped.get())call.cancel()
            return call.execute().use {
                when(it.code) {
                    401,403,410,429,451 -> throw AudioRangeFault(AudioRangeFailure.REFUSED)
                    408,500,502,503,504 -> throw AudioRangeFault(AudioRangeFailure.TRANSIENT)
                }
                if(stamp.startsWith('"')) require(it.header("ETag")==stamp)
                else require(it.header("Last-Modified")==stamp)
                val bytes=readResponse(it,begin,until,knownSize=length)?.data ?: error("分段响应已变化。")
                transferred.addAndGet(bytes.size.toLong())
                if(canStore(it))disk?.put(begin,bytes)
                else disk?.invalidate()
                bytes
            }
        } finally {active.compareAndSet(call,null)}
    }
    fun discardCachedEntity() {disk?.invalidate()}
    override fun close() {
        stopped.set(true)
        active.getAndSet(null)?.cancel()
    }
    companion object {
        private const val PAGE=65_536L
        private const val MAX_MEDIA=180_000_000L
        private val header=Regex("""^bytes (\d+)-(\d+)/(\d+)$""")
        private fun canStore(reply:Response):Boolean = !reply.cacheControl.noStore && !reply.cacheControl.isPrivate &&
            reply.header("Set-Cookie")==null && reply.header("Vary")!="*"
        internal suspend fun probe(factory:Call.Factory,endpoint:HttpUrl,cache:DesktopAudioRangeCache?=null,
            partition:String=""):DesktopAudioRanges? =
            suspendCancellableCoroutine { wait->
                val call=factory.newCall(rangeRequest(endpoint,0,PAGE-1,null))
                wait.invokeOnCancellation {call.cancel()}
                call.enqueue(object:HttpCallback {
                    override fun onFailure(call:Call,e:IOException) {if(wait.isActive)wait.resume(null)}
                    override fun onResponse(call:Call,response:Response) {
                        val seekable=runCatching {
                            response.use { r->
                                val start=readResponse(r,0,PAGE-1,knownSize=null) ?: return@use null
                                val token=r.header("ETag")?.takeIf { it.length in 3..160 && it.startsWith('"') && it.endsWith('"') }
                                    ?: r.header("Last-Modified")?.takeIf { it.length in 16..80 }
                                    ?: return@use null
                                val recognized=sniff(start.data)
                                if(recognized==0)return@use null
                                val local=if(token.startsWith('"') && canStore(r))cache?.verifiedEntity(endpoint,token,start.total,partition) else null
                                local?.put(0L,start.data)
                                DesktopAudioRanges(factory,endpoint,token,start.total,recognized,start.data,local)
                            }
                        }.getOrNull()
                        wait.resume(seekable) {_,abandoned,_->abandoned?.close()}
                    }
                })
            }
        private data class Chunk(val total:Long,val data:ByteArray)
        private fun readResponse(reply:Response,begin:Long,until:Long,knownSize:Long?):Chunk? {
            if(reply.code!=206)return null
            if(reply.header("Content-Encoding")?.lowercase() !in listOf(null,"identity"))return null
            val part=header.matchEntire(reply.header("Content-Range").orEmpty())?.groupValues ?: return null
            val start=part[1].toLongOrNull()?:return null
            val end=part[2].toLongOrNull()?:return null
            val total=part[3].toLongOrNull()?:return null
            if(total !in 1..MAX_MEDIA || knownSize!=null && knownSize!=total ||
                begin!=start || end!=minOf(until,total-1) || end<start)return null
            val expected=(end-start+1).toInt()
            if(expected !in 1..PAGE.toInt())return null
            val body=reply.body?:return null
            if(body.contentLength()>=0 && body.contentLength()!=expected.toLong())return null
            val bytes=body.byteStream().use { it.readNBytes(expected+1) }
            return bytes.takeIf {it.size==expected}?.let {Chunk(total,it)}
        }
        private fun sniff(raw:ByteArray):Int {
            if(raw.size<12)return 0
            return when {
                raw.copyOfRange(0,4).decodeToString()=="fLaC" -> 1
                raw.copyOfRange(0,3).decodeToString()=="ID3" ||
                    ((raw[0].toInt() and 255)==255 && (raw[1].toInt() and 224)==224) -> 2
                raw.copyOfRange(0,4).decodeToString()=="RIFF" &&
                    raw.copyOfRange(8,12).decodeToString()=="WAVE" -> 3
                else -> 0
            }
        }
        private fun rangeRequest(uri:HttpUrl,first:Long,last:Long,validator:String?) =
            Request.Builder().url(uri).get().header("Range","bytes=$first-$last")
                .header("Accept-Encoding","identity").apply { if(validator!=null)header("If-Range",validator) }.build()
    }
}
