package com.lxpure.music.core.musicsdk

import com.lxpure.music.domain.model.MusicSource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class MobileCatalogueAvailabilityTest {
    @Test fun keepsOriginalNetEaseRowsWhileTheOtherProviderFailsOnce()=runBlocking {
        val counts=ConcurrentHashMap<String,AtomicInteger>()
        val catalogue=MobilePublicCatalogue(MobilePublicTransport {url,_->
            val host=java.net.URI(url).host
            counts.computeIfAbsent(host){AtomicInteger()}.incrementAndGet()
            when(host) {
                "music.163.com" -> """{"code":200,"result":{"songs":[{"id":913,"name":"合成音乐","duration":130000,
                    "artists":[{"name":"合成作者"}],"album":{"name":"合成专辑"}}]}}"""
                "c.y.qq.com" -> throw PublicCatalogueRefused(403)
                "search.kuwo.cn" -> """{"abslist":[]}"""
                "songsearch.kugou.com" -> """{"error_code":0,"data":{"lists":[]}}"""
                else -> error("Unexpected test endpoint.")
            }
        })
        val found=catalogue.searchWithAvailability("合成音乐")
        assertEquals(listOf("wy_913"),found.tracks.map{it.id})
        assertEquals(listOf(MusicSource.TX),found.unavailable)
        assertEquals(1,counts.getValue("music.163.com").get())
        assertEquals(1,counts.getValue("c.y.qq.com").get())
        assertEquals(1,counts.getValue("search.kuwo.cn").get())
        assertEquals(1,counts.getValue("songsearch.kugou.com").get())
    }

    @Test fun distinguishesNormalEmptySearchFromUnavailableProviders()=runBlocking {
        val noMatches=MobilePublicCatalogue(MobilePublicTransport {url,_->
            if(java.net.URI(url).host=="music.163.com")"""{"code":200,"result":{"songs":[]}}"""
            else """{"code":0,"data":{"song":{"list":[]}}}"""
        }).searchWithAvailability("合成暂无")
        assertTrue(noMatches.tracks.isEmpty() && noMatches.unavailable.isEmpty())
        val unavailable=MobilePublicCatalogue(MobilePublicTransport {_,_->null}).searchWithAvailability("合成暂无")
        assertTrue(unavailable.tracks.isEmpty())
        assertEquals(setOf(MusicSource.WY,MusicSource.TX,MusicSource.KW,MusicSource.KG),unavailable.unavailable.toSet())
    }
}
