package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.catalog.recognizePlaylistShare
import com.lxpure.music.domain.model.MusicSource
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.*

class MobileKuwoAndroidParityTest {
    @Test fun restoresExactAndroidChartIdsPlaylistAndLyricsWithNoClientIdentity()=runBlocking {
        val endpoints=mutableListOf<String>()
        val provider=MobilePublicCatalogue(MobilePublicTransport { url,body ->
            assertNull(body)
            val endpoint=url.toHttpUrl()
            assertTrue(endpoint.isHttps)
            assertTrue(endpoint.queryParameterNames.none{it in setOf("loginUid","appUid","vipver","identity","uid","sign")})
            endpoints+=endpoint.host
            when(endpoint.host) {
                "wapi.kuwo.cn" -> """{"code":200,"data":{"data":[{"id":"2345","name":"合成 &amp; 公开歌单",
                    "img":"http://img1.kuwo.cn/star/cover.jpg","uname":"测试者","total":2}]}}"""
                "nplserver.kuwo.cn" -> {
                    assertEquals("2345",endpoint.queryParameter("pid"))
                    """{"result":"ok","total":"2","title":"合成歌单","musiclist":[$FIRST,$SECOND]}"""
                }
                "kbangserver.kuwo.cn" -> {
                    assertEquals("93",endpoint.queryParameter("id"))
                    """{"name":"合成飙升榜","musiclist":[$FIRST,$SECOND]}"""
                }
                "www.kuwo.cn" -> """{"code":200,"data":{"lrclist":[]}}"""
                "m.kuwo.cn" -> """{"status":200,"data":{"lrclist":[
                    {"time":"2.250","lineLyric":"合成第二句"},
                    {"time":1.125,"lineLyric":"测试 &amp; 合成第一句"}]}}"""
                else->error("Unexpected body")
            }
        })
        assertTrue(MusicSource.KW in provider.availableDiscoverySources)
        assertEquals(listOf("93","16","17","158","104","22"),provider.getLeaderboards(MusicSource.KW).map{it.bangId})
        val recommendation=provider.getHotPlaylists(MusicSource.KW).single()
        assertEquals("合成 & 公开歌单",recommendation.name)
        assertEquals("https://img1.kuwo.cn/star/cover.jpg",recommendation.coverUrl)
        val share=recognizePlaylistShare("我分享的歌单 https://www.kuwo.cn/playlist_detail/2345")!!
        assertEquals(MusicSource.KW,share.site)
        assertEquals(recommendation.id,share.remoteId)
        assertEquals(share,recognizePlaylistShare("https://m.kuwo.cn/h5app/playlist/2345"))
        val detail=provider.getPlaylistDetail(share.site,share.remoteId!!)
        val chart=provider.getLeaderboardDetail(provider.getLeaderboards(MusicSource.KW).first())
        assertEquals(listOf("kw_1047","kw_1048"),detail.tracks.map{it.id})
        assertEquals(detail.tracks,chart.tracks)
        val track=detail.tracks.first()
        assertEquals(listOf("甲","乙"),track.artistNames)
        assertEquals("Album",track.album)
        assertTrue(track.qualities.any{it.type=="flac"})
        val lyrics=provider.getDirectLyrics(track)
        assertEquals(listOf(1125L,2250L),lyrics.lines.map{it.timeMs})
        assertEquals("测试 & 合成第一句",lyrics.lines.first().text)
        assertEquals(listOf("wapi.kuwo.cn","nplserver.kuwo.cn","kbangserver.kuwo.cn","www.kuwo.cn","m.kuwo.cn"),endpoints)
    }

    @Test fun refusesClearTextAndAlternateDestinationAndDoesNotRetryARefusedLyric()=runBlocking {
        var attempts=0
        val transport=MobilePublicTransport { url,_->
            attempts++
            assertEquals("www.kuwo.cn",url.toHttpUrl().host)
            throw PublicCatalogueRefused(403)
        }
        assertNull(transport.read("http://www.kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=123&httpsStatus=1"))
        assertNull(transport.read("https://www.kuwo.cn/openapi/v1/www/lyric/getlyric?musicId=123&httpsStatus=1&uid=123"))
        assertNull(transport.read("https://www.kuwo.cn.example/openapi/v1/www/lyric/getlyric?musicId=123&httpsStatus=1"))
        assertTrue(MobilePublicKuwoProvider(transport).getLyric("123").isEmpty)
        assertEquals(1,attempts)
        assertEquals("https://bad.example/star/cover.jpg",MobilePublicKuwoProvider.normalizeCover("https://bad.example/star/cover.jpg"))
        assertEquals("https://cdn.synthetic.example/cover.jpg?x=1",MobilePublicKuwoProvider.normalizeCover("http://cdn.synthetic.example/cover.jpg?x=1"))
        assertEquals("https://img2.kuwo.cn/other/cover.png",MobilePublicKuwoProvider.normalizeCover("//img2.kuwo.cn/other/cover.png"))
        assertEquals("https://img1.kuwo.cn/star/albumcover/500/abc.jpg",MobilePublicKuwoProvider.normalizeCover("120/abc.jpg"))
        assertEquals("https://img1.kuwo.cn/star/albumcover/abc.jpg",MobilePublicKuwoProvider.normalizeCover("abc.jpg"))
        assertNull(MobilePublicKuwoProvider.normalizeCover("ftp://bad.example/cover.jpg"))
        assertNull(recognizePlaylistShare("https://www.kuwo.cn/playlist_detail/23?pid=24"))
        assertNull(recognizePlaylistShare("https://www.kuwo.cn/artist/23?id=24"))
    }

    @Test fun refusesPartialOrInvalidPlaylistBeforeAnySave()=runBlocking {
        var hit=0
        val p=MobilePublicKuwoProvider(MobilePublicTransport {_,_->
            hit++
            """{"result":"ok","total":20,"title":"partial","musiclist":[$FIRST]}"""
        })
        assertFailsWith<IllegalArgumentException>{p.getPlaylistDetail("789")}
        assertEquals(1,hit)
    }

    companion object {
        private const val FIRST="""{"id":1047,"name":"First","artist":"甲&乙","album":"Album","duration":132,
            "N_MINFO":"level:2,bitrate:2000,format:flac,size:4M"}"""
        private const val SECOND="""{"id":"1048","name":"Second","artist":"独唱","duration":"120"}"""
    }
}
