package com.lxpure.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.SeekableByteChannel
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/** Minimal, read-only equivalent of the Android local tag fields. No general container decode. */
internal object LocalMusicTags {
    private const val MAX_TAGS=786_432
    private const val MAX_TEXT=8192
    private const val MAX_PICTURE=2_000_000
    private val id3=mapOf("TIT2" to "TITLE","TPE1" to "ARTIST","TALB" to "ALBUM")
    private val riff=mapOf("INAM" to "TITLE","IART" to "ARTIST","IPRD" to "ALBUM")
    private val m4a=mapOf("©nam" to "TITLE","©ART" to "ARTIST","aART" to "ARTIST","©alb" to "ALBUM")
    private fun decode(value:ByteArray,charset:Charset)=String(value,charset)
        .filterNot {it=='﻿' || it.isISOControl()}.trim().take(240)
        .takeUnless {it.isBlank() || it.equals("<unknown>",ignoreCase=true)}
    private fun append(tags:MutableMap<String,MutableList<String>>,key:String,text:String?) {
        if(text==null)return
        val field=tags.getOrPut(key){mutableListOf()}
        if(text !in field && field.size<8)field.add(text)
    }
    private fun label(raw:ByteArray)=String(raw,Charsets.ISO_8859_1)
    private fun imageMagic(data:ByteArray):ByteArray? {
        if(data.size !in 12..MAX_PICTURE)return null
        val png=data.copyOfRange(0,8).contentEquals(byteArrayOf(0x89.toByte(),0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a))
        val jpeg=data[0]==0xff.toByte() && data[1]==0xd8.toByte() && data[2]==0xff.toByte()
        return data.takeIf{png || jpeg}
    }
    fun cover(path:Path,extension:String):ByteArray?=runCatching {
        Files.newByteChannel(path,READ,NOFOLLOW_LINKS).use {file->
            when(extension.lowercase()) {
                "mp3" -> readId3Picture(file)
                "flac" -> readFlacPicture(file)
                "m4a" -> readM4aCommon(file,withCover=true).second
                else -> null
            }
        }
    }.getOrNull()

    private fun u32(raw:ByteArray,order:ByteOrder=ByteOrder.BIG_ENDIAN)=
        ByteBuffer.wrap(raw).order(order).int.toUInt().toLong()
    private fun synchsafe(raw:ByteArray):Int? {
        if(raw.size!=4 || raw.any{it.toInt() and 128!=0})return null
        return raw.fold(0){acc,v->(acc shl 7) or v.toInt()}
    }

    fun read(path:Path,extension:String):Map<String,List<String>> =
        runCatching {
            Files.newByteChannel(path,READ,NOFOLLOW_LINKS).use { file->
                when(extension.lowercase()) {
                    "mp3" -> readMp3(file)
                    "wav" -> readWav(file)
                    "m4a" -> readM4a(file)
                    "ogg","oga","opus" -> readOggComments(file)
                    else -> emptyMap()
                }
            }
        }.getOrDefault(emptyMap())

    private fun SeekableByteChannel.get(offset:Long,count:Int):ByteArray? {
        if(offset<0L || count<0 || count>MAX_PICTURE+8192 || offset>size()-count)return null
        position(offset)
        val bytes=ByteBuffer.allocate(count)
        while(bytes.hasRemaining())if(read(bytes)<=0)return null
        return bytes.array()
    }

