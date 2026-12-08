package com.ketab.reader.data

import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import com.ketab.reader.R

enum class ReaderFont(val id: String, val cssStack: String) {
    VAZIRMATN("vazirmatn", "'Vazirmatn', 'Vazirmatn FD', 'Noto Naskh Arabic', serif"),
    SERIF("serif", "Georgia, 'Noto Serif', 'Noto Naskh Arabic', serif"),
    SANS("sans", "Roboto, 'Noto Sans Arabic', 'Segoe UI', sans-serif");

    companion object {
        fun byId(id: String?): ReaderFont = entries.firstOrNull { it.id == id } ?: VAZIRMATN
    }
}

data class ReadingTheme(
    val id: String,
    @param:StringRes val labelRes: Int,
    @param:ColorInt val bg: Int,
    @param:ColorInt val fg: Int
) {
    val isDark: Boolean get() = ColorUtils.calculateLuminance(bg) < 0.4f
}

object ReadingThemes {
    val PAPER = ReadingTheme("paper", R.string.theme_paper, 0xFFFFFDF8.toInt(), 0xFF26221C.toInt())
    val SEPIA = ReadingTheme("sepia", R.string.theme_sepia, 0xFFF3E8D3.toInt(), 0xFF4A3A26.toInt())
    val GRAY = ReadingTheme("gray", R.string.theme_gray, 0xFFE9E9E6.toInt(), 0xFF232526.toInt())
    val SAGE = ReadingTheme("sage", R.string.theme_sage, 0xFFE3EBE2.toInt(), 0xFF232E27.toInt())
    val DUSK = ReadingTheme("dusk", R.string.theme_dusk, 0xFF2A2C31.toInt(), 0xFFD6D4CE.toInt())

    val NIGHT_BG: Int = 0xFF0B0B0D.toInt()
    val NIGHT_FG: Int = 0xFFE9E5DB.toInt()

    val ALL = listOf(PAPER, SEPIA, GRAY, SAGE, DUSK)

    fun byId(id: String?): ReadingTheme = ALL.firstOrNull { it.id == id } ?: SEPIA
}

data class ReaderStyle(
    val theme: ReadingTheme = ReadingThemes.SEPIA,
    val night: Boolean = false,
    val font: ReaderFont = ReaderFont.VAZIRMATN,
    val fontSize: Int = 18,
    val lineHeight: Float = 1.9f,
    val rtl: Boolean = true
) {
    @get:ColorInt
    val bg: Int get() = if (night) ReadingThemes.NIGHT_BG else theme.bg

    @get:ColorInt
    val fg: Int get() = if (night) ReadingThemes.NIGHT_FG else theme.fg
}
