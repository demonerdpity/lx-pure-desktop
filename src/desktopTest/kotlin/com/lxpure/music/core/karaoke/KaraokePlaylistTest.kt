package com.lxpure.music.core.karaoke

import com.lxpure.music.domain.model.Track
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class KaraokePlaylistTest {
    @Test
    fun playlistStorePersistsUpsertsTombstonesAndMergesByUpdatedAt() {
        val dir = Files.createTempDirectory("karaoke-playlist-store")
        try {
            val store = KaraokeLocalStore(dir)
            assertTrue(store.listPlaylist().isEmpty())
            val first = KaraokePlaylistItem("songA", "songA_268", "晴天", "周杰伦", album = "叶惠美", addedAt = 100L, updatedAt = 100L)
            val second = KaraokePlaylistItem("songB", "songB_200", "七里香", "周杰伦", addedAt = 200L, updatedAt = 200L)
            store.addToPlaylist(first)
            store.addToPlaylist(second)
            assertEquals(listOf("songB", "songA"), KaraokeLocalStore(dir).listPlaylist().map { it.songKey })

            store.addToPlaylist(first.copy(title = "晴天(live)", updatedAt = 300L))
            assertEquals("晴天(live)", store.listPlaylist().first { it.songKey == "songA" }.title)

            val sameTime = KaraokePlaylistItem("songD", "songD_100", "夜曲", "周杰伦", addedAt = 400L, updatedAt = 500L)
            store.addToPlaylist(sameTime)
            val merged = store.mergeRemotePlaylist(
                listOf(
                    second.copy(title = "旧远端", updatedAt = 150L),
                    first.copy(title = "远端晴天", updatedAt = 400L, stemReady = true),
                    sameTime.copy(stemReady = true),
                    KaraokePlaylistItem("songC", "songC_100", "稻香", "周杰伦", addedAt = 50L, updatedAt = 50L, stemReady = true),
                )
            )
            assertEquals(listOf("songD", "songB", "songA", "songC"), merged.map { it.songKey })
            assertEquals("远端晴天", merged.first { it.songKey == "songA" }.title)
            assertTrue(merged.first { it.songKey == "songA" }.stemReady)
            assertTrue(merged.first { it.songKey == "songD" }.stemReady)
            assertEquals("七里香", merged.first { it.songKey == "songB" }.title)
            assertTrue(merged.first { it.songKey == "songC" }.stemReady)
            assertEquals(merged.map { it.songKey }, KaraokeLocalStore(dir).listPlaylist().map { it.songKey })

            store.removeFromPlaylist("songB")
            assertFalse(store.listPlaylist().any { it.songKey == "songB" })
            // A stale remote resurrect attempt loses against the local tombstone.
            val afterStale = store.mergeRemotePlaylist(listOf(second.copy(title = "不应复活", updatedAt = 250L)))
            assertFalse(afterStale.any { it.songKey == "songB" })
            // A newer remote tombstone removes the local row.
            val afterTombstone = store.mergeRemotePlaylist(listOf(first.copy(deleted = true, updatedAt = 9_999L)))
            assertFalse(afterTombstone.any { it.songKey == "songA" })
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun serverClientPlaylistEndpointsUseAuthAndJson() = runBlocking {
        val requests = CopyOnWriteArrayList<Triple<String, String, String>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                val body = exchange.requestBody.readBytes().decodeToString()
                requests.add(Triple(exchange.requestMethod, exchange.requestURI.toString(), body))
                val unauthorized = exchange.requestHeaders.getFirst("Authorization") != "Bearer token-1"
                val reply = when {
                    unauthorized -> 401 to """{"error":"unauthorized"}"""
                    exchange.requestMethod == "GET" && exchange.requestURI.path == "/api/v1/playlist" -> 200 to
                        """{"items":[{"song_key":"s1","stem_key":"s1_268","title":"晴天","artist":"周杰伦","duration_ms":268000,"deleted":0,"stem_ready":1}]}"""
                    exchange.requestMethod == "POST" && exchange.requestURI.path == "/api/v1/playlist" -> 200 to """{"ok":true}"""
                    exchange.requestMethod == "DELETE" && exchange.requestURI.path == "/api/v1/playlist/s1" -> 200 to """{"ok":true}"""
                    else -> 404 to """{"error":"not found"}"""
                }
                val bytes = reply.second.toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                exchange.sendResponseHeaders(reply.first, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } finally {
                exchange.close()
            }
        }
        server.start()
        try {
            val port = server.address.port
            val client = KaraokeServerClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
            val config = KaraokeServerConfig("http://127.0.0.1:$port", "token-1")
            val items = client.pullPlaylist(config, 123L).getOrThrow()
            assertEquals(1, items.size)
            val item = items.single()
            assertEquals("s1", item.songKey)
            assertEquals("s1_268", item.stemKey)
            assertEquals(268_000L, item.durationMs)
            assertTrue(item.stemReady)
            assertFalse(item.deleted)

            client.pushPlaylistItem(config, item).getOrThrow()
            client.deletePlaylistItem(config, "s1").getOrThrow()

            assertEquals(3, requests.size)
            assertEquals("GET /api/v1/playlist?since=123", requests[0].first + " " + requests[0].second)
            assertEquals("POST /api/v1/playlist", requests[1].first + " " + requests[1].second)
            assertTrue(requests[1].third.contains("\"song_key\":\"s1\""), requests[1].third)
            assertTrue(requests[1].third.contains("\"stem_ready\":true"), requests[1].third)
            assertEquals("DELETE /api/v1/playlist/s1", requests[2].first + " " + requests[2].second)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun serverClientRejectsUnauthorizedPlaylistRequest() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val bytes = """{"error":"unauthorized"}""".toByteArray()
            exchange.sendResponseHeaders(401, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
            exchange.close()
        }
        server.start()
        try {
            val client = KaraokeServerClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
            val result = client.pullPlaylist(KaraokeServerConfig("http://127.0.0.1:${server.address.port}", "bad"))
            assertTrue(result.isFailure)
            val failure = result.getOrNull()
            assertEquals(null, failure)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun prepManagerQueuesPlaylistOnlineCacheHitAndDecodesTrack() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-playlist-manager")
        val store = KaraokeLocalStore(dir)
        store.saveConfig(KaraokeServerConfig(useLocalAiCompute = true))
        val manager = KaraokePrepManager(store)
        try {
            val track = Track(id = "t1", title = "晴天", artist = "周杰伦", album = "叶惠美", durationMs = 268_000L, coverUrl = "https://img.example/1.jpg")
            val songKey = karaokeSongKey(track.title, track.artist)
            val stemKey = karaokeStemKey(songKey, track.durationMs)
            val cacheDir = store.stemsCacheDir(stemKey)
            Files.createDirectories(cacheDir)
            Files.writeString(cacheDir.resolve("acc.pcm"), "acc")
            Files.writeString(cacheDir.resolve("voc.pcm"), "voc")
            Files.writeString(
                cacheDir.resolve("pitch.json"),
                """{"version":1,"sample_rate":44100,"hop_ms":20,"bars":[{"start_ms":0,"end_ms":1000,"midi":69.0}]}"""
            )
            Files.writeString(cacheDir.resolve("source.txt"), "cloud_ai")

            manager.addToKaraokePlaylist(track) { null }
            assertEquals(listOf(songKey), manager.playlistItems.value.map { it.songKey })
            withTimeout(5_000L) {
                while (manager.queueStatuses.value[stemKey]?.status != KaraokeQueueItemStatus.READY_LOCAL) {
                    delay(20L)
                }
            }
            val ready = manager.activeJob.value
            assertNotNull(ready)
            assertTrue(ready.isReady)
            assertEquals(KaraokeStemOrigin.CACHE, ready.origin)
            assertEquals(stemKey, ready.stemKey)
            assertNotNull(ready.accPcm)
            assertEquals(1, ready.pitchTrack?.bars?.size)

            val item = manager.playlistItems.value.single()
            val decoded = manager.decodeTrack(item)
            assertEquals(track.id, decoded.id)
            assertEquals(track.title, decoded.title)
            assertEquals("叶惠美", decoded.album)
            assertEquals(268_000L, decoded.durationMs)

            val fallback = manager.decodeTrack(item.copy(trackJson = "{}", title = "回退标题", coverUrl = "https://img.example/2.jpg"))
            assertEquals("回退标题", fallback.title)
            assertEquals("周杰伦", fallback.artist)
            assertEquals("https://img.example/2.jpg", fallback.coverUrl)

            manager.removeFromKaraokePlaylist(songKey)
            assertTrue(manager.playlistItems.value.isEmpty())
            assertFalse(manager.queueStatuses.value.containsKey(stemKey))
            assertTrue(KaraokeLocalStore(dir).listPlaylist().isEmpty())
        } finally {
            manager.close()
            deleteTree(dir)
        }
    }

    @Test
    fun prepManagerLoadsAndSyncsCachedPlaylistItems() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-playlist-load")
        val store = KaraokeLocalStore(dir)
        store.saveConfig(KaraokeServerConfig(useLocalAiCompute = true))
        val track = Track(id = "t2", title = "七里香", artist = "周杰伦", durationMs = 200_000L)
        val songKey = karaokeSongKey(track.title, track.artist)
        val stemKey = karaokeStemKey(songKey, track.durationMs)
        val now = 1_000L
        store.addToPlaylist(
            KaraokePlaylistItem(
                songKey = songKey,
                stemKey = stemKey,
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                addedAt = now,
                updatedAt = now,
            )
        )
        val cacheDir = store.stemsCacheDir(stemKey)
        Files.writeString(cacheDir.resolve("acc.pcm"), "acc")
        Files.writeString(cacheDir.resolve("voc.pcm"), "voc")
        Files.writeString(cacheDir.resolve("pitch.json"), """{"version":1,"bars":[]}""")
        Files.writeString(cacheDir.resolve("source.txt"), "cloud_ai")

        val manager = KaraokePrepManager(store)
        try {
            manager.loadAndSyncPlaylist { null }
            withTimeout(5_000L) {
                while (manager.playlistItems.value.isEmpty() ||
                    manager.queueStatuses.value[stemKey]?.status != KaraokeQueueItemStatus.READY_LOCAL
                ) {
                    delay(20L)
                }
            }
            assertEquals(listOf(songKey), manager.playlistItems.value.map { it.songKey })
            assertEquals(KaraokeQueueItemStatus.READY_LOCAL, manager.queueStatuses.value[stemKey]?.status)
        } finally {
            manager.close()
            deleteTree(dir)
        }
    }

    @Test
    fun purgeNonAiStemCachesDeletesMissingAndNonAiSourcesOnly() {
        val dir = Files.createTempDirectory("karaoke-purge-cache")
        try {
            val store = KaraokeLocalStore(dir)
            val missing = store.stemsCacheDir("missing_1")
            Files.writeString(missing.resolve("acc.pcm"), "x")
            val local = store.stemsCacheDir("local_1")
            Files.writeString(local.resolve("acc.pcm"), "x")
            Files.writeString(local.resolve("source.txt"), "local")
            val offline = store.stemsCacheDir("offline_1")
            Files.writeString(offline.resolve("source.txt"), "offline")
            val cloud = store.stemsCacheDir("cloud_1")
            Files.writeString(cloud.resolve("acc.pcm"), "x")
            Files.writeString(cloud.resolve("source.txt"), "cloud_ai")
            val localAi = store.stemsCacheDir("localai_1")
            Files.writeString(localAi.resolve("source.txt"), " local_ai\n")

            assertEquals(3, store.purgeNonAiStemCaches())
            assertFalse(Files.exists(missing))
            assertFalse(Files.exists(local))
            assertFalse(Files.exists(offline))
            assertTrue(Files.exists(cloud.resolve("acc.pcm")))
            assertTrue(Files.exists(localAi.resolve("source.txt")))

            val stale = store.stemsCacheDir("stale_1")
            Files.writeString(stale.resolve("acc.pcm"), "x")
            store.saveConfig(KaraokeServerConfig(useLocalAiCompute = true))
            assertFalse(Files.exists(stale))
            assertTrue(Files.exists(cloud.resolve("acc.pcm")))
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun unconfiguredConfigDoesNotEnqueueOrWriteMidSideCache() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-unconfigured-gate")
        val store = KaraokeLocalStore(dir)
        store.saveConfig(KaraokeServerConfig(useLocalAiCompute = false, cloudAiExplicit = true))
        val manager = KaraokePrepManager(store)
        try {
            val track = Track(id = "t3", title = "夜曲", artist = "周杰伦", durationMs = 226_000L)
            val songKey = karaokeSongKey(track.title, track.artist)
            val stemKey = karaokeStemKey(songKey, track.durationMs)
            store.addToPlaylist(
                KaraokePlaylistItem(
                    songKey = songKey,
                    stemKey = stemKey,
                    title = track.title,
                    artist = track.artist,
                    durationMs = track.durationMs,
                    addedAt = 1L,
                    updatedAt = 1L,
                )
            )
            var audioCalls = 0
            manager.loadAndSyncPlaylist {
                audioCalls++
                null
            }
            manager.addToKaraokePlaylist(track) {
                audioCalls++
                null
            }
            delay(300L)
            assertEquals(0, audioCalls)
            assertTrue(manager.queueStatuses.value.isEmpty())
            assertFalse(Files.exists(dir.resolve("stems-cache")))
        } finally {
            manager.close()
            deleteTree(dir)
        }
    }

    @Test
    fun legacyFalseIsMigratedToLocalWhileExplicitCloudChoiceIsPreserved() {
        val dir = Files.createTempDirectory("karaoke-config-migration")
        try {
            Files.writeString(
                dir.resolve("karaoke-config.json"),
                """{"serverUrl":"http://127.0.0.1:9","apiToken":"secret","useLocalAiCompute":false}""",
            )
            val migrated = KaraokeLocalStore(dir).loadConfig()
            assertTrue(migrated.useLocalAiCompute)
            assertFalse(migrated.cloudAiExplicit)
            assertTrue(migrated.isKaraokeReady)

            val explicit = KaraokeServerConfig(
                serverUrl = "http://127.0.0.1:9",
                apiToken = "secret",
                useLocalAiCompute = false,
                cloudAiExplicit = true,
            )
            KaraokeLocalStore(dir).saveConfig(explicit)
            val reloaded = KaraokeLocalStore(dir).loadConfig()
            assertFalse(reloaded.useLocalAiCompute)
            assertTrue(reloaded.cloudAiExplicit)
            assertTrue(reloaded.isKaraokeReady)
        } finally {
            deleteTree(dir)
        }
    }

    @Test
    fun defaultUnconfiguredDesktopUsesLocalAiForImmediateAndQueuedPrep() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-default-local")
        val store = KaraokeLocalStore(dir)
        createFakeLocalModel(store)
        val manager = KaraokePrepManager(store)
        try {
            val track = Track(id = "t4", title = "稻香", artist = "周杰伦", durationMs = 223_000L)
            val songKey = karaokeSongKey(track.title, track.artist)
            val stemKey = karaokeStemKey(songKey, track.durationMs)
            manager.startOrReuse(track) { null }
            withTimeout(5_000L) {
                while (manager.activeJob.value?.error == null) delay(20L)
            }
            val error = manager.activeJob.value?.error.orEmpty()
            assertTrue(error.contains("本机 AI 伴奏准备失败"), "error=$error")

            manager.addToKaraokePlaylist(track) { null }
            withTimeout(5_000L) {
                while (manager.queueStatuses.value[stemKey]?.status != KaraokeQueueItemStatus.FAILED) {
                    delay(20L)
                }
            }
            val detail = manager.queueStatuses.value[stemKey]?.detail.orEmpty()
            assertTrue(detail.contains("本机 AI 伴奏准备失败"), "detail=$detail")
        } finally {
            manager.close()
            deleteTree(dir)
        }
    }

    @Test
    fun localFailureDoesNotUploadToCloudOrSilentlyFallback() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-local-no-fallback")
        val store = KaraokeLocalStore(dir)
        createFakeLocalModel(store)
        val requests = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                requests.add("${exchange.requestMethod} ${exchange.requestURI.path}")
                exchange.sendResponseHeaders(404, -1)
            } finally {
                exchange.close()
            }
        }
        server.start()
        val manager = KaraokePrepManager(
            store,
            KaraokeServerClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()),
        )
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            // Cloud is configured, but desktop still defaults to local AI.
            store.saveConfig(KaraokeServerConfig(baseUrl, "token-1"))
            val immediate = Track(id = "t5", title = "晴天", artist = "周杰伦", durationMs = 268_000L)
            manager.startOrReuse(immediate, forceRegenerate = true) { null }
            withTimeout(5_000L) {
                while (manager.activeJob.value?.error == null) delay(20L)
            }
            val immediateError = manager.activeJob.value?.error.orEmpty()
            assertTrue(immediateError.contains("本机 AI 伴奏准备失败"), "error=$immediateError")
            assertTrue(requests.isEmpty(), "force local regenerate must not call cloud: $requests")

            val queued = Track(id = "t6", title = "七里香", artist = "周杰伦", durationMs = 200_000L)
            val songKey = karaokeSongKey(queued.title, queued.artist)
            val stemKey = karaokeStemKey(songKey, queued.durationMs)
            manager.addToKaraokePlaylist(queued) { null }
            withTimeout(5_000L) {
                while (manager.queueStatuses.value[stemKey]?.status != KaraokeQueueItemStatus.FAILED) {
                    delay(20L)
                }
            }
            val queuedDetail = manager.queueStatuses.value[stemKey]?.detail.orEmpty()
            assertTrue(queuedDetail.contains("本机 AI 伴奏准备失败"), "detail=$queuedDetail")
            assertTrue(requests.none { it.contains("/stems/prepare") }, "must not upload audio: $requests")
        } finally {
            manager.close()
            server.stop(0)
            deleteTree(dir)
        }
    }

    @Test
    fun explicitCloudChoiceRoutesToCloudWhenConfigured() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-explicit-cloud")
        val store = KaraokeLocalStore(dir)
        createFakeLocalModel(store)
        val requests = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            try {
                requests.add("${exchange.requestMethod} ${exchange.requestURI.path}")
                exchange.sendResponseHeaders(404, -1)
            } finally {
                exchange.close()
            }
        }
        server.start()
        val manager = KaraokePrepManager(
            store,
            KaraokeServerClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()),
        )
        try {
            store.saveConfig(
                KaraokeServerConfig(
                    serverUrl = "http://127.0.0.1:${server.address.port}",
                    apiToken = "token-1",
                    useLocalAiCompute = false,
                    cloudAiExplicit = true,
                )
            )
            val track = Track(id = "t7", title = "夜曲", artist = "周杰伦", durationMs = 226_000L)
            manager.startOrReuse(track) { null }
            withTimeout(5_000L) {
                while (manager.activeJob.value?.error == null) delay(20L)
            }
            val error = manager.activeJob.value?.error.orEmpty()
            assertTrue(error.contains("云端 AI 伴奏准备失败"), "error=$error")
            assertTrue(requests.any { it.endsWith("/api/v1/stems/check") }, "requests=$requests")
        } finally {
            manager.close()
            server.stop(0)
            deleteTree(dir)
        }
    }

    @Test
    fun defaultLocalBatchLoadQueuesLocalAiWithoutCloudConfig() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-batch-local")
        val store = KaraokeLocalStore(dir)
        createFakeLocalModel(store)
        val track = Track(id = "t9", title = "告白气球", artist = "周杰伦", durationMs = 215_000L)
        val songKey = karaokeSongKey(track.title, track.artist)
        val stemKey = karaokeStemKey(songKey, track.durationMs)
        store.addToPlaylist(
            KaraokePlaylistItem(
                songKey = songKey,
                stemKey = stemKey,
                title = track.title,
                artist = track.artist,
                durationMs = track.durationMs,
                addedAt = 1L,
                updatedAt = 1L,
            )
        )
        val manager = KaraokePrepManager(store)
        try {
            var audioCalls = 0
            manager.loadAndSyncPlaylist {
                audioCalls++
                null
            }
            withTimeout(5_000L) {
                while (manager.queueStatuses.value[stemKey]?.status != KaraokeQueueItemStatus.FAILED) {
                    delay(20L)
                }
            }
            assertEquals(1, audioCalls)
            val detail = manager.queueStatuses.value[stemKey]?.detail.orEmpty()
            assertTrue(detail.contains("本机 AI 伴奏准备失败"), "detail=$detail")
        } finally {
            manager.close()
            deleteTree(dir)
        }
    }

    @Test
    fun cancelForegroundPrepThenRetryRestartsLocalTask() = runBlocking {
        val dir = Files.createTempDirectory("karaoke-cancel-retry")
        val store = KaraokeLocalStore(dir)
        createFakeLocalModel(store)
        val manager = KaraokePrepManager(store)
        try {
            val track = Track(id = "t8", title = "搁浅", artist = "周杰伦", durationMs = 240_000L)
            manager.startOrReuse(track) {
                kotlinx.coroutines.awaitCancellation()
            }
            withTimeout(5_000L) {
                while (manager.activeJob.value?.step != "读取并解码本曲音频…") delay(20L)
            }
            manager.cancel()
            assertTrue(manager.activeJob.value == null)

            manager.startOrReuse(track) { null }
            withTimeout(5_000L) {
                while (manager.activeJob.value?.error == null) delay(20L)
            }
            val error = manager.activeJob.value?.error.orEmpty()
            assertTrue(error.contains("本机 AI 伴奏准备失败"), "error=$error")
        } finally {
            manager.close()
            deleteTree(dir)
        }
    }
}

private fun createFakeLocalModel(store: KaraokeLocalStore) {
    val model = store.localAiModelPath()
    Files.createDirectories(model.parent)
    java.io.RandomAccessFile(model.toFile(), "rw").use { it.setLength(51L * 1024L * 1024L) }
}

private fun deleteTree(path: Path) {
    if (!Files.exists(path)) return
    Files.walk(path).use { stream ->
        stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}
