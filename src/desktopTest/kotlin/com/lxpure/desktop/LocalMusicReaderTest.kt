package com.lxpure.desktop

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.*

class LocalMusicReaderTest {
    @Test fun scansOnlyMusicAndReadsBoundedFlacTags() {
        val dir=Files.createTempDirectory("lx-local-scan")
        try {
            val nested=Files.createDirectories(dir.resolve("合成音乐"))
            val fixture=nested.resolve("file.FLAC")
            val comments=listOf("TITLE=月亮升起","ARTIST=合成乐团","ALBUM=夜行")
            fun int(value:Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
            val data=ByteArrayOutputStream().apply {
                write(int(0));write(int(comments.size))
                comments.forEach { text->val bytes=text.toByteArray();write(int(bytes.size));write(bytes) }
            }.toByteArray()
            val block=byteArrayOf((0x84).toByte(),(data.size shr 16).toByte(),(data.size shr 8).toByte(),data.size.toByte())
            Files.write(fixture, "fLaC".toByteArray()+block+data)
            Files.writeString(nested.resolve("notes.txt"),"unrelated fixture")
            Files.write(nested.resolve("other.ogg"),byteArrayOf(1,2,3))
            val songs=LocalMusicReader.collect(dir).mapNotNull(LocalMusicReader::track)
            assertEquals(1,songs.size)
            assertEquals("月亮升起",songs.single().title)
            assertEquals("合成乐团",songs.single().artist)
            assertEquals("夜行",songs.single().album)
            assertTrue(songs.single().isLocal)
            assertEquals(fixture.toAbsolutePath().toString(),songs.single().localUri)
        } finally {dir.toFile().deleteRecursively()}
    }
}
