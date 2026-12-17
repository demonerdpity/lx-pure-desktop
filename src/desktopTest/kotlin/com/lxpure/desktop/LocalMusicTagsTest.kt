package com.lxpure.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.test.*

class LocalMusicTagsTest {
    @Test fun readsChineseId3WavInfoAndM4aTextThroughBoundedTagParser() {
        val dir=Files.createTempDirectory("lx-tag-proof")
        try {
            val id3Fields=listOf("TIT2" to "中文标题","TPE1" to "合成歌手","TALB" to "合集").map{(key,text)->
                val value=byteArrayOf(3)+text.encodeToByteArray()
                key.encodeToByteArray()+len(value.size)+byteArrayOf(0,0)+value
            }.reduce(ByteArray::plus)
            fun safe(n:Int)=ByteArray(4){i->((n shr((3-i)*7)) and 127).toByte()}
            val f=Files.write(dir.resolve("文件名.mp3"),"ID3".encodeToByteArray()+byteArrayOf(3,0,0)+safe(id3Fields.size)+id3Fields)
            val mp3=assertNotNull(LocalMusicReader.track(f))
            assertEquals("中文标题",mp3.title);assertEquals("合成歌手",mp3.artist);assertEquals("合集",mp3.album)
            fun riff(name:String,data:ByteArray):ByteArray =
                name.encodeToByteArray()+len(data.size,ByteOrder.LITTLE_ENDIAN)+data+
                    if(data.size%2==0)byteArrayOf() else byteArrayOf(0)
            val info="INFO".encodeToByteArray()+riff("INAM","清晨".encodeToByteArray()+byteArrayOf(0))+
                riff("IART","本地乐手".encodeToByteArray())+riff("IPRD","唱片".encodeToByteArray())
            val w=Files.write(dir.resolve("fixture.wav"),riff("RIFF","WAVE".encodeToByteArray()+riff("LIST",info)))
            val wav=assertNotNull(LocalMusicReader.track(w))
            assertEquals("清晨",wav.title);assertEquals("本地乐手",wav.artist);assertEquals("唱片",wav.album)
            fun box(name:String,data:ByteArray)=len(data.size+8)+name.toByteArray(Charsets.ISO_8859_1)+data
            fun field(name:String,text:String)=box(name,box("data",len(1)+len(0)+text.encodeToByteArray()))
            val m4a=Files.write(dir.resolve("fixture.m4a"),box("moov",box("udta",box("meta",len(0)+
                box("ilst",field("©nam","纯音乐")+field("©ART","测试歌手")+field("©alb","录音室"))))))
            val m=LocalMusicTags.read(m4a,"m4a")
            assertEquals(listOf("纯音乐"),m["TITLE"]);assertEquals(listOf("测试歌手"),m["ARTIST"])
            assertEquals(listOf("录音室"),m["ALBUM"])
        } finally {dir.toFile().deleteRecursively()}
    }

    @Test fun ignoresCorruptHugeMetadataWithoutReadingWholeFile() {
        val dir=Files.createTempDirectory("lx-bad-tag-proof")
        try {
            val file=Files.write(dir.resolve("写坏名字.mp3"),
                "ID3".encodeToByteArray()+byteArrayOf(4,0,0,127,127,127,127))
            assertEquals("写坏名字",LocalMusicReader.track(file)?.title)
        } finally {dir.toFile().deleteRecursively()}
    }
    @Test fun thumbnailReaderUsesOnlySelectedLocalFileAndReadsBoundedEmbeddedPictures() {
        val dir=Files.createTempDirectory("lx-local-cover-proof")
        try {
            val picture=java.io.ByteArrayOutputStream().also { output ->
                javax.imageio.ImageIO.write(java.awt.image.BufferedImage(8,6,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",output)
            }.toByteArray()
            val apic=byteArrayOf(0)+"image/png".encodeToByteArray()+byteArrayOf(0,3,0)+picture
            val frame="APIC".encodeToByteArray()+len(apic.size)+byteArrayOf(0,0)+apic
            val headerSize=ByteArray(4){i->((frame.size shr ((3-i)*7)) and 127).toByte()}
            val mp3=Files.write(dir.resolve("fixture.mp3"),"ID3".encodeToByteArray()+byteArrayOf(3,0,0)+headerSize+frame)
            val track=assertNotNull(LocalMusicReader.track(mp3))
            assertTrue(track.coverUrl.orEmpty().startsWith("local-audio:"))
            assertContentEquals(picture,LocalMusicTags.cover(mp3,"mp3"))
            val mime="image/png".encodeToByteArray()
            val fields=len(3)+len(mime.size)+mime+len(0)+len(8)+len(6)+len(24)+len(0)+len(picture.size)+picture
            val flacHeader=byteArrayOf(0x86.toByte(),(fields.size shr 16).toByte(),(fields.size shr 8).toByte(),fields.size.toByte())
            val flac=Files.write(dir.resolve("fixture.flac"),"fLaC".encodeToByteArray()+flacHeader+fields)
            assertContentEquals(picture,LocalMusicTags.cover(flac,"flac"))
            fun box(name:String,data:ByteArray)=len(data.size+8)+name.encodeToByteArray()+data
            val aac=Files.write(dir.resolve("fixture.m4a"),box("moov",box("udta",box("meta",len(0)+
                box("ilst",box("covr",box("data",len(14)+len(0)+picture)))))))
            assertContentEquals(picture,LocalMusicTags.cover(aac,"m4a"))
            assertNull(LocalMusicTags.cover(aac,"wav"))
        } finally {dir.toFile().deleteRecursively()}
    }

    private fun len(n:Int,order:ByteOrder=ByteOrder.BIG_ENDIAN)=ByteBuffer.allocate(4).order(order).putInt(n).array()
}
