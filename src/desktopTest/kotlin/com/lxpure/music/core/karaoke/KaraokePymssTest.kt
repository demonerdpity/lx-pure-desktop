package com.lxpure.music.core.karaoke

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class KaraokePymssTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun pymssModelResolvesBothOptionsAndDefaultsSafely() {
        assertEquals(
            KaraokePymssModel.BS_ROFORMER_HYPERACE_V2,
            KaraokePymssModel.fromCatalogOrName("bs_roformer_voc_hyperacev2"),
        )
        assertEquals(
            KaraokePymssModel.DUALITY_KARA2,
            KaraokePymssModel.fromCatalogOrName("mel_band_roformer_duality_kara2_student"),
        )
        assertEquals(
            KaraokePymssModel.DUALITY_KARA2,
            KaraokePymssModel.fromCatalogOrName("DUALITY_KARA2"),
        )
        assertEquals(
            KaraokePymssModel.BS_ROFORMER_HYPERACE_V2,
            KaraokePymssModel.fromCatalogOrName("unknown_model"),
        )
    }

    @Test
    fun legacyServerConfigJsonDecodesWithPymssDefaults() {
        val legacyJson = """{"serverUrl":"https://k.example.com","apiToken":"tok","useLocalAiCompute":true}"""
        val decoded = json.decodeFromString<KaraokeServerConfig>(legacyJson)
        assertTrue(decoded.usePymssGpu)
        assertEquals(KaraokePymssModel.BS_ROFORMER_HYPERACE_V2, decoded.resolvedPymssModel)

        val updated = decoded.copy(pymssModel = KaraokePymssModel.DUALITY_KARA2.name)
        val roundTripped = json.decodeFromString<KaraokeServerConfig>(json.encodeToString(updated))
        assertEquals(KaraokePymssModel.DUALITY_KARA2, roundTripped.resolvedPymssModel)
    }

    @Test
    fun addonDetectionAndBridgeScriptGenerationWorkInTempDir() {
        val dir = Files.createTempDirectory("lx-pymss-addon-test")
        try {
            assertFalse(KaraokePymssRunner.isInstalled(dir))
            val bridge = KaraokePymssRunner.ensureBridgeScript(dir)
            assertTrue(Files.isRegularFile(bridge))
            val text = Files.readString(bridge)
            assertTrue(text.contains("cuda_attention_backend"))
            assertTrue(text.contains("kara2_keep_backing"))
            assertTrue(text.contains("PROGRESS"))
            assertTrue(text.contains("--daemon"))
            assertTrue(text.contains("is_cuda_oom"))
            assertTrue(text.contains("IDLE_EXIT"))

            val fakePy = dir.resolve(".venv").resolve("Scripts").resolve("python.exe")
            Files.createDirectories(fakePy.parent)
            Files.writeString(fakePy, "stub")
            Files.writeString(dir.resolve("pymss-cu128.ready"), "ok")
            assertTrue(KaraokePymssRunner.isInstalled(dir))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
