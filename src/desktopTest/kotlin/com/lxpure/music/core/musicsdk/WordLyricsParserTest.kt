package com.lxpure.music.core.musicsdk

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.Deflater
import kotlin.test.*

class WordLyricsParserTest {
    @Test fun parsesYrcWordTimelineAndKeepsTranslationMerge() {
        val yrc = "[1000,2000](1000,500,0)你(1500,500,0)好(2000,500,0)呀"
        val translation = "[1000,2000](0,100,0)译文"
        val parsed = LrcParser.parse(yrc, translation)
        val line = parsed.lines.single()
        assertEquals(1000L, line.timeMs)
        assertEquals("你好呀", line.text)
        assertEquals("译文", line.translation)
        assertTrue(parsed.hasTranslation)
        assertEquals(listOf(1000L, 1500L, 2000L), line.words.map { it.startMs })
        assertEquals(listOf(500L, 500L, 500L), line.words.map { it.durationMs })
        assertEquals(listOf("你", "好", "呀"), line.words.map { it.text })
    }

    @Test fun decryptsAndParsesKrcWithEmbeddedTranslationEndToEnd() {
        val languageJson = """{"content":[{"type":1,"lyricContent":[["你好译文"],["世界译文"]]}],"version":1}"""
        val languageB64 = Base64.getEncoder().encodeToString(languageJson.toByteArray(Charsets.UTF_8))
        val plain = buildString {
            appendLine("[ti:测试]")
            appendLine("[language:$languageB64]")
            appendLine("[1000,2000]<0,500,0>你<500,500,0>好")
            appendLine("[3000,1000]<0,400,0>世<400,600,0>界")
        }
        val encrypted = "krc1".toByteArray(Charsets.US_ASCII) + xorWithKrcKey(deflate(plain.toByteArray(Charsets.UTF_8)))
        val decrypted = assertNotNull(decryptKrc(encrypted))
        assertEquals(plain, decrypted)

        val parsed = LrcParser.parseKrc(decrypted)
        assertTrue(parsed.hasTranslation)
        assertEquals(listOf(1000L, 3000L), parsed.lines.map { it.timeMs })
        assertEquals(listOf("你好", "世界"), parsed.lines.map { it.text })
        assertEquals(listOf("你好译文", "世界译文"), parsed.lines.map { it.translation })
        assertEquals(listOf(1000L, 1500L), parsed.lines[0].words.map { it.startMs })
        assertEquals(listOf(500L, 500L), parsed.lines[0].words.map { it.durationMs })
        assertEquals(listOf("你", "好"), parsed.lines[0].words.map { it.text })
        assertEquals(listOf(3000L, 3400L), parsed.lines[1].words.map { it.startMs })
        assertEquals(listOf(400L, 600L), parsed.lines[1].words.map { it.durationMs })
        assertEquals(listOf("世", "界"), parsed.lines[1].words.map { it.text })
    }

    @Test fun rejectsKrcWithoutMagicHeader() {
        val wrong = "krc0".toByteArray(Charsets.US_ASCII) + xorWithKrcKey(deflate("[0,1000]<0,500,0>x".toByteArray()))
        assertNull(decryptKrc(wrong))
    }

    @Test fun parsesQishuiAngleWordTimestamps() {
        val raw = buildString {
            appendLine("[2000,1500]<0,500,0>春<500,500,0>夏")
            appendLine("[00:05.00]<0,400,0>秋<400,400,0>冬")
            appendLine("[00:07.00]<7000,300>山<7300,300>河")
        }
        val parsed = LrcParser.parse(raw)
        assertEquals(listOf(2000L, 5000L, 7000L), parsed.lines.map { it.timeMs })
        assertEquals(listOf("春夏", "秋冬", "山河"), parsed.lines.map { it.text })
        assertEquals(listOf(2000L, 2500L), parsed.lines[0].words.map { it.startMs })
        assertEquals(listOf(500L, 500L), parsed.lines[0].words.map { it.durationMs })
        assertEquals(listOf(5000L, 5400L), parsed.lines[1].words.map { it.startMs })
        assertEquals(listOf(7000L, 7300L), parsed.lines[2].words.map { it.startMs })
        assertEquals("山", parsed.lines[2].words[0].text)
        assertEquals("河", parsed.lines[2].words[1].text)
    }

    @Test fun keepsPlainLrcCompatibleWithEmptyWords() {
        val raw = "[00:01.00]第一行\n[00:02.50]Second line"
        val parsed = LrcParser.parse(raw, "[00:02.50]第二行")
        assertEquals(listOf(1000L, 2500L), parsed.lines.map { it.timeMs })
        assertEquals(listOf("第一行", "Second line"), parsed.lines.map { it.text })
        assertTrue(parsed.lines.all { it.words.isEmpty() })
        assertEquals("第二行", parsed.lines[1].translation)
        assertTrue(parsed.hasTranslation)
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater()
        return try {
            deflater.setInput(bytes)
            deflater.finish()
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (!deflater.finished()) {
                val count = deflater.deflate(buffer)
                if (count > 0) output.write(buffer, 0, count)
            }
            output.toByteArray()
        } finally {
            deflater.end()
        }
    }

    private fun xorWithKrcKey(payload: ByteArray): ByteArray {
        val key = byteArrayOf(
            64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45,
            (-50).toByte(), (-46).toByte(), 110, 105
        )
        return ByteArray(payload.size) { index ->
            (payload[index].toInt() xor key[index % key.size].toInt()).toByte()
        }
    }
}
