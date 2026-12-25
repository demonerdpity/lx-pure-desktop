package com.lxpure.music.core.karaoke

import java.net.JarURLConnection
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Comparator
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val CREPE_MODEL_RESOURCE = "/models/crepe_small.onnx"
private const val CREPE_MODEL_MIN_BYTES = 1_000_000L

/** Persists karaoke server config, local record history, latency profiles and stem caches. */
class KaraokeLocalStore(private val rootDir: Path) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val configFile: Path get() = rootDir.resolve("karaoke-config.json")
    private val recordsFile: Path get() = rootDir.resolve("karaoke-records.json")
    private val latencyFile: Path get() = rootDir.resolve("karaoke-latency.json")
    private val playlistFile: Path get() = rootDir.resolve("karaoke-playlist.json")

    private inline fun <reified T> readJsonOrNull(file: Path): T? {
        if (!Files.isRegularFile(file)) return null
        return try {
            json.decodeFromString<T>(Files.readString(file))
        } catch (_: Exception) {
            null
        }
    }

    private fun writeJson(file: Path, content: String) {
        file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
        Files.writeString(
            file,
            content,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
    }

    fun loadConfig(): KaraokeServerConfig {
        val config = readJsonOrNull<KaraokeServerConfig>(configFile) ?: KaraokeServerConfig()
        // Older builds defaulted useLocalAiCompute to false; only an explicit cloud choice keeps cloud processing.
        return if (config.cloudAiExplicit) config else config.copy(useLocalAiCompute = true)
    }

    fun saveConfig(config: KaraokeServerConfig) {
        writeJson(configFile, json.encodeToString(config))
        if (config.isKaraokeReady) purgeNonAiStemCaches()
    }

    private fun loadRecordsInternal(): List<KaraokeRecord> =
        readJsonOrNull<List<KaraokeRecord>>(recordsFile).orEmpty()

    private fun writeRecords(records: List<KaraokeRecord>) {
        writeJson(recordsFile, json.encodeToString(records))
    }

    fun listRecords(songKey: String? = null): List<KaraokeRecord> =
        loadRecordsInternal()
            .filter { !it.deleted && (songKey == null || it.songKey == songKey) }
            .sortedByDescending { it.sungAt }

    fun saveRecord(record: KaraokeRecord) {
        val existing = loadRecordsInternal()
        val previous = existing.firstOrNull { it.recordId == record.recordId }
        val updated = existing.filterNot { it.recordId == record.recordId } + record
        writeRecords(updated)
        val oldAudio = previous?.localAudioPath
        if (!oldAudio.isNullOrBlank() && oldAudio != record.localAudioPath) {
            cleanupAudioIfUnreferenced(oldAudio, updated)
        }
    }

    fun deleteRecord(recordId: String) {
        val existing = loadRecordsInternal()
        val target = existing.firstOrNull { it.recordId == recordId } ?: return
        val tombstone = target.copy(
            deleted = true,
            updatedAt = maxOf(System.currentTimeMillis(), target.updatedAt + 1L),
            localAudioPath = null,
        )
        val updated = existing.map { if (it.recordId == recordId) tombstone else it }
        writeRecords(updated)
        cleanupAudioIfUnreferenced(target.localAudioPath, updated)
    }

    private fun cleanupAudioIfUnreferenced(path: String?, records: List<KaraokeRecord>) {
        if (path.isNullOrBlank()) return
        if (records.any { !it.deleted && it.localAudioPath == path }) return
        runCatching { Files.deleteIfExists(Path.of(path)) }
    }

    @Synchronized
    fun listPlaylist(): List<KaraokePlaylistItem> =
        loadPlaylistInternal()
            .filterNot { it.deleted }
            .sortedByDescending { it.addedAt }

    private fun loadPlaylistInternal(): List<KaraokePlaylistItem> =
        readJsonOrNull<List<KaraokePlaylistItem>>(playlistFile).orEmpty()

    private fun writePlaylist(items: List<KaraokePlaylistItem>) {
        writeJson(playlistFile, json.encodeToString(items))
    }

    @Synchronized
    fun addToPlaylist(item: KaraokePlaylistItem) {
        val now = System.currentTimeMillis()
        val normalized = item.copy(
            addedAt = if (item.addedAt <= 0L) now else item.addedAt,
            updatedAt = if (item.updatedAt <= 0L) now else item.updatedAt,
        )
        val updated = loadPlaylistInternal().filterNot { it.songKey == normalized.songKey } + normalized
        writePlaylist(updated)
    }

    @Synchronized
    fun removeFromPlaylist(songKey: String) {
        val existing = loadPlaylistInternal()
        val target = existing.firstOrNull { it.songKey == songKey } ?: return
        if (target.deleted) return
        val tombstone = target.copy(
            deleted = true,
            updatedAt = maxOf(System.currentTimeMillis(), target.updatedAt + 1L),
        )
        writePlaylist(existing.map { if (it.songKey == songKey) tombstone else it })
    }

    /** Merges server playlist rows by `updatedAt` (last write wins) and returns active items. */
    @Synchronized
    fun mergeRemotePlaylist(remoteItems: List<KaraokePlaylistItem>): List<KaraokePlaylistItem> {
        val merged = loadPlaylistInternal().associateBy { it.songKey }.toMutableMap()
        for (remote in remoteItems) {
            val local = merged[remote.songKey]
            merged[remote.songKey] = when {
                local == null -> remote
                remote.updatedAt > local.updatedAt -> remote
                remote.updatedAt == local.updatedAt && remote.stemReady && !local.stemReady ->
                    local.copy(stemReady = true)
                else -> local
            }
        }
        writePlaylist(merged.values.toList())
        return merged.values.filterNot { it.deleted }.sortedByDescending { it.addedAt }
    }

    private fun loadLatencyProfilesInternal(): List<LatencyProfile> =
        readJsonOrNull<List<LatencyProfile>>(latencyFile).orEmpty()

    fun listLatencyProfiles(): List<LatencyProfile> = loadLatencyProfilesInternal()

    fun getLatency(profileKey: String): LatencyProfile? =
        loadLatencyProfilesInternal().firstOrNull { it.profileKey == profileKey }

    fun saveLatency(profile: LatencyProfile) {
        val updated = loadLatencyProfilesInternal()
            .filterNot { it.profileKey == profile.profileKey } + profile
        writeJson(latencyFile, json.encodeToString(updated))
    }

    fun worksDir(): Path = ensureDir(rootDir.resolve("karaoke-works"))

    fun modelsDir(): Path = ensureDir(rootDir.resolve("models"))

    fun localAiModelPath(): Path = modelsDir().resolve("UVR-MDX-NET-Inst_Main.onnx")

    fun crepeModelPath(): Path = modelsDir().resolve("crepe_small.onnx")

    fun pymssAddonDir(): Path = rootDir.resolve("addons").resolve("pymss")

    fun pymssModelsDir(): Path = ensureDir(pymssAddonDir().resolve("models"))

    /** Copies the bundled CREPE Small model next to the separation model when missing or stale. */
    fun ensureBundledCrepeModel(): Path? {
        val target = crepeModelPath()
        val part = target.resolveSibling(target.fileName.toString() + ".part")
        return try {
            val resource = KaraokeLocalStore::class.java.getResource(CREPE_MODEL_RESOURCE) ?: return null
            val expectedSize = when (resource.protocol) {
                "file" -> Files.size(Path.of(resource.toURI()))
                else -> (resource.openConnection() as? JarURLConnection)?.jarEntry?.size ?: -1L
            }
            if (expectedSize < CREPE_MODEL_MIN_BYTES) return null
            if (Files.isRegularFile(target) && Files.size(target) == expectedSize) return target
            Files.createDirectories(target.parent)
            resource.openStream().use { input ->
                Files.newOutputStream(part).use { output -> input.copyTo(output) }
            }
            if (Files.size(part) != expectedSize) {
                Files.deleteIfExists(part)
                return null
            }
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING)
            }
            target
        } catch (_: Exception) {
            runCatching { Files.deleteIfExists(part) }
            null
        }
    }

    fun stemCachePath(stemKey: String): Path =
        rootDir.resolve("stems-cache").resolve(sanitizeKey(stemKey))

    fun stemsCacheDir(stemKey: String): Path = ensureDir(stemCachePath(stemKey))

    fun clearStemsCache() {
        deleteRecursively(rootDir.resolve("stems-cache"))
    }

    fun deleteStemCache(stemKey: String) {
        deleteRecursively(rootDir.resolve("stems-cache").resolve(sanitizeKey(stemKey)))
    }

    /** Deletes cached stems whose `source.txt` is missing or is not an AI source. */
    fun purgeNonAiStemCaches(): Int {
        val cacheRoot = rootDir.resolve("stems-cache")
        if (!Files.isDirectory(cacheRoot)) return 0
        val aiSources = setOf("cloud_ai", "local_ai")
        val dirs = Files.list(cacheRoot).use { stream ->
            stream.filter { Files.isDirectory(it) }.toList()
        }
        var deleted = 0
        for (dir in dirs) {
            val source = runCatching { Files.readString(dir.resolve("source.txt")).trim() }.getOrNull()
            if (source == null || source !in aiSources) {
                deleteRecursively(dir)
                deleted++
            }
        }
        return deleted
    }

    /** Deletes least-recently-modified cached stems until total size fits [maxTotalBytes]. */
    fun pruneStemsCache(maxTotalBytes: Long, keepStemKeys: Set<String> = emptySet()): Long {
        val cacheRoot = rootDir.resolve("stems-cache")
        if (!Files.isDirectory(cacheRoot)) return 0L
        data class CacheEntry(val dir: Path, val key: String, val bytes: Long, val modifiedAt: Long)
        val entries = Files.list(cacheRoot).use { stream ->
            stream.filter { Files.isDirectory(it) }.map { dir ->
                val bytes = Files.walk(dir).use { walk ->
                    walk.filter { Files.isRegularFile(it) }.mapToLong { file ->
                        runCatching { Files.size(file) }.getOrDefault(0L)
                    }.sum()
                }
                val modified = runCatching { Files.getLastModifiedTime(dir).toMillis() }.getOrDefault(0L)
                CacheEntry(dir, dir.fileName.toString(), bytes, modified)
            }.toList()
        }
        var totalBytes = entries.sumOf { it.bytes }
        var freedBytes = 0L
        for (entry in entries.sortedBy { it.modifiedAt }) {
            if (totalBytes <= maxTotalBytes) break
            if (entry.key in keepStemKeys) continue
            deleteRecursively(entry.dir)
            totalBytes -= entry.bytes
            freedBytes += entry.bytes
        }
        return freedBytes
    }

    private fun sanitizeKey(key: String): String =
        key.map { ch ->
            if (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.') ch else '_'
        }.joinToString("").ifEmpty { "_" }

    private fun ensureDir(dir: Path): Path {
        Files.createDirectories(dir)
        return dir
    }

    private fun deleteRecursively(path: Path) {
        if (!Files.exists(path)) return
        runCatching {
            Files.walk(path).use { stream ->
                stream.sorted(Comparator.reverseOrder()).forEach { item ->
                    runCatching { Files.deleteIfExists(item) }
                }
            }
        }
    }
}
