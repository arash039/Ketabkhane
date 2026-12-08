package com.ketab.reader.util

import kotlin.math.roundToInt

/**
 * Helper for Persian (Eastern Arabic) numerals used across the reading UI.
 * Switches to Latin digits when the app language is English.
 */
object Fa {

    private val DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')

    @Volatile
    var usePersian: Boolean = true

    fun digits(value: String): String {
        if (!usePersian) return value
        val sb = StringBuilder(value.length)
        for (ch in value) sb.append(if (ch in '0'..'9') DIGITS[ch - '0'] else ch)
        return sb.toString()
    }

    fun digits(value: Int): String = digits(value.toString())

    fun percent(fraction: Float): String {
        val percent = (fraction.coerceIn(0f, 1f) * 100f).roundToInt()
        return if (usePersian) digits(percent) + "٪" else "$percent%"
    }
}
