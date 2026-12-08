package com.ketab.reader.format

import android.content.Context
import com.ketab.reader.data.Book
import com.ketab.reader.data.ReaderStyle
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Unpacks an EPUB once into app storage so WebView can resolve its relative
 * images and styles normally, injecting our own reading stylesheet into each page.
 */
object EpubExtractor {

    private const val MARKER = ".extracted-v4"

    fun dir(context: Context, bookId: String): File = File(context.filesDir, "epub/$bookId")

    fun ensure(context: Context, book: Book, file: File): File {
        val destination = dir(context, book.id)
        if (File(destination, MARKER).exists()) return destination

        val temp = File(context.filesDir, "epub/${book.id}.tmp")
        temp.deleteRecursively()
        if (!temp.mkdirs()) throw IOException("Cannot create extraction directory")

        try {
            ZipFile(file).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val target = File(temp, entry.name)
                    if (!target.canonicalPath.startsWith(temp.canonicalPath + File.separator)) {
                        continue // zip slip guard
                    }
                    target.parentFile?.mkdirs()
                    if (isHtml(entry.name)) {
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        val text = String(bytes, TextEncoding.charset(bytes))
                        target.writeText(inject(text, target, temp), Charsets.UTF_8)
                    } else {
                        zip.getInputStream(entry).use { input ->
                            target.outputStream().use { output -> input.copyTo(output, 32 * 1024) }
                        }
                    }
                }
            }