    private fun readId3Picture(file:SeekableByteChannel):ByteArray? {
        val h=file.get(0,10)?:return null
        if(label(h.copyOfRange(0,3))!="ID3" || h[3].toInt() !in 3..4 || h[5].toInt() and 0xC0!=0)return null
        val len=synchsafe(h.copyOfRange(6,10))?:return null
        if(len !in 10..(MAX_TAGS+MAX_PICTURE) || 10L+len>file.size())return null
        var offset=10L
        repeat(128) {
            if(offset+10>10L+len)return null
            val header=file.get(offset,10)?:return null
            val code=label(header.copyOfRange(0,4))
            if(!code.matches(Regex("[A-Z0-9]{4}")))return null
            val sizeBytes=header.copyOfRange(4,8)
            val size=(if(h[3].toInt()==4)synchsafe(sizeBytes)?.toLong() else u32(sizeBytes))?:return null
            if(size==0L || offset+10+size>10L+len)return null
            if(code=="APIC" && header[9].toInt()==0 && size in 12L..MAX_PICTURE+8192L) {
                val data=file.get(offset+10,size.toInt())?:return null
                val encoding=data[0].toInt()
                val mimeEnd=(1 until minOf(data.size,80)).firstOrNull{data[it].toInt()==0}?:return null
                val mime=label(data.copyOfRange(1,mimeEnd))
                if(mime !in setOf("image/jpeg","image/jpg","image/png"))return null
                val descStart=mimeEnd+2
                val stride=if(encoding==1 || encoding==2)2 else if(encoding in setOf(0,3))1 else return null
                var i=descStart
                while(i<=data.size-stride && i-descStart<8192) {
                    if(data[i].toInt()==0 && (stride==1 || data[i+1].toInt()==0))
                        return imageMagic(data.copyOfRange(i+stride,data.size))
                    i+=stride
                }
                return null
            }
            offset+=10+size
        }
        return null
    }

    private fun readFlacPicture(file:SeekableByteChannel):ByteArray? {
        if(file.get(0,4)?.let(::label)!="fLaC")return null
        var offset=4L
        repeat(64) {
            val h=file.get(offset,4)?:return null
            val size=((h[1].toInt() and 255) shl 16)+((h[2].toInt() and 255) shl 8)+(h[3].toInt() and 255)
            if(offset>MAX_PICTURE+MAX_TAGS || offset+4+size>file.size())return null
            if(h[0].toInt() and 0x7f==6 && size in 33..MAX_PICTURE+8192) {
                val data=file.get(offset+4,size)?:return null
                val fields=ByteBuffer.wrap(data)
                fields.int // picture type
                val mimeLen=fields.int
                if(mimeLen !in 1..80 || fields.remaining()<mimeLen+4)return null
                val mime=ByteArray(mimeLen).also{fields.get(it)}
                if(label(mime) !in setOf("image/jpeg","image/jpg","image/png"))return null
                val descr=fields.int
                if(descr !in 0..8192 || fields.remaining()<descr+20)return null
                fields.position(fields.position()+descr+16)
                val picture=fields.int
                if(picture !in 12..MAX_PICTURE || fields.remaining()!=picture)return null
                return imageMagic(ByteArray(picture).also{fields.get(it)})
            }
            if(h[0].toInt() and 0x80!=0)return null
            offset+=4+size
        }
        return null
    }

    private fun readMp3(file:SeekableByteChannel):Map<String,List<String>> {
        val tags=linkedMapOf<String,MutableList<String>>()
        val h=file.get(0,10)
        if(h!=null && label(h.copyOfRange(0,3))=="ID3" && h[3].toInt() in 3..4 && h[5].toInt() and 0xC0==0) {
            val len=synchsafe(h.copyOfRange(6,10))
            if(len!=null && len in 10..MAX_TAGS) {
                var offset=10L
                val limit=10L+len
                repeat(128) {
                    if(offset+10>limit)return@repeat
                    val frame=file.get(offset,10)?:return@repeat
                    val code=label(frame.copyOfRange(0,4))
                    if(!code.matches(Regex("[A-Z0-9]{4}"))) {offset=limit;return@repeat}
                    val sizeBytes=frame.copyOfRange(4,8)
                    val size=if(h[3].toInt()==4)synchsafe(sizeBytes)?.toLong() else u32(sizeBytes)
                    if(size==null || size<=0 || offset+10+size>limit) {offset=limit;return@repeat}
                    val key=id3[code]
                    if(key!=null && size in 2L..MAX_TEXT.toLong() && frame[9].toInt()==0) {
                        file.get(offset+10,size.toInt())?.let { payload->
                            val charset=when(payload[0].toInt()){
                                0->Charsets.ISO_8859_1;1->Charsets.UTF_16;2->Charsets.UTF_16BE;3->Charsets.UTF_8
                                else->null
                            }
                            if(charset!=null)append(tags,key,decode(payload.copyOfRange(1,payload.size),charset))
                        }
                    }
                    offset+=10+size
                }
            }
        }
        if(tags.size<3 && file.size()>=128) {
            val tail=file.get(file.size()-128,128)
            if(tail!=null && label(tail.copyOfRange(0,3))=="TAG") {
                listOf("TITLE","ARTIST","ALBUM").forEachIndexed {index,key->
                    if(key !in tags)append(tags,key,decode(tail.copyOfRange(3+index*30,33+index*30),Charsets.ISO_8859_1))
                }
            }
        }
        return tags
    }

