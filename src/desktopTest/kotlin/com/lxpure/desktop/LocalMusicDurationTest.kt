package com.lxpure.desktop

import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class LocalMusicDurationTest {
    @Test fun boundedMetadataFindsDurationsForWavFlacM4aAndMp3()=withRoom {
        val wav=Files.write(resolve("新测试.wav"),pcm(48_000,96_000))
        val local=assertNotNull(LocalMusicReader.track(wav))
        assertEquals(2000L,local.durationMs)
        val info=ByteArray(34).also {
            ByteBuffer.wrap(it,10,8).putLong((96_000L shl 44) or 288_000L)
        }
        val flac=Files.write(resolve("real-flac-header.flac"),
            "fLaC".encodeToByteArray()+i(0x80000022.toInt())+info+byteArrayOf(-1))
        assertEquals(3000L,LocalMusicReader.track(flac)?.durationMs)
        val v0=Files.write(resolve("m4a-v0.m4a"),box("mdat",byteArrayOf(0))+
            box("moov",box("mvhd",ByteArray(12)+i(48000)+i(108000))))
        assertEquals(2250L,LocalMusicDuration.read(v0,"m4a"))
        val v1=Files.write(resolve("m4a-v1.m4a"),box("moov",box("mvhd",i(1 shl 24)+
            ByteArray(16)+i(44100)+ByteBuffer.allocate(8).putLong(132300L).array())))
        assertEquals(3000L,LocalMusicDuration.read(v1,"m4a"))
        val encoded=ByteArray(3500).also {
            byteArrayOf(-1,-5,-112,100).copyInto(it)
            ("Info".encodeToByteArray()+i(1)+i(100)).copyInto(it,36)
        }
        val id3="ID3".encodeToByteArray()+byteArrayOf(4,0,0,0,0,0,4)+ByteArray(4)
        val mp3=Files.write(resolve("mp3-frame-count.mp3"),id3+encoded)
        assertEquals(2612L,LocalMusicReader.track(mp3)?.durationMs)
    }

    @Test fun malformedOrUndeclaredLengthsDoNotReportInventedDurations()=withRoom {
        val shortWav=pcm(48_000,48_000).copyOfRange(0,100)
        assertEquals(0L,LocalMusicDuration.read(Files.write(resolve("truncated.wav"),shortWav),"wav"))
        val invalidM4a=box("moov",box("mvhd",ByteArray(12)+i(48000)+i(-1)))
        assertEquals(0L,LocalMusicDuration.read(Files.write(resolve("bad.m4a"),invalidM4a),"m4a"))
        val noCount=ByteArray(4000).also {
            byteArrayOf(-1,-5,-112,100).copyInto(it)
            ("Xing".encodeToByteArray()+i(0)+i(Int.MAX_VALUE)).copyInto(it,36)
        }
        assertEquals(0L,LocalMusicDuration.read(Files.write(resolve("no-count.mp3"),noCount),"mp3"))
    }

    @Test fun realFolderScanRefreshesDurationsAndTagsWithStableIdentityAndOrder()=withRoom {
        val music=Files.createDirectory(resolve("合成音乐"))
        val first=Files.write(music.resolve("一.wav"),pcm(48_000,48_000,"初版"))
        Files.write(music.resolve("二.wav"),pcm(48_000,96_000))
        val data=resolve("separate-test-data")
        runBlocking {
            DesktopSession(silent=true,store=DesktopPlaybackStore(data)).use {session->
                assertEquals(2,session.scanLocalFolder(music))
                val original=session.localSongs.value
                val id=original.first{it.title=="初版"}.id
                assertEquals(1000L,original.first{it.id==id}.durationMs)
                Files.write(first,pcm(48_000,144_000,"更新"))
                assertEquals(0,session.scanLocalFolder(music))
                val after=session.localSongs.value
                assertEquals(original.map{it.id},after.map{it.id})
                assertEquals("更新",after.first{it.id==id}.title)
                assertEquals(3000L,after.first{it.id==id}.durationMs)
            }
            DesktopSession(silent=true,store=DesktopPlaybackStore(data)).use {session->
                assertEquals(3000L,session.localSongs.value.first{it.title=="更新"}.durationMs)
            }
        }
    }

    private fun pcm(rate:Int,frames:Int,title:String?=null):ByteArray {
        val fmt=ByteBuffer.allocate(16).order(LITTLE_ENDIAN)
            .putShort(1).putShort(1).putInt(rate).putInt(rate*2).putShort(2).putShort(16).array()
        fun chunk(name:String,data:ByteArray)=name.encodeToByteArray()+
            ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putInt(data.size).array()+data+ByteArray(data.size%2)
        val info=title?.let{chunk("LIST","INFO".encodeToByteArray()+chunk("INAM",it.encodeToByteArray()+byteArrayOf(0)))}
            ?:byteArrayOf()
        return chunk("RIFF","WAVE".encodeToByteArray()+chunk("fmt ",fmt)+info+chunk("data",ByteArray(frames*2)))
    }
    private fun box(name:String,data:ByteArray)=i(data.size+8)+name.encodeToByteArray()+data
    private fun i(value:Int)=ByteBuffer.allocate(4).putInt(value).array()
    private inline fun withRoom(action:Path.()->Unit) {
        val dir=Files.createTempDirectory("lx-local-duration")
        try {dir.action()} finally {dir.toFile().deleteRecursively()}
    }
}
