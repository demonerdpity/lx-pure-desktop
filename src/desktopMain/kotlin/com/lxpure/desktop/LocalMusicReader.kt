package com.lxpure.desktop

import com.lxpure.music.domain.model.ArtistParser
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.sun.jna.Platform
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension

/** Reads only selected music paths. No automatic whole-device scan, symlink traversal or network. */
internal object LocalMusicReader {
    private val basicExtensions=setOf("wav","mp3","flac")
    val supportedDescription=if(Platform.isWindows())"WAV、FLAC、MP3、M4A（AAC）" else "WAV、FLAC、MP3"
    private val extensions=if(Platform.isWindows()) basicExtensions+"m4a" else basicExtensions
    private const val MAX_FILES=2500
    private const val MAX_ENTRIES=22_000
    private const val MAX_GAP=6
    private const val MAX_METADATA_BYTES=786_432L
    fun collect(root:Path):List<Path> {
        require(Files.isDirectory(root,NOFOLLOW_LINKS)) {"请选择本机音乐目录。"}
        val found=mutableListOf<Path>()
        var totalEntries=0
        Files.walkFileTree(root,emptySet(),MAX_GAP,object:SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir:Path,attrs:BasicFileAttributes):FileVisitResult {
                if(++totalEntries>=MAX_ENTRIES)return FileVisitResult.TERMINATE
                if(dir!=root && runCatching{Files.isHidden(dir)}.getOrDefault(false))return FileVisitResult.SKIP_SUBTREE
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file:Path,attrs:BasicFileAttributes):FileVisitResult {
                if(++totalEntries>=MAX_ENTRIES)return FileVisitResult.TERMINATE
                if(attrs.isRegularFile && !attrs.isSymbolicLink && file.extension.lowercase() in extensions)found.add(file)
                return if(found.size>=MAX_FILES) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file:Path,exc:java.io.IOException):FileVisitResult =
                if(++totalEntries>=MAX_ENTRIES) FileVisitResult.TERMINATE else FileVisitResult.CONTINUE
        })
        return found.sortedBy { it.toString().lowercase() }
    }

    fun track(file:Path):Track? {
        if(file.extension.lowercase() !in extensions || !Files.isRegularFile(file,NOFOLLOW_LINKS))return null
        val absolute=file.toAbsolutePath().normalize()
        val id=MessageDigest.getInstance("SHA-256").digest(absolute.toString().toByteArray(StandardCharsets.UTF_8))
            .take(10).joinToString("") { "%02x".format(it.toInt() and 255) }
        val tags=if(file.extension.equals("flac",true))runCatching{readFlacTags(absolute)}.getOrDefault(emptyMap())
            else LocalMusicTags.read(absolute,file.extension)
        val artist=tags["ARTIST"].orEmpty().filter(String::isNotBlank).distinct().joinToString(" / ")
        return Track(id="local_$id",title=tags["TITLE"]?.firstOrNull().orEmpty().ifBlank { file.nameWithoutExtension },
            artist=artist.ifBlank{"本地音乐"},album=tags["ALBUM"]?.firstOrNull().orEmpty(),
            source=MusicSource.LOCAL,localUri=absolute.toString(),artistNames=ArtistParser.extractArtists(artist),
            durationMs=LocalMusicDuration.read(absolute,file.extension),
            coverUrl=if(file.extension.lowercase() in setOf("flac","mp3","m4a"))"local-audio:local_"+id else null)
    }

    private fun readFlacTags(file:Path):Map<String,List<String>> = DataInputStream(
        BufferedInputStream(Files.newInputStream(file,READ,NOFOLLOW_LINKS))
    ).use{ stream->
        if(!stream.readNBytes(4).contentEquals(byteArrayOf(0x66,0x4c,0x61,0x43))) return emptyMap()
        var cumulative=0L
        repeat(64) {
            val header=stream.readUnsignedByte()
            val type=header and 0x7f
            val size=(stream.readUnsignedByte() shl 16)+(stream.readUnsignedByte() shl 8)+stream.readUnsignedByte()
            cumulative+=size+4
            if(cumulative>MAX_METADATA_BYTES) return emptyMap()
            if(type==4) return parseVorbisComment(stream.readNBytes(size))
            stream.skipNBytes(size.toLong())
            if(header and 0x80!=0) return emptyMap()
        }
        emptyMap()
    }

    private fun parseVorbisComment(bytes:ByteArray):Map<String,List<String>> {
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
