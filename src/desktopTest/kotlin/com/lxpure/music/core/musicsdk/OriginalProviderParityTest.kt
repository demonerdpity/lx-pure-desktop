package com.lxpure.music.core.musicsdk

import com.lxpure.desktop.DesktopPlaybackStore
import com.lxpure.desktop.DesktopSession
import com.lxpure.desktop.readMobileSharedPlaylist
import com.lxpure.desktop.saveMobileSharedPlaylist
import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.*

class OriginalProviderParityTest {
    @Test fun netEaseUsesOriginalTrackDecoderPublicSearchAndActualUserShareImportEntryPoint()=runBlocking {
        val track="""{"id":3701,"name":"纸飞机","artists":[{"name":"轻雪合成"}],
            "album":{"id":8,"name":"合成专辑","picUrl":"https://p1.music.126.net/example.jpg"},"duration":72000}"""
        var calls=0
        val catalogue=MobilePublicCatalogue(MobilePublicTransport{url,body->
            calls++
            assertNull(body)
            when {
                "/api/search/get?" in url -> """{"code":200,"result":{"songs":[$track]}}"""
                "/api/playlist/detail?id=30" in url -> """{"code":200,"result":{"id":30,"name":"合成样本","trackCount":1,"tracks":[$track]}}"""
                else ->error("Unexpected endpoint "+url)
            }
        })
        val match=catalogue.searchSinglePlatform(MusicSource.WY,"纸飞机",1,5).single()
        assertEquals("wy_3701",match.id)
        assertEquals("轻雪合成",match.artist)
        assertEquals("合成专辑",match.album)
        assertEquals(72_000L,match.durationMs)
        assertEquals("3701",match.songmid)
        val detail=readMobileSharedPlaylist("合成网易云：https://music.163.com/#/playlist?id=30",catalogue)
        assertEquals(listOf(match),detail.tracks)
        val root=Files.createTempDirectory("lx-mobile-public-share-test")
        try {
            val ledger=DesktopLxLedger(root.resolve("sync"))
            val id=assertNotNull(saveMobileSharedPlaylist(ledger,detail))
            assertEquals(listOf("wy_3701"),ledger.view.value.lists.single{it.id==id}.importableTracks().map(Track::id))
            assertNull(saveMobileSharedPlaylist(ledger,detail))
            assertEquals(2,calls)
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun groupsRealPublicQqShapeWithNetEaseWithoutLosingSeparateLiveVersion()=runBlocking {
        val catalogue=MobilePublicCatalogue(MobilePublicTransport { url,body->
            assertNull(body)
            if("c.y.qq.com" in url) {
                assertTrue("g_tk" !in url && "uin" !in url)
                """{"code":0,"data":{"song":{"list":[
                    {"songmid":"MobileQQ","songid":4301,"songname":"纸飞机","singer":[{"name":"轻雪合成"}],
                    "albummid":"AlbumQq","albumname":"乡野","strMediaMid":"PrivateSandboxId","size320":500,"interval":72},
                    {"songmid":"LiveQQ","songname":"纸飞机 (Live)","singer":[{"name":"轻雪合成"}],"interval":72}
                ]}}}"""
            } else """{"code":200,"result":{"songs":[{"id":3701,"name":"纸飞机","artists":[{"name":"轻雪合成"}],"duration":72000}]}}"""
        })
        val songs=catalogue.searchAggregated("纸飞机")
        assertEquals(listOf("wy_3701","tx_LiveQQ"),songs.map(Track::id))
        val qq=songs.first().alternates.single()
        assertEquals("tx_MobileQQ",qq.id)
        assertEquals("PrivateSandboxId",qq.strMediaMid)
        assertEquals("4301",qq.songId)
        assertEquals("AlbumQq",qq.albumId)
    }

    @Test fun qishuiUsesMobileCursorChartAndLyricsThenSavesInPrivateProfileNotLxProtocol():Unit=runBlocking {
        val track1="""{"id":"703200001","name":"合成曲目 A","artists":[{"name":"合成艺人"}],"duration":75000}"""
        val track2="""{"id":"703200002","name":"合成曲目 B","artists":[{"name":"合成艺人"}],"duration":85000}"""
        val cursors=mutableListOf<String>()
        val catalogue=MobilePublicCatalogue(MobilePublicTransport{url,body->
            when {
                url.endsWith("/luna/discover/mix") -> """{"inner_block":[{"resources":[{"entity":{"playlist":{
                    "id":"703100001","title":"汽水合成公开歌单","resource_cnt":{"track_cnt":2}}}}]}]}"""
                url.endsWith("/luna/playlist/detail") -> {
                    val parsed=Json.parseToJsonElement(assertNotNull(body)).jsonObject
                    val cursor=parsed.getValue("cursor").jsonPrimitive.content
                    cursors+=cursor
                    val track=if(cursor.isEmpty())track1 else track2
                    """{"playlist":{"id":"703100001","title":"汽水合成公开歌单","resource_cnt":{"track_cnt":2}},
                        "media_resources":[{"entity":{"track_wrapper":{"track":$track}}}],
                        "has_more":${cursor.isEmpty()},"next_cursor":"next"}"""
                }
                "/luna/pc/charts/" in url -> """{"chart":{"title":"合成排行榜","track_ranks":[{"track":$track1}]}}"""
                "/luna/h5/seo_track?" in url -> """{"lyric":{"content":"[00:00.30]合成原平台歌词"}}"""
                else -> error("Unexpected endpoint "+url)
            }
        })
        assertEquals(listOf("703100001"),catalogue.getHotPlaylists(MusicSource.SODA).map{it.id})
        val detail=catalogue.getPlaylistDetail(MusicSource.SODA,"703100001")
        assertEquals(listOf("","next"),cursors)
        assertEquals(listOf("soda_703200001","soda_703200002"),detail.tracks.map(Track::id))
        assertEquals("合成原平台歌词",catalogue.getDirectLyrics(detail.tracks.first()).lines.single().text)
        assertEquals("合成排行榜",catalogue.getLeaderboardDetail(catalogue.getLeaderboards(MusicSource.SODA).first()).playlist.name)
        val root=Files.createTempDirectory("lx-private-qishui-catalogue")
        try {
            val store=DesktopPlaybackStore(root.resolve("local"))
            DesktopSession(silent=true,store=store).use {session->
                assertEquals("soda_703100001",session.savePrivateCataloguePlaylist(detail,false))
                assertNull(session.savePrivateCataloguePlaylist(detail,false))
            }
            assertEquals(detail.tracks,store.load().localPlaylists.single().publicTracks)
            assertFailsWith<IllegalStateException>{saveMobileSharedPlaylist(DesktopLxLedger(root.resolve("ledger")),detail)}
        } finally {root.toFile().deleteRecursively()}
    }

    @Test fun waitsForSourceFailureThenUsesAndroidMatchingAndKeepsWrongVersionOut()=runBlocking {
        val original=Track("tx_Original","纸飞机","轻雪合成",songmid="Original",source=MusicSource.TX,durationMs=72000)
        val trueMatch=original.copy(id="wy_3701",songmid="3701",source=MusicSource.WY)
        val wrongVersion=trueMatch.copy(id="wy_3702",songmid="3702",title="纸飞机 (Live)")
        val script=DesktopScript("CI 仅测试本站", """
            /** @name CI 仅测试本站 */
            lx.on(lx.EVENT_NAMES.request,function(req) {
              if(req.source==="wy" && String(req.info.musicInfo.songmid)==="3701")
                return "https://media.example/synthetic.flac";
              throw new Error("No audio on this synthetic platform");
            });
            lx.send(lx.EVENT_NAMES.inited,{sources:{
                tx:{type:"music",actions:["musicUrl"],qualitys:["flac"]},
                wy:{type:"music",actions:["musicUrl"],qualitys:["flac"]}
            }});
        """.trimIndent(),setOf("media.example"))
        var finds=0
        val fallback=DesktopSourceFallback(DesktopScriptRuntime())
        val response=fallback.firstPlayable(original,AudioQuality.FLAC,listOf(script),
            discoverAlternates={ allowed ->
                finds++;assertEquals(setOf("wy"),allowed)
                listOf(wrongVersion,trueMatch)
            }) {actual->
                assertEquals(trueMatch.id,actual.track.id)
                actual
            }
        assertEquals(trueMatch,assertNotNull(response).track)
        assertEquals(1,finds)
        val start=fallback.firstPlayable(trueMatch,AudioQuality.FLAC,listOf(script),
            discoverAlternates={error("A working original must not query another platform")}){it}
        assertEquals(trueMatch,assertNotNull(start).track)
    }
}