    private fun readWav(file:SeekableByteChannel):Map<String,List<String>> {
        val h=file.get(0,12)?:return emptyMap()
        if(label(h.copyOfRange(0,4))!="RIFF" || label(h.copyOfRange(8,12))!="WAVE")return emptyMap()
        val tags=linkedMapOf<String,MutableList<String>>()
        var offset=12L
        val end=minOf(file.size(),8+u32(h.copyOfRange(4,8),ByteOrder.LITTLE_ENDIAN))
        var remaining=128
        while(offset+8<=end && remaining-->0) {
            val chunk=file.get(offset,8)?:break
            val size=u32(chunk.copyOfRange(4,8),ByteOrder.LITTLE_ENDIAN)
            val next=offset+8+size
            if(next>end)break
            if(label(chunk.copyOfRange(0,4))=="LIST" && size>=4 && file.get(offset+8,4)?.let(::label)=="INFO") {
                var tagPos=offset+12
                while(tagPos+8<=next && remaining-->0) {
                    val tag=file.get(tagPos,8)?:break
                    val len=u32(tag.copyOfRange(4,8),ByteOrder.LITTLE_ENDIAN)
                    if(tagPos+8+len>next)break
                    val key=riff[label(tag.copyOfRange(0,4))]
                    if(key!=null && len in 1L..MAX_TEXT.toLong())file.get(tagPos+8,len.toInt())?.let {
                        val charset=runCatching{it.decodeToString(throwOnInvalidSequence=true)}.fold({Charsets.UTF_8},{Charsets.ISO_8859_1})
                        append(tags,key,decode(it,charset))
                    }
                    tagPos+=8+len+(len%2)
                }
            }
            offset=next+(size%2)
        }
        return tags
    }

