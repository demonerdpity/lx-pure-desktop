package com.lxpure.music.core.catalog

import com.lxpure.music.domain.model.MusicSource
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class MobileShareResolverTest {
    @Test fun followsObservedMobileShareFormatsThenDropsRedirectTrackingWithoutASecondRequest()=runBlocking {
        val requests=mutableListOf<String>()
        val resolver=MobileShareResolver{url->
            requests+=url.toString()
            if(url.host=="163cn.tv")ShareRedirect(302,"https://y.music.163.com/m/playlist?app_version=10&id=12345&userid=7")
            else ShareRedirect(302,"https://i2.y.qq.com/n3/other/pages/details/playlist.html?hosteuin=ignored&id=23456&platform=11")
        }
        val wy=assertNotNull(resolver.resolve("分享歌单： http://163cn.tv/Fake123?tracker=nope"))
        val qq=assertNotNull(resolver.resolve("分享歌单： https://c6.y.qq.com/base/fcgi-bin/u?__=FakeYqq123&tracker=nope"))
        assertEquals(MusicSource.WY,wy.site)
        assertEquals("https://music.163.com/#/playlist?id=12345",wy.page)
        assertEquals(MusicSource.TX,qq.site)
        assertEquals("https://i2.y.qq.com/a/playlist/23456",qq.page)
        assertEquals(listOf("https://163cn.tv/Fake123","https://c6.y.qq.com/base/fcgi-bin/u?__=FakeYqq123"),requests)
    }

    @Test fun rejectsExternalRedirectDowngradeLoopAndAccessDenial()=runBlocking {
        var count=0
        var response=ShareRedirect(302,"https://not-first-party.example/playlist?id=12")
        val resolver=MobileShareResolver{count++;response}
        val link="https://163cn.tv/Fake123"
        assertNull(resolver.resolve(link))
        assertEquals(1,count)
        response=ShareRedirect(302,"http://y.music.163.com/m/playlist?id=123")
        assertNull(resolver.resolve(link))
        assertEquals(2,count)
        response=ShareRedirect(302,"/Fake123")
        assertNull(resolver.resolve(link))
        assertEquals(3,count)
        response=ShareRedirect(403,null)
        assertFailsWith<IllegalStateException>{resolver.resolve(link)}
        assertEquals(4,count)
    }

    @Test fun acceptsMobileNumericNetEaseDefaultWithoutNetworkAndRejectsAmbiguity()=runBlocking {
        val resolver=MobileShareResolver{error("Must not send a request")}
        assertEquals("3849",resolver.resolve("3849")?.remoteId)
        assertNull(resolver.resolve("https://163cn.tv/Fake123 https://y.qq.com/n/ryqq/playlist/33"))
        assertNull(resolver.resolve("https://c6.y.qq.com/base/fcgi-bin/u?__=Fake123&__=Fake456"))
    }
}
