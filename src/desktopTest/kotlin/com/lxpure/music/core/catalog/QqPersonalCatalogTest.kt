package com.lxpure.music.core.catalog

import com.lxpure.music.domain.model.MusicSource
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class QqPersonalCatalogTest {
    private fun data(text:String)=Json.parseToJsonElement(text).jsonObject
    @Test fun searchUsesPublicSchemaAndOnlyReturnsValidatedMetadataLinks()=runBlocking {
        val catalog=QqPersonalCatalog { action,body ->
            assertEquals(QqCatalogAction.Search,action)
            assertEquals("0.0.4",body["comm"]!!.jsonObject["skill_version"]!!.jsonPrimitive.content)
            val params=body["params"]!!.jsonObject
            assertEquals("合成音乐",params["keyword"]!!.jsonPrimitive.content)
            assertEquals(1,params["page"]!!.jsonPrimitive.int)
            assertEquals("0",params["type"]!!.jsonPrimitive.content)
            data("""{"ret":0,"songs":[
               {"songMid":"zzTest007","songName":"合成曲","singerName":"合成作者","songH5Url":"https://foreign.fixture.example/o"},
               {"songMid":"zzTest007","songName":"重复项","singerName":"合成作者"},
               {"songMid":"zzz/testing?","songName":"无效 ID","singerName":"合成作者"}
             ],"hasMore":true}""")
        }
        val page=catalog.songs(" 合成音乐 ",1)
        assertTrue(page.more)
        assertEquals(1,page.songs.size)
        val song=page.songs.single()
        assertEquals(MusicSource.TX,song.track.source)
        assertEquals("zzTest007",song.track.songmid)
        assertEquals("https://i2.y.qq.com/a/song/zzTest007",song.officialPage)
    }

    @Test fun chartsRecommendationsAndShareResolutionAreIndependentExplicitCalls()=runBlocking {
        val calls=mutableListOf<QqCatalogAction>()
        val catalog=QqPersonalCatalog { action,body ->
            calls.add(action)
            when(action) {
                QqCatalogAction.Daily -> data("""{"songlist":[{"songMid":"synth01","songName":"示例推荐","singerName":"示例作者"}]}""")
                QqCatalogAction.Charts -> data("""{"groupList":[{"groupName":"示例分类","groupTopList":[{"topId":42,"topName":"合成榜单"}]}]}""")
                QqCatalogAction.ChartDetail -> {
                    assertEquals(42,body["params"]!!.jsonObject["topId"]!!.jsonPrimitive.int)
                    data("""{"topId":42,"topName":"合成榜单","trackList":[{"songMid":"synth02","songName":"示例榜首"}],"hasMore":false}""")
                }
                QqCatalogAction.PlaylistDetail -> {
                    assertEquals(827L,body["params"]!!.jsonObject["dissId"]!!.jsonPrimitive.long)
                    data("""{"dissId":827,"dissName":"示例歌单","trackList":[{"songMid":"synth03","songName":"示例曲目"}],"hasMore":true}""")
                }
                else -> error("Unexpected query")
            }
        }
        assertEquals("示例推荐",catalog.daily().songs.single().track.title)
        assertEquals(CatalogChart("示例分类",42,"合成榜单"),catalog.charts().single())
        assertEquals("示例榜首",catalog.chart(42).songs.single().track.title)
        val imported=catalog.sharedPlaylist("合成分享： https://i2.y.qq.com/a/playlist/827?foo=synthetic 。")
        assertEquals("示例歌单",imported.title)
        assertTrue(imported.more)
        assertEquals(listOf(QqCatalogAction.Daily,QqCatalogAction.Charts,QqCatalogAction.ChartDetail,QqCatalogAction.PlaylistDetail),calls)
    }

    @Test fun playlistSearchUsesOfficialTypeAndMayPreviewIncludedId()=runBlocking {
        val calls=mutableListOf<QqCatalogAction>()
        val catalog=QqPersonalCatalog { action,body ->
            calls+=action
            val params=body["params"]!!.jsonObject
            when(action) {
                QqCatalogAction.Search -> {
                    assertEquals("2",params["type"]!!.jsonPrimitive.content)
                    assertEquals("合成跑步",params["keyword"]!!.jsonPrimitive.content)
                    assertEquals(0,params["page"]!!.jsonPrimitive.int)
                    data("""{"playlists":[{"dissId":10,"dissName":"合成跑步","creatorName":"示例作者"},{"dissId":10,"dissName":"重复"},{"dissId":0,"dissName":"非法"}],"hasMore":true}""")
                }
                QqCatalogAction.PlaylistDetail -> {
                    assertEquals(10,params["dissId"]!!.jsonPrimitive.int)
                    data("""{"dissId":10,"dissName":"合成跑步","trackList":[{"songMid":"test110","songName":"测试一首"}]}""")
                }
                QqCatalogAction.Radio -> data("""{"songlist":[{"songMid":"test111","songName":"合成电台"}]}""")
                else -> error("Unexpected query")
            }
        }
        val found=catalog.playlists("合成跑步")
        assertEquals(CatalogPlaylistHit(10,"合成跑步","示例作者"),found.items.single())
        assertTrue(found.more)
        assertEquals("测试一首",catalog.sharedPlaylist(found.items.single().id.toString()).songs.single().track.title)
        assertEquals("合成电台",catalog.radio().songs.single().track.title)
        assertEquals(listOf(QqCatalogAction.Search,QqCatalogAction.PlaylistDetail,QqCatalogAction.Radio),calls)
    }

    @Test fun rejectsUnrecognizedShareInputsBeforeAnyNetworkAndStopsOnProviderError()=runBlocking {
        var transportCalls=0
        val client=QqPersonalCatalog { _,_-> transportCalls++;data("""{"ret":5,"msg":"不展示外部错误源码","songs":[]}""") }
        listOf(
            "https://i2.y.qq.com.foreign.fixture.example/a/playlist/71",
            "http://i2.y.qq.com/a/playlist/71","https://i2.y.qq.com:10443/a/playlist/71",
            "https://u:p@i2.y.qq.com/a/playlist/71","https://i2.y.qq.com/a/playlist/71/extra",
            "https://i2.y.qq.com/a/playlist/71%2F99","http://127.0.0.1/71"
        ).forEach { bad -> assertFailsWith<CatalogUnavailable> { client.sharedPlaylist(bad) } }
        assertEquals(0,transportCalls)
        assertFailsWith<CatalogUnavailable> { client.songs("合成失败") }
        assertEquals(1,transportCalls)
    }
}
