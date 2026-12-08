package com.ketab.reader.format

import java.io.File

/**
 * Pulls the text of one HTML element (a footnote target) out of an extracted
 * chapter, so a footnote link can be shown in a bubble instead of navigating.
 */
object FootnoteText {

    fun extract(file: File, fragment: String): String? {
        if (fragment.isBlank()) return null
        val html = try {
            file.readText(Charsets.UTF_8)
        } catch (_: Throwable) {
            return null
        }
        val idMatch = Regex(
            """id\s*=\s*["']${Regex.escape(fragment)}["']""",
            RegexOption.IGNORE_CASE
        ).find(html) ?: return null

        val tagStart = html.lastIndexOf('<', idMatch.range.first)
        if (tagStart < 0) return null
        val chunk = html.substring(tagStart, minOf(html.length, tagStart + 2400))

        val text = chunk
            .replace(Regex("""<(script|style)[\s\S]*?</\1>""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()

        return text.takeIf { it.isNotBlank() }
    }
}
