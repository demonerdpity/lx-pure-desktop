package com.lxpure.desktop

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlin.test.*

class DesktopCatalogueSearchTest {
    @Test fun matchesArtistOrAlbumAndOnlyCombinesSamePerformance() {
        val main=Track("wy_a","银色旅程","轻雪乐团","冬天",source=MusicSource.WY,durationMs=208_000)
        val alternate=main.copy(id="tx_a",source=MusicSource.TX)
        val different=main.copy(id="tx_b",artist="海港乐队",source=MusicSource.TX)
        val remix=main.copy(id="kg_m",title="银色旅程 (Remix)",source=MusicSource.KG)
        val tracks=listOf(alternate,remix,different,main)
        val found=DesktopCatalogueSearch.query("银色旅程",null,tracks.asSequence())
        assertEquals(3,found.size)
        assertEquals(listOf("tx_a"),found.first { it.id=="wy_a" }.alternates.map(Track::id))
        assertEquals(listOf("tx_a","tx_b"),DesktopCatalogueSearch.query("冬天",MusicSource.TX,tracks.asSequence()).map(Track::id))
        assertEquals(listOf("wy_a","kg_m"),DesktopCatalogueSearch.query("银色 轻雪",null,tracks.asSequence()).map(Track::id))
        assertTrue(DesktopCatalogueSearch.query("完全没有的样例",null,tracks.asSequence()).isEmpty())
    }
}
