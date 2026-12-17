package com.lxpure.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/**
 * Read declared frame/sample counts during a user-selected local scan, like Android's MediaStore
 * duration field. This does not create an audio device, decode samples, or estimate unknown durations.
 */
internal object LocalMusicDuration {
    private const val MAX_DURATION_MS=86_400_000L
    private val pcmFormats=setOf(1,3)
    private val mp3Rates=intArrayOf(44_100,48_000,32_000)
    private fun ByteArray.text(from:Int,to:Int)=String(this,from,to-from,Charsets.US_ASCII)
    private fun ByteBuffer.u16()=short.toInt() and 65535
    private fun ByteBuffer.u32()=int.toUInt().toLong()
    private fun SeekableByteChannel.block(offset:Long,length:Int):ByteArray? {
        if(length !in 1..64 || offset<0 || offset>size()-length)return null
        position(offset)
        val data=ByteBuffer.allocate(length)
        while(data.hasRemaining())if(read(data)<=0)return null
        return data.array()
    }
    private fun millis(units:Long,rate:Long):Long {
        if(rate !in 1L..1_000_000_000L || units<=0L || units>MAX_DURATION_MS/1000*rate)return 0L
        return (units*1000/rate).coerceAtLeast(1L)
    }

    fun read(path:Path,extension:String):Long=runCatching {
        Files.newByteChannel(path,READ,NOFOLLOW_LINKS).use {file->
            when(extension.lowercase()) {
                "wav" -> wav(file)
                "flac" -> flac(file)
                "m4a" -> m4a(file)
                "mp3" -> mp3(file)
                "ogg","oga","opus" -> ogg(file)
                else -> 0L
            }
        }
    }.getOrDefault(0L)

    enum class OggCodec { VORBIS, OPUS, FLAC }
    private data class OggHeader(val codec:OggCodec,val serial:Int,val rate:Long,val preSkip:Long=0L)
    private fun oggHeader(file:SeekableByteChannel):OggHeader? {
        val page=file.block(0,27)?:return null
        if(page.text(0,4)!="OggS" || page[4].toInt()!=0 || page[5].toInt() and 2==0)return null
        val slots=page[26].toInt() and 255
        if(slots !in 1..64)return null
        val length=(file.block(27,1)?.first()?.toInt()?:return null) and 255
        if(length !in 19..64)return null
        val id=file.block(27L+slots,length)?:return null
        val serial=ByteBuffer.wrap(page,14,4).order(LITTLE_ENDIAN).int
        if(length==51 && id[0].toInt()==0x7f && id.text(1,5)=="FLAC" &&
            id[5].toInt()==1 && id[6].toInt()==0 && id.text(9,13)=="fLaC" &&
            (ByteBuffer.wrap(id,13,4).int and 0x7fffffff)==34) {
            val rate=ByteBuffer.wrap(id,27,8).long ushr 44
            return if(rate in 1L..655_350L)OggHeader(OggCodec.FLAC,serial,rate) else null
        }
        if(id.text(0,8)=="OpusHead") {
            if(id[8].toInt() !in 1..15 || id[9].toInt() !in 1..8 || id[18].toInt() !in 0..1)return null
            val skip=ByteBuffer.wrap(id,10,2).order(LITTLE_ENDIAN).short.toInt() and 65535
            return OggHeader(OggCodec.OPUS,serial,48_000L,skip.toLong())
        }
        if(length!=30 || id[0].toInt()!=1 || id.text(1,7)!="vorbis" ||
            id[11].toInt() !in 1..8 || id[29].toInt() and 1!=1)return null
        val version=ByteBuffer.wrap(id,7,4).order(LITTLE_ENDIAN).int
        val rate=ByteBuffer.wrap(id,12,4).order(LITTLE_ENDIAN).u32()
        if(version!=0 || rate !in 8000L..192000L)return null
        return OggHeader(OggCodec.VORBIS,serial,rate)
    }
    fun oggCodec(path:Path):OggCodec?=runCatching {
        Files.newByteChannel(path,READ,NOFOLLOW_LINKS).use{oggHeader(it)?.codec}
    }.getOrNull()

    private fun ogg(file:SeekableByteChannel):Long {
        val start=oggHeader(file)?:return 0L
        // The final Ogg page can be at most 65307 bytes. Consider its published
        // granule position only for a verified complete page of this stream.
        val end=file.size()
        val bytes=minOf(end,65_536L).toInt()
        if(bytes<27)return 0L
        val tail=ByteBuffer.allocate(bytes)
        file.position(end-bytes)
        while(tail.hasRemaining())if(file.read(tail)<=0)return 0L
        val raw=tail.array()
        for(pos in bytes-27 downTo 0) {
            if(raw[pos]!=79.toByte() || raw[pos+1]!=103.toByte() || raw[pos+2]!=103.toByte() ||
                raw[pos+3]!=83.toByte() || raw[pos+4].toInt()!=0 || raw[pos+5].toInt() and 4==0)continue
            if(ByteBuffer.wrap(raw,pos+14,4).order(LITTLE_ENDIAN).int!=start.serial)continue
            val segments=raw[pos+26].toInt() and 255
            val payload=pos+27+segments
            if(payload>bytes)continue
            var size=0
            for(i in 0 until segments) size+=raw[pos+27+i].toInt() and 255
            if(payload+size!=bytes)continue
            val granule=ByteBuffer.wrap(raw,pos+6,8).order(LITTLE_ENDIAN).long
            return if(granule>start.preSkip)millis(granule-start.preSkip,start.rate) else 0L
        }
        return 0L
    }

