package com.ketab.reader.data

import android.content.Context
import android.graphics.RectF

/**
 * Per-book appearance and PDF crop, stored in SharedPreferences.
 */
class SettingsStore(context: Context) {

    private val prefs = context.getSharedPreferences("reader_settings", Context.MODE_PRIVATE)

    fun style(book: Book): ReaderStyle {
        val id = book.id
        return ReaderStyle(
            theme = ReadingThemes.byId(prefs.getString("$id.theme", null)),
            night = prefs.getBoolean("$id.night", false),
            font = ReaderFont.byId(prefs.getString("$id.font", null)),
            fontSize = prefs.getInt("$id.size", 18).coerceIn(14, 32),
            lineHeight = prefs.getFloat("$id.lineHeight", 1.9f).coerceIn(1.3f, 2.4f),
            rtl = prefs.getBoolean("$id.rtl", defaultRtl(book))
        )
    }

    fun saveStyle(bookId: String, style: ReaderStyle) {
        prefs.edit()
            .putString("$bookId.theme", style.theme.id)
            .putBoolean("$bookId.night", style.night)
            .putString("$bookId.font", style.font.id)
            .putInt("$bookId.size", style.fontSize)
            .putFloat("$bookId.lineHeight", style.lineHeight)
            .putBoolean("$bookId.rtl", style.rtl)
            .apply()
    }

    fun defaultRtl(book: Book): Boolean {
        if (book.format == Book.Format.PDF) return true
        val lang = book.language.trim().lowercase()
        // Persian books commonly omit dc:language; this app is Persian-first.
        if (lang.isEmpty()) return true
        return lang.startsWith("fa") || lang.startsWith("ar") || lang.startsWith("he") ||
            lang.startsWith("ur") || lang.startsWith("ckb") || lang.startsWith("ps") ||
            lang.startsWith("sd")
    }

    /** Crop margins as fractions of the page (left, top, right, bottom). */
    fun crop(bookId: String): RectF? {
        val raw = prefs.getString("$bookId.crop", null) ?: return null
        val parts = raw.split(',').mapNotNull { it.trim().toFloatOrNull() }
        if (parts.size != 4) return null
        val l = parts[0].coerceIn(0f, 0.9f)
        val t = parts[1].coerceIn(0f, 0.9f)
        val r = parts[2].coerceIn(0.1f, 1f)
        val b = parts[3].coerceIn(0.1f, 1f)
        if (r - l < 0.05f || b - t < 0.05f) return null
        return RectF(l, t, r, b)
    }

    fun saveCrop(bookId: String, crop: RectF?) {
        if (crop == null) {
            prefs.edit().remove("$bookId.crop").apply()
        } else {
            prefs.edit()
                .putString(
                    "$bookId.crop",
                    "${crop.left},${crop.top},${crop.right},${crop.bottom}"
                )
                .apply()
        }
    }
}
