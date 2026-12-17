package com.lxpure.desktop

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.core.userapi.DesktopScript
import com.lxpure.music.core.userapi.DesktopScriptRuntime
import com.lxpure.music.core.userapi.DesktopSourceFallback
import com.lxpure.music.domain.model.Track
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class DesktopNetworkCostTest {
    @Test fun treatsWindowsFixedVariableAndRoamingAsMeteredWithoutAssumingUnknown() {
        assertTrue(DesktopNetworkCost.metered(DesktopNetworkCost.FIXED))
        assertTrue(DesktopNetworkCost.metered(DesktopNetworkCost.VARIABLE or DesktopNetworkCost.ROAMING))
        assertFalse(DesktopNetworkCost.metered(0))
        assertFalse(DesktopNetworkCost.metered(0x1))
        assertFalse(DesktopNetworkCost.metered(0x20000))
        val stage=DesktopNetworkCost.Stage.CREATE_COST_MANAGER
        assertTrue(DesktopNetworkCost.Probe(null,stage,0x80004002.toInt()).interfaceUnavailable)
        assertTrue(DesktopNetworkCost.Probe(null,stage,0x80040154.toInt()).interfaceUnavailable)
        assertFalse(DesktopNetworkCost.Probe(null,stage,0x80070005.toInt()).interfaceUnavailable)
        assertEquals(DesktopQualityDecision(AudioQuality.Q128K,true),decideDesktopQuality(AudioQuality.FLAC,true,true))
        assertEquals(DesktopQualityDecision(AudioQuality.Q128K,false),decideDesktopQuality(AudioQuality.Q128K,true,true))
        assertEquals(DesktopQualityDecision(AudioQuality.FLAC,false),decideDesktopQuality(AudioQuality.FLAC,false,true))
    }
    @Test fun automaticMeteredQualityUses128ButExplicitPlayerSelectionAppliesChosenQuality()=runBlocking {
        val folder=Files.createTempDirectory("lx-metered-fixture")
        try {
            val source=DesktopScript("合成计量音源","""
                /** @name 合成计量音源 */
                lx.on(lx.EVENT_NAMES.request,function(){return 'https://audio.synthetic.example/test.flac';});
                lx.send(lx.EVENT_NAMES.inited,{sources:{wy:{type:"music",actions:["musicUrl"],qualitys:["128k","flac"]}}});
            """.trimIndent(),setOf("audio.synthetic.example"))
            val fixture=Path.of("build/native/24-bit-fixture.flac")
            val track=Track("wy_metered","合成曲目","合成歌手",songmid="345")
            val attempted=mutableListOf<AudioQuality>()
            DesktopSession(silent=true,scripts={listOf(source)},meteredNetwork={true},
                fallback=DesktopSourceFallback(DesktopScriptRuntime()),stage={candidate->
                    attempted+=candidate.quality
                    Files.copy(fixture,Files.createTempFile(folder,"metered-",".audio"),StandardCopyOption.REPLACE_EXISTING)
                },deleteStaged={Files.deleteIfExists(it)}).use { player ->
                player.playRows(listOf(track),0).join()
                assertTrue(player.state.value.isPlaying,player.notice.value)
                assertTrue(player.state.value.activeQualityBadge.orEmpty().contains("省流"))
                player.selectQuality(AudioQuality.FLAC).join()
                assertTrue(player.state.value.isPlaying,player.notice.value)
                assertFalse(player.state.value.activeQualityBadge.orEmpty().contains("省流"))
                assertEquals(listOf(AudioQuality.Q128K,AudioQuality.FLAC),attempted)
                player.setMeteredDataSaver(false).join()
                player.playRows(listOf(track),0).join()
                assertEquals(AudioQuality.FLAC,attempted.last())
            }
        } finally {folder.toFile().deleteRecursively()}
    }
}
