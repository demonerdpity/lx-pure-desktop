package com.lxpure.music.core.karaoke

import com.lxpure.music.core.musicsdk.LxTrackMatch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

@Serializable
enum class KaraokePymssModel(
    val catalogName: String,
    val label: String,
    val shortLabel: String,
    val description: String,
    val keepsBackingVocals: Boolean,
) {
    BS_ROFORMER_HYPERACE_V2(
        catalogName = "bs_roformer_voc_hyperacev2",
        label = "BS-RoFormer HyperACE v2（去全部人声）",
        shortLabel = "BS-RoFormer v2",
        description = "纯人声与伴奏极致分离，适合标准 K 歌打分",
        keepsBackingVocals = false,
    ),
    DUALITY_KARA2(
        catalogName = "mel_band_roformer_duality_kara2_student",
        label = "Duality Kara2（留和声去主唱）",
        shortLabel = "Duality Kara2",
        description = "保留原曲和声伴唱，仅消除主唱（KTV 风格）",
        keepsBackingVocals = true,
    );

    companion object {
        fun fromCatalogOrName(raw: String?): KaraokePymssModel =
            entries.firstOrNull {
                it.name.equals(raw, ignoreCase = true) ||
                    it.catalogName.equals(raw, ignoreCase = true)
            } ?: BS_ROFORMER_HYPERACE_V2
    }
}

@Serializable
data class KaraokeServerConfig(
    val serverUrl: String = "",
    val apiToken: String = "",
    val useLocalAiCompute: Boolean = true,
    /** True only after the user explicitly chose cloud AI processing; legacy false values stay local by default. */
    val cloudAiExplicit: Boolean = false,
    val autoUploadLocalStems: Boolean = false,
    val usePymssGpu: Boolean = true,
    val pymssModel: String = KaraokePymssModel.BS_ROFORMER_HYPERACE_V2.name,
    val monitorEnabled: Boolean = false,
    val monitorGain: Float = 0.75f,
    val monitorReverbWet: Float = 0.18f,
    val monitorPreset: Int = 0,
    val singingAccGain: Float = 0.80f,
) {
    val isConfigured: Boolean
        get() = serverUrl.isNotBlank() && apiToken.isNotBlank()
    val isKaraokeReady: Boolean
        get() = isConfigured || useLocalAiCompute
    val resolvedPymssModel: KaraokePymssModel
        get() = KaraokePymssModel.fromCatalogOrName(pymssModel)
}

@Serializable
data class PitchBar(
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    val midi: Float,
)

@Serializable
data class PitchTrack(
    val version: Int = 1,
    @SerialName("sample_rate") val sampleRate: Int = 44100,
    @SerialName("hop_ms") val hopMs: Int = 20,
    val bars: List<PitchBar> = emptyList(),
)

@Serializable
enum class ReverbPreset(val label: String, val roomSize: Float, val damping: Float, val wet: Float) {
    ORIGINAL("原声", 0f, 0.5f, 0f),
    KTV("KTV", 0.55f, 0.45f, 0.28f),
    STUDIO("录音棚", 0.35f, 0.65f, 0.16f),
    CONCERT("演唱会", 0.82f, 0.30f, 0.40f),
}

/** Accepts both JSON booleans and the server's SQLite 0/1 integers for `deleted`. */
internal object FlexibleBooleanSerializer : KSerializer<Boolean> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("KaraokeFlexibleBoolean", PrimitiveKind.BOOLEAN)

    override fun deserialize(decoder: Decoder): Boolean {
        val jsonDecoder = decoder as? JsonDecoder ?: return decoder.decodeBoolean()
        val primitive = jsonDecoder.decodeJsonElement() as? JsonPrimitive
            ?: return false
        return primitive.booleanOrNull ?: (primitive.intOrNull?.let { it != 0 } ?: false)
    }

    override fun serialize(encoder: Encoder, value: Boolean) {
        val jsonEncoder = encoder as? JsonEncoder
        if (jsonEncoder != null) {
            jsonEncoder.encodeJsonElement(JsonPrimitive(value))
        } else {
            encoder.encodeBoolean(value)
        }
    }
}