            File(temp, MARKER).writeText("4")
            destination.deleteRecursively()
            destination.parentFile?.mkdirs()
            if (!temp.renameTo(destination)) {
                temp.copyRecursively(destination, overwrite = true)
                temp.deleteRecursively()
            }
        } catch (t: Throwable) {
            temp.deleteRecursively()
            throw t
        }
        return destination
    }

    /** Writes the stylesheet with the bundled Vazirmatn font embedded. */
    fun writeStyles(context: Context, dir: File, style: ReaderStyle) {
        val regularFile = File(dir, "__vazirmatn.ttf")
        val boldFile = File(dir, "__vazirmatn-bold.ttf")
        copyAsset(context, "fonts/Vazirmatn-Regular.ttf", regularFile)
        copyAsset(context, "fonts/Vazirmatn-Bold.ttf", boldFile)
        File(dir, "__reader.css").writeText(
            css(style, fontData(context, "fonts/Vazirmatn-Regular.ttf"), fontData(context, "fonts/Vazirmatn-Bold.ttf")),
            Charsets.UTF_8
        )
    }

    private var regularData: String? = null
    private var boldData: String? = null

    /**
     * Chromium refuses cross-origin font loads from file:// pages, so the font is
     * embedded as a data URI instead of being linked next to the chapter.
     */
    private fun fontData(context: Context, asset: String): String {
        val cached = if (asset.contains("Bold")) boldData else regularData
        if (!cached.isNullOrEmpty()) return cached
        val encoded = try {
            val bytes = context.assets.open(asset).use { it.readBytes() }
            "data:font/ttf;base64," + android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        } catch (_: Throwable) {
            ""
        }
        if (asset.contains("Bold")) boldData = encoded else regularData = encoded
        return encoded
    }

    private fun copyAsset(context: Context, asset: String, target: File) {
        try {
            context.assets.open(asset).use { input ->
                target.outputStream().use { output -> input.copyTo(output, 32 * 1024) }
            }
        } catch (_: Throwable) {
        }
    }

    private fun inject(html: String, file: File, root: File): String {
        val parent = file.parentFile
        val relativeParent = if (parent == null) "" else {
            try {
                parent.relativeTo(root).invariantSeparatorsPath
            } catch (_: Throwable) {
                ""
            }
        }
        val prefix = if (relativeParent.isBlank() || relativeParent == ".") {
            ""
        } else {
            "../".repeat(relativeParent.count { it == '/' } + 1)
        }

        // A fixed viewport keeps WebView from auto-fitting (and re-scaling) a
        // page, which used to make every other page jump slightly.
        val headInjection =
            "<meta charset=\"utf-8\"/>" +
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, " +
                "minimum-scale=1.0, maximum-scale=1.0, user-scalable=no, viewport-fit=cover\"/>"
        val styleLink = "<link rel=\"stylesheet\" type=\"text/css\" href=\"${prefix}__reader.css\"/>"

        var result = html
        val headOpen = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(result)
        if (headOpen != null) {
            val at = headOpen.range.last + 1
            result = result.substring(0, at) + headInjection + result.substring(at)
        } else {
            result = headInjection + result
        }

        val headClose = Regex("</head\\s*>", RegexOption.IGNORE_CASE).find(result)
        result = if (headClose != null) {
            result.substring(0, headClose.range.first) + styleLink +
                result.substring(headClose.range.first)
        } else {
            styleLink + result
        }
        return result
    }

    private fun css(style: ReaderStyle, regularData: String, boldData: String): String {
        val background = hex(style.bg)
        val foreground = hex(style.fg)
        val link = if (style.night) "#9CC4E4" else "#8C6239"
        val direction = if (style.rtl) "rtl" else "ltr"
        val regularSource = if (regularData.isNotEmpty()) regularData else "__vazirmatn.ttf"
        val boldSource = if (boldData.isNotEmpty()) boldData else "__vazirmatn-bold.ttf"
        val lastLine = if (style.rtl) "right" else "left"
        return """
@font-face{font-family:'Vazirmatn';src:url($regularSource) format('truetype');font-weight:400;font-style:normal;font-display:block}
@font-face{font-family:'Vazirmatn';src:url($boldSource) format('truetype');font-weight:700;font-style:normal;font-display:block}
:root{--bg:$background;--fg:$foreground;--link:$link;--size:${style.fontSize}px;--lh:${style.lineHeight};--family:${style.font.cssStack};}
html,body{background:var(--bg)!important;margin:0!important;padding:0!important;width:100%!important;height:100%!important;overflow:hidden!important;-webkit-text-size-adjust:100%!important;text-size-adjust:100%!important;touch-action:manipulation;overscroll-behavior:none;}
body{display:block!important;color:var(--fg)!important;font-family:var(--family)!important;font-size:var(--size)!important;line-height:var(--lh)!important;direction:$direction;text-align:justify;text-justify:inter-word;word-wrap:break-word;overflow-wrap:break-word;-webkit-hyphens:auto;hyphens:auto;}
#__ketab_pages{background:var(--bg)!important;color:var(--fg)!important;font-family:var(--family)!important;font-size:var(--size)!important;line-height:var(--lh)!important;direction:$direction;text-align:justify;text-justify:inter-word;word-wrap:break-word;overflow-wrap:break-word;transform-origin:0 0!important;-webkit-backface-visibility:hidden!important;backface-visibility:hidden!important;will-change:transform;}
p,div,li,dd,dt,td,th,blockquote,section,article,aside,figcaption{color:var(--fg)!important;background-color:transparent!important;unicode-bidi:plaintext;text-align-last:$lastLine;}
p{margin:0 0 0.95em!important;}
h1,h2,h3,h4,h5,h6{color:var(--fg)!important;line-height:1.55!important;text-align:center!important;font-weight:700!important;margin:1.1em 0 0.7em!important;}
img,svg,image,video,canvas{max-width:100%!important;max-height:var(--page-h,80vh)!important;height:auto!important;object-fit:contain!important;}
table{max-width:100%!important;border-collapse:collapse;}
a{color:var(--link)!important;}
hr{border-color:#888!important;opacity:0.3;margin:1.4em 0!important;}
pre,code{white-space:pre-wrap;word-break:break-word;font-family:monospace!important;}
body.night img,body.night svg,body.night video,body.night canvas{filter:invert(0.88) hue-rotate(180deg) brightness(0.92)!important;}
::selection{background:rgba(177,128,60,0.35);}
mark.k-hl{background:rgba(228,183,72,0.45)!important;color:inherit!important;border-radius:3px;-webkit-box-decoration-break:clone;box-decoration-break:clone;}
body.night mark.k-hl{background:rgba(206,163,64,0.32)!important;color:var(--fg)!important;}
        """.trimIndent()
    }

    private fun isHtml(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")
    }

    private fun hex(color: Int): String = String.format("#%06X", 0xFFFFFF and color)
}
