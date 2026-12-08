package com.ketab.reader.format

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Reads the parts of an EPUB container the reader needs: title, author,
 * language, reading order, chapter titles and the cover image.
 */
object EpubParser {

    data class Chapter(val title: String, val path: String)

    data class Document(
        val title: String,
        val author: String,
        val language: String,
        val chapters: List<Chapter>,
        val coverBytes: ByteArray?
    )

    private data class Item(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    private data class Opf(
        val title: String,
        val author: String,
        val language: String,
        val items: Map<String, Item>,
        val spine: List<String>,
        val tocId: String?,
        val coverMetaId: String?,
        val guideCover: String?
    )

    private class NcxPoint {
        var label = ""
        var source: String? = null
    }

    fun parse(file: File): Document {
        ZipFile(file).use { zip ->
            val containerEntry = findEntry(zip, "META-INF/container.xml")
                ?: throw IOException("META-INF/container.xml is missing")
            val opfPath = parseContainerPath(readBytes(zip, containerEntry))
                ?: throw IOException("EPUB package document is missing")
            val opfEntry = findEntry(zip, opfPath)
                ?: throw IOException("EPUB package document is missing")

            val opf = parseOpf(readBytes(zip, opfEntry))
            val opfDir = opfPath.substringBeforeLast('/', "")

            fun resolve(href: String): String {
                val clean = decodeHref(href.substringBefore('#'))
                val combined = if (opfDir.isEmpty()) clean else "$opfDir/$clean"
                return normalize(combined)
            }

            val chapters = ArrayList<Chapter>()
            for (idref in opf.spine) {
                val item = opf.items[idref] ?: continue
                val path = resolve(item.href)
                val isHtml = item.mediaType.contains("html", true) ||
                    path.endsWith(".xhtml", true) ||
                    path.endsWith(".html", true) ||
                    path.endsWith(".htm", true)
                if (isHtml) chapters.add(Chapter("", path))
            }
            if (chapters.isEmpty()) throw IOException("EPUB has no reading order")

            val labels = readTocLabels(zip, opf, ::resolve)
            val titled = chapters.map { chapter ->
                chapter.copy(title = labels[chapter.path] ?: "")
            }

            return Document(
                title = opf.title,
                author = opf.author,
                language = opf.language,
                chapters = titled,
                coverBytes = readCover(zip, opf, ::resolve)
            )
        }
    }

    /* ---------------------------------------------------------------- cover */

    private fun readCover(zip: ZipFile, opf: Opf, resolve: (String) -> String): ByteArray? {
        fun bytesFor(target: String): ByteArray? {
            val entry = findEntry(zip, resolve(target)) ?: return null
            return try {
                readBytes(zip, entry)
            } catch (_: Throwable) {
                null
            }
        }

        opf.items.values.firstOrNull {
            it.properties.split(Regex("\\s+")).contains("cover-image") &&
                it.mediaType.startsWith("image")
        }?.let { item ->
            bytesFor(item.href)?.let { return it }
        }

        opf.coverMetaId?.let { metaId ->
            opf.items[metaId]?.let { item ->
                bytesFor(item.href)?.let { return it }
            }
        }

        opf.guideCover?.let { guide ->
            bytesFor(guide)?.let { return it }
        }

        opf.items.values.firstOrNull {
            it.mediaType.startsWith("image") &&
                (it.id.contains("cover", true) || it.href.contains("cover", true))
        }?.let { item ->
            bytesFor(item.href)?.let { return it }
        }

        return null
    }

    /* --------------------------------------------------------------- toc */

    private fun readTocLabels(
        zip: ZipFile,
        opf: Opf,
        resolve: (String) -> String
    ): Map<String, String> {
        val navItem = opf.items.values.firstOrNull {
            it.properties.split(Regex("\\s+")).contains("nav")
        }
        if (navItem != null) {
            val entry = findEntry(zip, resolve(navItem.href))
            if (entry != null) {
                try {
                    val map = parseNav(readBytes(zip, entry), resolve)
                    if (map.isNotEmpty()) return map
                } catch (_: Throwable) {
                }
            }
        }

        val ncxItem = opf.tocId?.let { opf.items[it] }
            ?: opf.items.values.firstOrNull {
                it.mediaType.contains("dtbncx", true) || it.href.endsWith(".ncx", true)
            }
        if (ncxItem != null) {
            val entry = findEntry(zip, resolve(ncxItem.href))
            if (entry != null) {
                try {
                    return parseNcx(readBytes(zip, entry), resolve)
                } catch (_: Throwable) {
                }
            }
        }
        return emptyMap()
    }

    private fun parseNav(bytes: ByteArray, resolve: (String) -> String): Map<String, String> {
        val parser = pull(bytes)
        val labels = LinkedHashMap<String, String>()
        var event = parser.eventType
        var inAnchor = false
        var href: String? = null
        val text = StringBuilder()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    if (parser.name.equals("a", true)) {
                        href = attr(parser, "href")
                        text.setLength(0)
                        inAnchor = href != null
                    }
                }

                XmlPullParser.TEXT -> if (inAnchor) text.append(parser.text)

                XmlPullParser.END_TAG -> {
                    if (parser.name.equals("a", true) && inAnchor) {
                        val label = cleanText(text.toString())
                        val path = href?.let { runCatching { resolve(it) }.getOrNull() }
                        if (label.isNotEmpty() && !path.isNullOrEmpty()) {
                            labels.putIfAbsent(path, label)
                        }
                        inAnchor = false
                        href = null
                    }
                }
            }
            event = parser.next()
        }
        return labels
    }

    private fun parseNcx(bytes: ByteArray, resolve: (String) -> String): Map<String, String> {
        val parser = pull(bytes)
        val labels = LinkedHashMap<String, String>()
        val stack = ArrayList<NcxPoint>()
        var event = parser.eventType
        var inText = false

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when {
                    parser.name.equals("navPoint", true) -> stack.add(NcxPoint())
                    parser.name.equals("text", true) -> {
                        inText = true
                        stack.lastOrNull()?.label = ""
                    }
                    parser.name.equals("content", true) -> {
                        stack.lastOrNull()?.source = attr(parser, "src")
                    }
                }

                XmlPullParser.TEXT -> if (inText) {
                    stack.lastOrNull()?.let { it.label += parser.text }
                }

                XmlPullParser.END_TAG -> when {
                    parser.name.equals("text", true) -> inText = false
                    parser.name.equals("navPoint", true) -> {
                        val point = stack.removeLastOrNull()
                        val source = point?.source
                        if (point != null && !source.isNullOrEmpty()) {
                            val label = cleanText(point.label)
                            if (label.isNotEmpty()) {
                                labels.putIfAbsent(runCatching { resolve(source) }.getOrDefault(""), label)
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return labels
    }

    /* --------------------------------------------------------------- opf */

    private fun parseOpf(bytes: ByteArray): Opf {
        val parser = pull(bytes)
        val items = LinkedHashMap<String, Item>()
        val spine = ArrayList<String>()
        var title = ""
        var author = ""
        var language = ""
        var coverMeta: String? = null
        var guideCover: String? = null
        var tocId: String? = null
        var inMetadata = false
        var inManifest = false
        var event = parser.eventType

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "metadata" -> inMetadata = true
                    "manifest" -> inManifest = true
                    "item" -> if (inManifest) {
                        val id = attr(parser, "id")
                        val href = attr(parser, "href")
                        if (id != null && href != null) {
                            items[id] = Item(
                                id = id,
                                href = href,
                                mediaType = attr(parser, "media-type").orEmpty(),
                                properties = attr(parser, "properties").orEmpty()
                            )
                        }
                    }
                    "spine" -> tocId = attr(parser, "toc")
                    "itemref" -> {
                        val idref = attr(parser, "idref")
                        val linear = attr(parser, "linear")
                        if (idref != null && (linear == null || !linear.equals("no", true))) {
                            spine.add(idref)
                        }
                    }
                    "meta" -> if (attr(parser, "name")?.equals("cover", true) == true) {
                        coverMeta = attr(parser, "content")
                    }
                    "reference" -> if (attr(parser, "type")?.equals("cover", true) == true) {
                        guideCover = attr(parser, "href")
                    }
                    "title" -> if (inMetadata && title.isBlank()) title = readText(parser)
                    "creator" -> if (inMetadata && author.isBlank()) author = readText(parser)
                    "language" -> if (inMetadata && language.isBlank()) language = readText(parser)
                }

                XmlPullParser.END_TAG -> when (parser.name) {
                    "metadata" -> inMetadata = false
                    "manifest" -> inManifest = false
                }
            }
            event = parser.next()
        }

        return Opf(title.trim(), author.trim(), language.trim(), items, spine, tocId, coverMeta, guideCover)
    }

    private fun parseContainerPath(bytes: ByteArray): String? {
        val parser = pull(bytes)
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name.equals("rootfile", true)) {
                val path = attr(parser, "full-path")
                if (!path.isNullOrBlank()) return normalize(decodeHref(path))
            }
            event = parser.next()
        }
        return null
    }

    /* ------------------------------------------------------------- helpers */

    private fun pull(bytes: ByteArray): XmlPullParser {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(ByteArrayInputStream(bytes), TextEncoding.detect(bytes))
        return parser
    }

    private fun readText(parser: XmlPullParser): String {
        val depth = parser.depth
        val builder = StringBuilder()
        while (true) {
            val event = parser.next()
            if (event == XmlPullParser.END_TAG && parser.depth == depth) break
            if (event == XmlPullParser.TEXT) builder.append(parser.text)
            if (event == XmlPullParser.END_DOCUMENT) break
        }
        return builder.toString().trim()
    }

    private fun attr(parser: XmlPullParser, name: String): String? {
        for (i in 0 until parser.attributeCount) {
            val attrName = parser.getAttributeName(i)
            if (attrName.equals(name, true) || attrName.endsWith(":$name", true)) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }

    private fun cleanText(value: String): String =
        value.replace(Regex("\\s+"), " ").trim()

    private fun decodeHref(href: String): String = try {
        URLDecoder.decode(href.replace("+", "%2B"), "UTF-8")
    } catch (_: Throwable) {
        href
    }

    private fun normalize(path: String): String {
        val parts = path.replace('\\', '/').split('/')
        val out = ArrayList<String>()
        for (part in parts) {
            when (part) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                else -> out.add(part)
            }
        }
        return out.joinToString("/")
    }

    private fun findEntry(zip: ZipFile, path: String): ZipEntry? {
        val normalized = normalize(path)
        zip.getEntry(normalized)?.let { return it }
        return zip.entries().asSequence().firstOrNull { it.name.equals(normalized, true) }
    }

    private fun readBytes(zip: ZipFile, entry: ZipEntry): ByteArray =
        zip.getInputStream(entry).use { it.readBytes() }
}