    private fun readM4a(file:SeekableByteChannel)=readM4aCommon(file,false).first
    private fun readM4aCommon(file:SeekableByteChannel,withCover:Boolean):Pair<Map<String,List<String>>,ByteArray?> {
        var cover:ByteArray?=null
        val tags=linkedMapOf<String,MutableList<String>>()
        var remaining=256
        fun readBoxes(start:Long,end:Long,depth:Int,tagKey:String?=null) {
            if(withCover && cover!=null)return
            var cursor=start
            while(cursor+8<=end && remaining-->0) {
                val head=file.get(cursor,8)?:return
                val name=label(head.copyOfRange(4,8))
                val length=u32(head.copyOfRange(0,4))
                val header=if(length==1L)16L else 8L
                val bytes=when(length) {
                    0L->end-cursor
                    1L->file.get(cursor+8,8)?.let{ByteBuffer.wrap(it).long}?:return
                    else->length
                }
                if(bytes<header || bytes>end-cursor)return
                val payload=cursor+header
                val limit=cursor+bytes
                if(withCover && tagKey=="COVER" && name=="data" && limit-payload in 20L..8L+MAX_PICTURE) {
                    val raw=file.get(payload,(limit-payload).toInt())?:return
                    if(u32(raw.copyOfRange(0,4)) in setOf(13L,14L))cover=imageMagic(raw.copyOfRange(8,raw.size))
                } else if(!withCover && tagKey!=null && name=="data" && limit-payload in 9L..(8L+MAX_TEXT)) {
                    val raw=file.get(payload,(limit-payload).toInt())?:return
                    val dataType=u32(raw.copyOfRange(0,4))
                    val charset=when(dataType){1L->Charsets.UTF_8;2L->Charsets.UTF_16BE;else->null}
                    if(charset!=null)append(tags,tagKey,decode(raw.copyOfRange(8,raw.size),charset))
                } else if(depth<5 && name in setOf("moov","udta","meta","ilst")) {
                    readBoxes(payload+if(name=="meta")4 else 0,limit,depth+1)
                } else if(withCover && name=="covr" && depth<5) {
                    readBoxes(payload,limit,depth+1,"COVER")
                } else if(!withCover && depth<5 && name in m4a) {
                    readBoxes(payload,limit,depth+1,m4a.getValue(name))
                }
                cursor=limit
            }
        }
        readBoxes(0,file.size(),0)
        return tags to cover
    }
    /** Vorbis comment packets are split by the Ogg lacing table, not by file line breaks. */
    private fun readOggComments(file:SeekableByteChannel):Map<String,List<String>> {
        val packet=java.io.ByteArrayOutputStream()
        var cursor=0L
        var expectedSerial:Long?=null
        var wanted=0
        var opus=false
        var flac=false
        var continued=false
        repeat(16) {
            val header=file.get(cursor,27)?:return emptyMap()
            if(label(header.copyOfRange(0,4))!="OggS" || header[4].toInt()!=0 ||
                (header[5].toInt() and 1!=0)!=continued)return emptyMap()
            val serial=u32(header.copyOfRange(14,18),ByteOrder.LITTLE_ENDIAN)
            if(expectedSerial==null)expectedSerial=serial else if(expectedSerial!=serial)return emptyMap()
            val count=header[26].toInt() and 255
            val table=file.get(cursor+27,count)?:return emptyMap()
            cursor+=27+count
            for(value in table) {
                val stride=value.toInt() and 255
                if(packet.size()+stride>MAX_TAGS)return emptyMap()
                if(stride>0)packet.write(file.get(cursor,stride)?:return emptyMap())
                cursor+=stride
                continued=stride==255
                if(!continued) {
                    val bytes=packet.toByteArray()
                    if(wanted==0) {
                        opus=bytes.size>=19 && label(bytes.copyOfRange(0,8))=="OpusHead"
                        flac=bytes.size==51 && bytes[0].toInt()==0x7f &&
                            label(bytes.copyOfRange(1,5))=="FLAC" && label(bytes.copyOfRange(9,13))=="fLaC"
                        val vorbis=bytes.size>=30 && bytes[0].toInt()==1 && label(bytes.copyOfRange(1,7))=="vorbis"
                        if(!opus && !vorbis && !flac)return emptyMap()
                    } else if(flac) {
                        if(bytes.size<4 || bytes[0].toInt() and 0x7f!=4)return emptyMap()
                        val size=ByteBuffer.wrap(bytes,0,4).int and 0x00ffffff
                        return if(size==bytes.size-4)readVorbisComments(bytes.copyOfRange(4,bytes.size)) else emptyMap()
                    } else if(opus) {
                        return if(bytes.size>=8 && label(bytes.copyOfRange(0,8))=="OpusTags")
                            readVorbisComments(bytes.copyOfRange(8,bytes.size)) else emptyMap()
                    } else {
                        return if(bytes.size>=7 && bytes[0].toInt()==3 && label(bytes.copyOfRange(1,7))=="vorbis")
                            readVorbisComments(bytes.copyOfRange(7,bytes.size)) else emptyMap()
                    }
                    wanted++
                    packet.reset()
                }
            }
        }
        return emptyMap()
    }

    fun readVorbisComments(bytes:ByteArray):Map<String,List<String>> {
        val buf=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if(buf.remaining()<8)return emptyMap()
        val vendor=buf.int
        if(vendor !in 0..(buf.remaining()-4))return emptyMap()
        buf.position(buf.position()+vendor)
        val count=buf.int.coerceIn(0,128)
        val tags=linkedMapOf<String,MutableList<String>>()
        repeat(count) {
            if(buf.remaining()<4)return tags
            val n=buf.int
            if(n !in 1..buf.remaining())return tags
            if(n>8192) {buf.position(buf.position()+n);return@repeat}
            val raw=ByteArray(n).also{buf.get(it)}.decodeToString()
            val key=raw.substringBefore('=',"").uppercase()
            if(key in listOf("ARTIST","ALBUM","TITLE")) {
                val value=raw.substringAfter('=',"").filterNot(Char::isISOControl).trim().take(240)
                if(value.isNotBlank())tags.getOrPut(key){mutableListOf()}.let{if(it.size<8)it.add(value)}
            }
        }
        return tags
    }
}
