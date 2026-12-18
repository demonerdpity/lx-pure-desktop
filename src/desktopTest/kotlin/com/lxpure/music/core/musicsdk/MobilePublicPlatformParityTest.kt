package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.*

class MobilePublicPlatformParityTest {
    @Test fun searchesKuwoWithMobileFields()=runBlocking {
        val provider=MobilePublicKuwoProvider(MobilePublicTransport { url,body ->
            assertNull(body)
            val endpoint=url.toHttpUrl()
            assertEquals("search.kuwo.cn",endpoint.host)
            assertEquals("/r.s",endpoint.encodedPath)
            assertEquals("kt",endpoint.queryParameter("client"))
            assertEquals("轻雪 合成",endpoint.queryParameter("all"))
            assertEquals("1",endpoint.queryParameter("pn"))
            assertEquals("30",endpoint.queryParameter("rn"))
            assertEquals("794762570",endpoint.queryParameter("uid"))
            assertEquals("kwplayer_ar_9.2.2.1",endpoint.queryParameter("ver"))
            assertEquals("2012",endpoint.queryParameter("strategy"))
            """{"abslist":[{"MUSICRID":"MUSIC_1047","SONGNAME":"合成 &amp; 歌曲","ARTIST":"甲&乙",
                "ALBUM":"合成专辑","DURATION":132,"hts_MVPIC":"120/cover.jpg","ALBUMID":"77",
                "N_MINFO":"level:2,bitrate:2000,format:flac,size:4M"}]}"""
        })
        val track=provider.search(" 轻雪 合成 ",2,30).single()
        assertEquals("kw_1047",track.id)
        assertEquals("合成 & 歌曲",track.title)
        assertEquals("甲 / 乙",track.artist)
        assertEquals("合成专辑",track.album)
        assertEquals(132_000L,track.durationMs)
        assertEquals("https://img1.kuwo.cn/star/albumcover/500/cover.jpg",track.coverUrl)
        assertEquals("77",track.albumId)
        assertEquals(listOf("甲","乙"),track.artistNames)
        assertEquals(listOf("flac"),track.qualities.map{it.type})
    }

    @Test fun searchesKugouWithMobileFields()=runBlocking {
        val hash="abcdef0123456789abcdef0123456789"
        val provider=MobilePublicKugouLyrics(MobilePublicTransport { url,body ->
            assertNull(body)
            val endpoint=url.toHttpUrl()
            assertEquals("songsearch.kugou.com",endpoint.host)
            assertEquals("/song_search_v2",endpoint.encodedPath)
            assertEquals("轻雪 合成",endpoint.queryParameter("keyword"))
            assertEquals("1",endpoint.queryParameter("page"))
            assertEquals("30",endpoint.queryParameter("pagesize"))
            assertEquals("0",endpoint.queryParameter("userid"))
            assertEquals("",endpoint.queryParameter("clientver"))
            assertEquals("WebFilter",endpoint.queryParameter("platform"))
            assertEquals("2",endpoint.queryParameter("filter"))
            assertEquals("1",endpoint.queryParameter("iscorrection"))
            assertEquals("0",endpoint.queryParameter("privilege_filter"))
            assertEquals("1",endpoint.queryParameter("area_code"))
            """{"error_code":0,"data":{"lists":[{"FileHash":"$hash","Audioid":"9001",
                "SongName":"合成歌曲","OriSongName":"合成 &amp; 歌曲","Suffix":"flac",
                "Singers":[{"name":"歌手甲"},{"name":"歌手乙"}],"SingerName":"合成歌手",
                "AlbumName":"专辑","AlbumID":"88","Duration":132,"FileSize":4000000,
                "HQFileSize":10000000,"HQFileHash":"hqhash","SQFileSize":30000000,"SQFileHash":"sqhash",
                "Image":"http://imge.kugou.com/{size}/cover.jpg"}]}}"""
        })
        val track=provider.search(" 轻雪 合成 ").single()
        assertEquals("kg_9001_$hash",track.id)
        assertEquals("合成 & 歌曲 flac",track.title)
        assertEquals("歌手甲 / 歌手乙",track.artist)
        assertEquals("专辑",track.album)
        assertEquals(132_000L,track.durationMs)
        assertEquals("https://imge.kugou.com/400/cover.jpg",track.coverUrl)
        assertEquals("88",track.albumId)
        assertEquals(hash,track.hash)
        assertEquals("9001",track.songmid)
        assertEquals(listOf("128k","320k","flac"),track.qualities.map{it.type})
        assertEquals(listOf(hash,"hqhash","sqhash"),track.qualities.map{it.hash})
        assertEquals(listOf("歌手甲","歌手乙"),track.artistNames)
    }

    @Test fun parsesQqPublicLyricsWithTranslationAndHtmlEntities()=runBlocking {
        val lyric=java.util.Base64.getEncoder().encodeToString(
            "[00:01.00]Hello &amp; world&#10;[00:02.50]Second line".toByteArray())
        val trans=java.util.Base64.getEncoder().encodeToString(
            "[00:01.00]你好&#10;[00:02.50]第二句".toByteArray())
        val catalogue=MobilePublicCatalogue(MobilePublicTransport { url,body ->
            assertNull(body)
            val endpoint=url.toHttpUrl()
            assertEquals("c.y.qq.com",endpoint.host)
            assertEquals("/lyric/fcgi-bin/fcg_query_lyric_new.fcg",endpoint.encodedPath)
            assertEquals("Mid",endpoint.queryParameter("songmid"))
            assertEquals("json",endpoint.queryParameter("format"))
            assertEquals("0",endpoint.queryParameter("nobase64"))
            """{"code":0,"lyric":"$lyric","trans":"$trans"}"""
        })
        val track=Track("tx_Mid","合成歌曲","合成歌手",source=MusicSource.TX,songmid="Mid")
        val parsed=catalogue.getDirectLyrics(track)
        assertEquals(listOf(1000L,2500L),parsed.lines.map{it.timeMs})
        assertEquals(listOf("Hello & world","Second line"),parsed.lines.map{it.text})
        assertEquals(listOf("你好","第二句"),parsed.lines.map{it.translation})
        assertTrue(parsed.hasTranslation)
        assertEquals("合成歌曲",track.title)
    }

    @Test fun whitelistsOnlyMobileSearchAndQqLyricRoutes()=runBlocking {
        var hits=0
        val transport=MobilePublicTransport {_,_->hits++; "{}"}
        val kuwo="https://search.kuwo.cn/r.s?client=kt&all=x&pn=0&rn=30&uid=794762570"+
            "&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&ft=music"+
            "&cluster=0&strategy=2012&encoding=utf8&rformat=json&vermerge=1&mobi=1&issubtitle=1"
        val kugou="https://songsearch.kugou.com/song_search_v2?keyword=x&page=1&pagesize=30"+
            "&userid=0&clientver=&platform=WebFilter&filter=2&iscorrection=1"+
            "&privilege_filter=0&area_code=1"
        val qq="https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=abc&format=json&nobase64=0"
        assertNotNull(transport.read(kuwo))
        assertNotNull(transport.read(kugou))
        assertNotNull(transport.read(qq))
        assertEquals(3,hits)
        assertNull(transport.read("$kuwo&extra=1"))
        assertNull(transport.read("$kugou&extra=1"))
        assertNull(transport.read("$qq&extra=1"))
        assertNull(transport.read(kuwo.replace("https://","http://")))
        assertNull(transport.read(
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=abc&format=json"))
        assertEquals(3,hits)
    }
}