@Serializable
data class KaraokeRecord(
    @SerialName("record_id") val recordId: String,
    @SerialName("song_key") val songKey: String,
    val title: String,
    val artist: String,
    val album: String = "",
    @SerialName("total_score") val totalScore: Float,
    @SerialName("pitch_score") val pitchScore: Float,
    @SerialName("rhythm_score") val rhythmScore: Float,
    val grade: String,
    @SerialName("duration_ms") val durationMs: Long,
    @SerialName("device_name") val deviceName: String = "",
    @SerialName("device_os") val deviceOs: String = "windows",
    @SerialName("sung_at") val sungAt: Long,
    @SerialName("updated_at") val updatedAt: Long,
    @Serializable(with = FlexibleBooleanSerializer::class) val deleted: Boolean = false,
    @SerialName("local_audio_path") val localAudioPath: String? = null,
)

@Serializable
data class LatencyProfile(
    @SerialName("profile_key") val profileKey: String,
    @SerialName("device_os") val deviceOs: String,
    @SerialName("device_name") val deviceName: String,
    val transport: String,
    @SerialName("latency_ms") val latencyMs: Int,
    @SerialName("calibrated_by") val calibratedBy: String,
    @SerialName("updated_at") val updatedAt: Long,
)

@Serializable
data class KaraokeMixSettings(
    val accGain: Float = 0.85f,
    val vocalGain: Float = 1.0f,
    val offsetMs: Int = 0,
    val reverb: ReverbPreset = ReverbPreset.KTV,
)

data class KaraokeScoreSummary(
    val totalScore: Float,
    val pitchScore: Float,
    val rhythmScore: Float,
    val grade: String,
)

@Serializable
data class KaraokeServerHealth(
    val ok: Boolean = false,
    val version: String = "",
    val model: String = "",
    @SerialName("cache_used_bytes") val cacheUsedBytes: Long = 0,
    @SerialName("max_cache_bytes") val maxCacheBytes: Long = 0,
    @SerialName("record_count") val recordCount: Int = 0,
)

@Serializable
data class StemCheckResult(
    val ready: Boolean = false,
    @SerialName("stem_key") val stemKey: String = "",
    val assets: List<String> = emptyList(),
    val model: String = "",
    @SerialName("size_bytes") val sizeBytes: Long = 0,
    @SerialName("updated_at") val updatedAt: Long = 0,
)

@Serializable
data class StemJobStatus(
    @SerialName("job_id") val jobId: String = "",
    val status: String = "",
    val progress: Float = 0f,
    val error: String? = null,
    @SerialName("stem_key") val stemKey: String = "",
)

@Serializable
data class KaraokePlaylistItem(
    @SerialName("song_key") val songKey: String,
    @SerialName("stem_key") val stemKey: String,
    val title: String,
    val artist: String,
    val album: String = "",
    @SerialName("cover_url") val coverUrl: String = "",
    @SerialName("duration_ms") val durationMs: Long = 0L,
    @SerialName("track_json") val trackJson: String = "{}",
    @SerialName("added_at") val addedAt: Long = 0L,
    @SerialName("updated_at") val updatedAt: Long = 0L,
    @Serializable(with = FlexibleBooleanSerializer::class) val deleted: Boolean = false,
    @SerialName("stem_ready")
    @Serializable(with = FlexibleBooleanSerializer::class)
    val stemReady: Boolean = false,
)

enum class KaraokeQueueItemStatus { PENDING, QUEUED, PREPARING, READY_LOCAL, READY_CLOUD, FAILED }

data class KaraokeQueueProgress(
    val status: KaraokeQueueItemStatus,
    val progress: Float = 0f,
    val detail: String = "",
)

fun karaokeGrade(score: Float): String = when {
    score >= 92f -> "SSS"
    score >= 85f -> "SS"
    score >= 75f -> "S"
    score >= 60f -> "A"
    else -> "B"
}

private fun karaokeStableHash(input: String): String {
    var hash = -0x340d631b7bdddcdbL // FNV-1a 64-bit offset basis (0xcbf29ce484222325)
    for (byte in input.toByteArray()) {
        hash = hash xor (byte.toLong() and 0xffL)
        hash *= 0x100000001b3L
    }
    return hash.toULong().toString(16).padStart(16, '0')
}

/** Cross-platform stable song key from normalized title + primary artist. */
fun karaokeSongKey(title: String, artist: String): String {
    val primaryArtist = LxTrackMatch.artistTokens(artist).firstOrNull()
        ?: LxTrackMatch.normalizeText(artist)
    return karaokeStableHash(LxTrackMatch.normalizeText(title) + "|" + primaryArtist)
}

/** 2-second duration bucket keeps studio and live versions from sharing stems. */
fun karaokeStemKey(songKey: String, durationMs: Long): String {
    val bucketSeconds = ((durationMs.coerceAtLeast(0L) / 1000L + 1L) / 2L) * 2L
    return "${songKey}_$bucketSeconds"
}
