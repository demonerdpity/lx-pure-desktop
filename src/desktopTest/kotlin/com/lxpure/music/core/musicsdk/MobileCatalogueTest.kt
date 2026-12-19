package com.lxpure.music.core.musicsdk

import com.lxpure.music.core.catalog.recognizePlaylistShare
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.ui.discover.DiscoverSessionState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class MobileCatalogueTest {
    @Test fun readsAnonymousMobileOperationsWithExactSongIdsAndRetainsOrderAcrossShortPages()=runBlocking {
        val offsets=mutableListOf<Int>()
        val entries=mutableListOf<String>()
        val provider=MobilePublicQqProvider(MobilePublicTransport {url,request->
            assertEquals("https://u.y.qq.com/cgi-bin/musicu.fcg",url)
            val body=Json.parseToJsonElement(assertNotNull(request)).jsonObject
            assertEquals(setOf("format"),body.getValue("comm").jsonObject.keys)
            val key=(body.keys-"comm").single()
            val operation=body.getValue(key).jsonObject
            val method=operation.getValue("method").jsonPrimitive.content
            entries+=method
            when(method) {
                "get_playlist_by_tag" -> """{"code":0,"playlist":{"code":0,"data":{"v_playlist":[
                    {"tid":15,"title":"合法 &amp; 合成播放清单","creator_info":{"nick":"测试用户"},"song_ids":[9,4,5,6]}]}}}"""
                "uniform_get_Dissinfo" -> {
                    val offset=operation.getValue("param").jsonObject.getValue("song_begin").jsonPrimitive.content.toInt()
                    offsets+=offset
                    assertEquals(15,operation.getValue("param").jsonObject.getValue("disstid").jsonPrimitive.content.toInt())
                    val rows=if(offset==0) songs("First","Second") else songs("Second","Third")
                    """{"code":0,"req_1":{"code":0,"data":{"total_song_num":4,"dirinfo":{"title":"合成歌单"},"songlist":[$rows]}}}"""
                }
                "GetDetail" -> """{"code":0,"toplist":{"code":0,"data":{"data":{"title":"模拟热歌榜"},"songInfoList":[${songs("One")} ]}}}"""
                else->error("Non-approved operation: "+method)
            }
        })
        val hot=provider.getHotPlaylists(MusicSource.TX)
        assertEquals("15",hot.single().id)
        assertEquals("合法 & 合成播放清单",hot.single().name)
        val detail=provider.getCompletePlaylist(hot.single().id)
        assertEquals(listOf(0,2),offsets)
        assertEquals(listOf("tx_First","tx_Second","tx_Third"),detail.tracks.map{it.id})
        assertEquals("MediaFirst",detail.tracks.first().strMediaMid)
        assertEquals("2001",detail.tracks.first().songId)
        assertTrue(detail.tracks.all{it.source==MusicSource.TX})
        assertFalse(detail.hasMore)
        val chart=provider.getLeaderboardDetail(provider.leaderboards.first())
        assertEquals("模拟热歌榜",chart.playlist.name)
        assertEquals("tx_One",chart.tracks.single().id)
        assertEquals(listOf("get_playlist_by_tag","uniform_get_Dissinfo","uniform_get_Dissinfo","GetDetail"),entries)
    }

    @Test fun refusesProtectedOrUnexpectedClientRoutesWithoutFollowingAnything()=runBlocking {
        var hits=0
        val transport=MobilePublicTransport { _,_ ->
            hits++
            """{"code":0,"playlist":{"code":2001,"data":null}}"""
        }
        for(url in listOf(
            "http://u.y.qq.com/cgi-bin/musicu.fcg","https://u.y.qq.com/cgi-bin/musicu.fcg?x=1",
            "https://u.y.qq.com/cgi-bin/musics.fcg","https://u.y.qq.com:8443/cgi-bin/musicu.fcg",
            "https://user@u.y.qq.com/cgi-bin/musicu.fcg","https://u.y.qq.com.bad.example/cgi-bin/musicu.fcg",
            "https://127.0.0.1/cgi-bin/musicu.fcg","https://music.163.com/weapi/song/lyric"
        ))assertNull(transport.read(url,"{}"))
        assertEquals(0,hits)
        assertFailsWith<IllegalStateException>{MobilePublicQqProvider(transport).getHotPlaylists()}
        assertEquals(1,hits)
    }

    @Test fun usesOriginalNetEaseLyricsParserIncludingTranslationWithoutPersonalIdentity()=runBlocking {
        var requests=0
        val provider=MobilePublicNetEaseLyrics(MobilePublicTransport {url,body->
            requests++
            assertEquals("https://music.163.com/api/song/lyric?id=100&lv=-1&kv=-1&tv=-1&yv=1&ytv=1",url)
            assertNull(body)
            """{"code":200,"lrc":{"lyric":"[00:01.00]Hello"},"tlyric":{"lyric":"[00:01.00]你好"}}"""
        })
        assertTrue(provider.getLyric("100&extra=personal").isEmpty)
        assertEquals(0,requests)
        val lines=provider.getLyric("100")
        assertEquals("Hello",lines.lines.single().text)
        assertEquals("你好",lines.lines.single().translation)
        assertTrue(lines.hasTranslation)
        assertEquals(1,requests)
    }

    @Test fun recognizesMobileQqFullAndPlaysquareShareLinksWithoutAccountOrUnrelatedHost() {
        for(value in listOf("https://i2.y.qq.com/a/playlist/540",
            "打开歌曲分享 https://y.qq.com/n/yqq/playsquare/540.html",
            "https://y.qq.com/n/ryqq/playlist/540",
            "https://y.qq.com/n/yqq/playsquare/index.html?disstid=540")) {
            assertEquals(540L,recognizePlaylistShare(value)?.qqId,value)
        }
        assertNull(recognizePlaylistShare("https://another.example/playlist/540"))
        assertNull(recognizePlaylistShare("https://y.qq.com/n/ryqq/playlist/540?id=541"))
        assertNull(recognizePlaylistShare("https://y.qq.com/n/ryqq/artist/123?id=540"))
    }

    @Test fun keepsAndroidDiscoveryGenerationOnRefresh() {
        val original=DiscoverSessionState(selectedSource=MusicSource.TX)
        val refresh=original.requestRefresh()
        assertTrue(refresh.shouldFetchForCurrentState())
        assertSame(refresh,refresh.commitFetchedPlaylists(MusicSource.TX,original.generation,emptyList()))
        assertSame(refresh,refresh.commitFetchedPlaylists(MusicSource.WY,refresh.generation,emptyList()))
        assertEquals(null,refresh.commitFetchedPlaylists(MusicSource.TX,refresh.generation,emptyList()).refreshTargetSource)
    }

    private fun songs(vararg ids:String)=ids.mapIndexed { i,id ->
        """{"mid":"$id","id":${2001+i},"title":"$id","singer":[{"name":"Synthetic Artist"}],
           "album":{"mid":"Album$id","name":"Synthetic Album"},"file":{"media_mid":"Media$id","size_320mp3":250},"interval":40}"""
    }.joinToString(",")
}