    private fun wav(file:SeekableByteChannel):Long {
        val riff=file.block(0,12)?:return 0L
        if(riff.text(0,4)!="RIFF" || riff.text(8,12)!="WAVE")return 0L
        val end=8L+ByteBuffer.wrap(riff,4,4).order(LITTLE_ENDIAN).u32()
        if(end !in 12L..file.size())return 0L
        var pos=12L
        var samples=0L
        var align=0
        var dataBytes:Long?=null
        repeat(64) {
            if(pos+8>end)return 0L
            val head=file.block(pos,8)?:return 0L
            val count=ByteBuffer.wrap(head,4,4).order(LITTLE_ENDIAN).u32()
            val payload=pos+8
            if(count>end-payload)return 0L
            when(head.text(0,4)) {
                "fmt " -> {
                    if(count<16 || align!=0)return 0L
                    val fields=ByteBuffer.wrap(file.block(payload,16)?:return 0L).order(LITTLE_ENDIAN)
                    val format=fields.u16()
                    val channels=fields.u16()
                    samples=fields.u32()
                    val bytesPerSecond=fields.u32()
                    align=fields.u16()
                    val bits=fields.u16()
                    if(format !in pcmFormats || channels !in 1..32 || samples !in 1L..768_000L ||
                        bits !in setOf(8,16,24,32,64) || align!=channels*bits/8 ||
                        bytesPerSecond!=samples*align)return 0L
                }
                "data" -> {
                    if(dataBytes!=null)return 0L
                    dataBytes=count
                }
            }
            val ready=dataBytes
            if(ready!=null && align>0)return if(ready%align==0L)millis(ready/align,samples) else 0L
            pos=payload+count+(count and 1L)
        }
        return 0L
    }

    private fun flac(file:SeekableByteChannel):Long {
        val h=file.block(0,42)?:return 0L
        if(file.size()<=42 || h.text(0,4)!="fLaC" ||
            (ByteBuffer.wrap(h,4,4).int and 0x7fffffff)!=34)return 0L
        // RFC 9639 Streaminfo, contiguous sample rate (20 bits) and sample count (low 36 bits).
        val packed=ByteBuffer.wrap(h,18,8).long
        val sampleRate=packed ushr 44
        if(sampleRate !in 1L..655_350L)return 0L
        return millis(packed and ((1L shl 36)-1L),sampleRate)
    }

    private fun m4a(file:SeekableByteChannel):Long {
        var left=96
        fun boxes(start:Long,end:Long,inMovie:Boolean):Long {
            var pos=start
            while(pos+8<=end && left-->0) {
                val head=file.block(pos,8)?:return 0L
                val declared=ByteBuffer.wrap(head).u32()
                val name=head.text(4,8)
                val header=if(declared==1L)16L else 8L
                val bytes=when(declared) {
                    0L -> end-pos
                    1L -> file.block(pos+8,8)?.let{ByteBuffer.wrap(it).long}?:return 0L
                    else -> declared
                }
                if(bytes<header || bytes>end-pos)return 0L
                val payload=pos+header
                val next=pos+bytes
                if(!inMovie && name=="moov")return boxes(payload,next,true)
                if(inMovie && name=="mvhd") {
                    val version=file.block(payload,1)?.first()?.toInt()
                    if(version !in 0..1)return 0L
                    val offset=if(version==1)20L else 12L
                    val length=if(version==1)12 else 8
                    if(bytes-header<offset+length)return 0L
                    val value=ByteBuffer.wrap(file.block(payload+offset,length)?:return 0L)
                    val scale=value.u32()
                    val duration=if(version==1)value.long else value.u32()
                    if(duration==0xffffffffL && version==0)return 0L
                    return millis(duration,scale)
                }
                pos=next
            }
            return 0L
        }
        return boxes(0L,file.size(),false)
    }

    private fun mp3(file:SeekableByteChannel):Long {
        val start=file.block(0,10)?:return 0L
        var pos=0L
        if(start.text(0,3)=="ID3") {
            if(start[3].toInt() !in 2..4 || (6..9).any{start[it].toInt() and 128!=0})return 0L
            var size=0L
            for(i in 6..9)size=(size shl 7) or start[i].toLong()
            pos=10L+size+if(start[3].toInt()==4 && start[5].toInt() and 0x10!=0)10L else 0L
        }
        val field=file.block(pos,4)?.let{ByteBuffer.wrap(it).int}?:return 0L
        val version=(field ushr 19) and 3
        val bitrate=(field ushr 12) and 15
        val code=(field ushr 10) and 3
        if(field ushr 21!=0x7ff || version==1 || ((field ushr 17) and 3)!=1 ||
            bitrate !in 1..14 || code !in 0..2)return 0L
        val div=when(version) {3->1;2->2;else->4}
        val mono=((field ushr 6) and 3)==3
        val sideBytes=if(version==3){if(mono)17 else 32}else{if(mono)9 else 17}
        val hasCrc=(field ushr 16) and 1==0
        val marker=pos+4+if(hasCrc)2+sideBytes else sideBytes
        val info=file.block(marker,12)?:return 0L
        if(info.text(0,4) !in setOf("Info","Xing"))return 0L
        val entries=ByteBuffer.wrap(info,4,8)
        if(entries.int and 1==0)return 0L
        val frames=entries.u32()
        if(frames>(file.size()-pos)/16L)return 0L
        return millis(frames*(if(version==3)1152L else 576L),mp3Rates[code].toLong()/div)
    }
}
