package com.lxpure.desktop

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopOnlineLyricsTest {
    private val original=Track("wy_fixture","合成曲 & 色彩","合成作者","合成专辑",source=MusicSource.WY,durationMs=102_300)
    private val mock="""{"trackName":"合成曲 & 色彩","artistName":"合成作者","duration":102,"instrumental":false,"syncedLyrics":"[00:05.40]合成测试句"}"""
    @Test fun onlyKnownRemoteMetadataAndExactMatchAllowLyrics()=runBlocking {
        var sent=0
        val client=DesktopOnlineLyrics { url->
            sent++
            assertEquals("lrclib.net",url.host)
            assertEquals("/api/get",url.encodedPath)
            assertEquals("合成曲 & 色彩",url.queryParameter("track_name"))
            assertEquals(setOf("track_name","artist_name","album_name","duration"),url.queryParameterNames)
            DesktopOnlineLyrics.Reply(200,mock)
        }
        assertNull(client.lookup(original.copy(source=MusicSource.LOCAL,localUri="synthetic.personal.wav")))
        assertEquals("合成测试句",assertNotNull(client.lookup(original)).lines.single().text)
        assertNotNull(client.lookup(original))
        assertEquals(1,sent)
        assertNull(DesktopOnlineLyrics.parse(original,mock.replace("102","112")))
        assertNull(DesktopOnlineLyrics.parse(original,mock.replace("合成作者","异名")))
    }
    @Test fun honorsRateLimitWithoutTryingAnotherProvider()=runBlocking {
        var calls=0
        val client=DesktopOnlineLyrics {
            calls++;DesktopOnlineLyrics.Reply(429,null,62L)
        }
        assertNull(client.lookup(original))
        assertNull(client.lookup(original.copy(title="另一首合成曲")))
        assertEquals(1,calls)
    }
}
