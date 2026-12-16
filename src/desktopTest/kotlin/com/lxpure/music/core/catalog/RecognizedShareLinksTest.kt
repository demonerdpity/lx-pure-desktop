package com.lxpure.music.core.catalog

import com.lxpure.music.domain.model.MusicSource
import kotlin.test.*

class RecognizedShareLinksTest {
    @Test fun copiesOfOfficialSharesAreNormalizedWithoutRequestingTheirUrls() {
        val qq=assertNotNull(recognizePlaylistShare("《合成榜单》 https://y.qq.com/n/ryqq/playlist/14735?source=copy"))
        assertEquals(14735L,qq.qqId)
        assertEquals("https://i2.y.qq.com/a/playlist/14735",qq.page)
        val wy=assertNotNull(recognizePlaylistShare("分享歌单 https://music.163.com/#/playlist?id=224456&userid=888。"))
        assertEquals(MusicSource.WY,wy.site)
        assertEquals("https://music.163.com/#/playlist?id=224456",wy.page)
        val kw=assertNotNull(recognizePlaylistShare("https://www.kuwo.cn/playlist_detail/556677?source=test"))
        assertEquals(MusicSource.KW,kw.site)
        assertEquals("https://www.kuwo.cn/playlist_detail/556677",kw.page)
    }

    @Test fun malformedSpoofedShortAndAmbiguousLinksAreNeverAccepted() {
        listOf("https://music.163.com.bad.example/playlist?id=123",
            "https://music.163.com@bad.example/playlist?id=123","http://music.163.com/playlist?id=123",
            "https://music.163.com:444/playlist?id=123","https://music.163.com/playlist?id=123&id=456",
            "https://163cn.tv/ABC","https://www.kuwo.cn/imposter/playlist_detail/123","file:///playlist.m3u",
            "https://music.163.com/playlist?id=123 https://www.kuwo.cn/playlist_detail/999").forEach {
            assertNull(recognizePlaylistShare(it),it)
        }
        assertTrue(officialDiscoverPages.all {it.page.startsWith("https://")})
        assertEquals("https://qishui.douyin.com/",officialDiscoverPages.single {it.site==MusicSource.SODA}.page)
    }
}
