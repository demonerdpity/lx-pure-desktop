package com.lxpure.desktop

import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.domain.model.MusicSource
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.*

class DesktopNetworkPlaylistTest {
    private val base=URI("https://media.example.com/public/chinese.m3u8")
    private val playlist="""
        #EXTM3U
        #EXTINF:8, 合成作者 - 合成真流
        studio.flac
        studio.flac
        https://unexpected.example.net/track.flac
        https://127.0.0.1/loopback.flac
        http://media.example.com/public/other.mp3
        https://media.example.com/public/guarded.flac?token=example
        #EXTINF:12,合成作者 - 下一首
        next.mp3
    """.trimIndent()

    @Test fun boundedM3uKeepsOnlySafeOnOriginAudioAndNeverTreatsHlsAsTrackList() {
        val parsed=parseNetworkPlaylist(base,playlist)
        assertEquals(5,parsed.skipped)
        val (one,two)=parsed.playlist.rows
        assertEquals("https://media.example.com/public/studio.flac",one.address)
        assertEquals("合成真流",one.title)
        assertEquals("合成作者",one.artist)
        assertEquals(8000L,one.durationMs)
        assertEquals("下一首",two.title)
        assertFailsWith<IllegalArgumentException>{parseNetworkPlaylist(base,"#EXTM3U\n#EXT-X-KEY:METHOD=AES-128\none.mp3")}
        assertFailsWith<IllegalArgumentException>{parseNetworkPlaylist(base,"<html>\none.mp3")}
        assertFailsWith<IllegalArgumentException>{parseNetworkPlaylist(base,"a".repeat(MAX_NETWORK_PLAYLIST_BYTES+1))}
        listOf("https://127.0.0.1/a.m3u","https://user@media.example.com/a.m3u","file:///home/track.mp3",
            "https://media.example.com:8080/a.mp3","https://media.example.com/a.m3u?token=demo")
            .forEach {assertNull(networkAddress(it))}
    }

    @Test fun directAudioLinkDoesNotDownloadDuringPreviewAndLyricUsesSameHost()=runBlocking {
        val selected=previewNetworkPlaylist("https://media.example.com/a%20space.flac"){error("No metadata request for plain audio")}
        val track=selected.playlist.rows.single()
        assertEquals("a space",track.title)
        val tried=mutableListOf<String>()
        assertEquals(2,previewNetworkPlaylist(base.toString()){url->tried+=url;playlist}.playlist.rows.size)
        assertEquals(listOf(base.toString()),tried)
        assertEquals("https://media.example.com/a%20space.lrc",lyricSidecarFor(URI(track.address)).toString())
        assertEquals("https://media.example.com/a%20space.tr.lrc",lyricSidecarFor(URI(track.address),true).toString())
        assertNull(toLxTrack(track.asTrack("fixture")))
        assertNull(DesktopOnlineLyrics.signature(track.asTrack("fixture").copy(artist="fixture",durationMs=8000L)))
    }

    @Test fun importedPlaylistPersistsSearchesAndPlaysWithOptInLyricsWithoutExportingUrls()=runBlocking {
        val temp=Files.createTempDirectory("lx-network-playlist")
        try {
            val store=DesktopPlaybackStore(temp.resolve("profile"))
            val source=Path.of("build/native/24-bit-fixture.flac")
            val audio=CopyOnWriteArrayList<URI>()
            val words=CopyOnWriteArrayList<URI>()
            val proposed=parseNetworkPlaylist(base,playlist)
            DesktopSession(silent=true,store=store,networkRange={null},networkStage={target->
                audio.add(target)
                Files.copy(source,temp.resolve("playing-local-proof.audio"),StandardCopyOption.REPLACE_EXISTING)
            },networkLyrics={target->
                words.add(target)
                if(target.path.endsWith(".tr.lrc"))"[00:00.20]车载翻译" else "[00:00.20]网络歌词"
            },deleteStaged={Files.deleteIfExists(it)}).use {session->
                assertTrue(session.saveNetworkPlaylist(proposed,lyrics=true))
                assertFalse(session.saveNetworkPlaylist(proposed,lyrics=false))
                assertTrue(audio.isEmpty())
                assertTrue(words.isEmpty())
                val fromDisk=store.load().networkPlaylists.single()
                val result=DesktopCatalogueSearch.query("合成真流",MusicSource.HTTPS,fromDisk.tracks().asSequence())
                assertEquals(1,result.size)
                assertNull(toLxTrack(result.single()))
                session.playRows(result,0).join()
                withTimeout(5500){while(session.progress.value.positionMs<250 || session.state.value.lyrics.lines.isEmpty())delay(35)}
                assertTrue(session.state.value.isPlaying,session.notice.value)
                assertEquals("网络歌单",session.state.value.activeProviderName)
                assertEquals("网络歌词",session.state.value.lyrics.lines.single().text)
                assertEquals(listOf(URI("https://media.example.com/public/studio.flac")),audio.toList())
                assertEquals(listOf("studio.lrc","studio.tr.lrc"),words.map{it.path.substringAfterLast('/')})
                session.seek(1430).join()
                withTimeout(3000){while(session.progress.value.positionMs<1400)delay(25)}
                session.toggle().join()
                assertFalse(session.state.value.isPlaying)
                assertTrue(session.removeNetworkPlaylist(proposed.playlist.id))
                assertTrue(store.load().networkPlaylists.isEmpty())
            }
        } finally {temp.toFile().deleteRecursively()}
    }
}
