package com.lxpure.music.core.musicsdk

import java.util.Locale

object FormatUtils {
    private val emTagRegex = Regex("</?em>", RegexOption.IGNORE_CASE)
    private val brTagRegex = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val numericEntityRegex = Regex("&#(?:x([0-9a-fA-F]+)|(\\d+));")

    fun formatSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1.0) "%.1fMB".format(Locale.US, mb) else "${(bytes / 1024).coerceAtLeast(1)}KB"
    }

    fun formatPlayCount(count: Long): String = when {
        count >= 100_000_000L -> "%.1f亿".format(Locale.US, count / 100_000_000.0)
        count >= 10_000L -> "%.1f万".format(Locale.US, count / 10_000.0)
        else -> count.toString()
    }

    fun decodeHtml(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        val withoutTags = input
            .replace(emTagRegex, "")
            .replace(brTagRegex, "\n")
        val withNumericDecoded = numericEntityRegex.replace(withoutTags) { m ->
            val hex = m.groupValues[1]
            val dec = m.groupValues[2]
            val cp = if (hex.isNotEmpty()) hex.toIntOrNull(16) else dec.toIntOrNull(10)
            if (cp != null && cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) {
                runCatching { String(Character.toChars(cp)) }.getOrDefault(m.value)
            } else {
                m.value
            }
        }
        return withNumericDecoded
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .trim()
    }
}
