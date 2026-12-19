package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class MobileLyricFallbackTest {
    @Test fun usesMobileMatchingForQqLyricsViaPublicNetEaseAndDoesNotReadLiveOrUnrelatedResults()=runBlocking {
        val lyricRequests=mutableListOf<String>()
        val catalogue=MobilePublicCatalogue(MobilePublicTransport{url,body->
            assertNull(body)
            if("fcg_query_lyric_new.fcg?" in url) {
                """{"code":0,"lyric":"","trans":""}"""
            } else if("/api/search/get?" in url) {
                """{"code":200,"result":{"songs":[
                    {"id":1001,"name":"纸飞机 (Live)","artists":[{"name":"轻雪合成"}],"duration":72000},
                    {"id":1002,"name":"纸飞机","artists":[{"name":"陌生艺人"}],"duration":72000},
                    {"id":1003,"name":"纸飞机","artists":[{"name":"轻雪合成"}],"duration":98000},
                    {"id":1004,"name":"纸飞机","artists":[{"name":"轻雪合成"}],"duration":73500}
                ]}}"""
            } else {
                lyricRequests+=url.substringAfter("id=").substringBefore('&')
                """{"code":200,"lrc":{"lyric":"[00:00.30]Same version lyric"},"tlyric":{"lyric":"[00:00.30]这是同一版"}}"""
            }
        })
        val original=Track("tx_Alpha","纸飞机","轻雪合成",source=MusicSource.TX,songmid="Alpha",durationMs=72000)
        val lyric=catalogue.fetchLyrics(original)
        assertEquals(listOf("1004"),lyricRequests)
        assertEquals("Same version lyric",lyric.lines.single().text)
        assertEquals("这是同一版",lyric.lines.single().translation)
    }

    @Test fun kugouUsesOnlyItsOwnPublicLyricGrantForTheOriginalPhoneFlow()=runBlocking {
        val hash="0123456789abcdef0123456789abcdef"
        var requests=0
        val downloadFmts=mutableListOf<String>()
        val catalogue=MobilePublicCatalogue(MobilePublicTransport{url,body->
            assertNull(body)
            requests++
            if("krcs.kugou.com" in url) {
                assertTrue("/search?" in url && "hash=$hash" in url)
                assertFalse("client=" in url)
                """{"status":200,"candidates":[{"id":"12345","accesskey":"fixture-only"}]}"""
            } else {
                assertTrue("lyrics.kugou.com/download" in url && "id=12345" in url && "accesskey=fixture-only" in url)
                downloadFmts.add(url.substringAfter("fmt=").substringBefore('&'))
                val b64=java.util.Base64.getEncoder().encodeToString("[00:00.40]Synthetic Kugou LRC".toByteArray())
                """{"status":200,"content":"$b64"}"""
            }
        })
        val track=Track("kg_99","山海","合成乐团",source=MusicSource.KG,songmid="99",hash=hash,durationMs=73000)
        assertEquals("Synthetic Kugou LRC",catalogue.fetchLyrics(track).lines.single().text)
        assertEquals(listOf("krc","lrc"),downloadFmts)
        assertEquals(3,requests)
    }

    @Test fun triesQqSearchWhenNetEaseDoesNotResolveTranslatorLyrics()=runBlocking {
        val b64=java.util.Base64.getEncoder().encodeToString("[00:00.50]QQ fallback lyric".toByteArray())
        val catalogue=MobilePublicCatalogue(MobilePublicTransport{url,body->
            assertNull(body)
            when {
                "/api/search/get?" in url -> """{"code":200,"result":{"songs":[]}}"""
                "/soso/fcgi-bin/client_search_cp" in url ->
                    """{"code":0,"data":{"song":{"list":[{"songmid":"QQ1","songname":"纸飞机",
                        "singer":[{"name":"轻雪合成"}],"interval":72}]}}}"""
                "fcg_query_lyric_new.fcg" in url -> {
                    val mid=url.substringAfter("songmid=").substringBefore('&')
                    if(mid=="Alpha") """{"code":0,"lyric":""}"""
                    else {
                        assertEquals("QQ1",mid)
                        """{"code":0,"lyric":"$b64"}"""
                    }
                }
                else -> error("Unexpected endpoint $url")
            }
        })
        val original=Track("tx_Alpha","纸飞机","轻雪合成",source=MusicSource.TX,songmid="Alpha",durationMs=72000)
        assertEquals("QQ fallback lyric",catalogue.fetchLyrics(original).lines.single().text)
    }

    @Test fun givesOriginalAndActuallyResolvedTracksPriorityAndNeverSearchesPrivateFiles()=runBlocking {
        val checked=mutableListOf<String>()
        val catalogue=MobilePublicCatalogue(MobilePublicTransport{url,_->
            require("/api/song/lyric?" in url){ "Direct or resolved track must be used first" }
            val id=url.substringAfter("id=").substringBefore('&')
            checked+=id
            if(id=="2001") """{"code":200,"lrc":{"lyric":""}}"""
            else """{"code":200,"lrc":{"lyric":"[00:00.10]Resolved original"}}"""
        })
        val original=Track("wy_2001","等风来","轻雪合成",source=MusicSource.WY,songmid="2001",durationMs=72000)
        val resolved=original.copy(id="wy_2002",songmid="2002")
        val lyrics=catalogue.fetchLyrics(original.copy(alternates=listOf(original,resolved)),resolved)
        assertEquals("Resolved original",lyrics.lines.single().text)
        assertEquals(listOf("2001","2002"),checked)
        assertTrue(catalogue.fetchLyrics(original.copy(source=MusicSource.HTTPS)).isEmpty)
        assertEquals(listOf("2001","2002"),checked)
    }
}
