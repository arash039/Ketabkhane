package com.ketab.reader.util

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/**
 * App-level UI language. The chosen tag is stored in shared preferences and
 * applied by wrapping each activity's base context, so the whole UI (strings,
 * layout direction and digits) follows it without a restart of the process.
 */
object AppLocale {

    private const val PREFS = "app_settings"
    private const val KEY = "language"

    const val FARSI = "fa"
    const val ENGLISH = "en"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun current(context: Context): String =
        prefs(context).getString(KEY, FARSI)?.takeIf { it.isNotBlank() } ?: FARSI

    fun isFarsi(context: Context): Boolean = current(context) == FARSI

    fun set(context: Context, tag: String) {
        prefs(context).edit().putString(KEY, tag).apply()
    }

    /** Wraps a base context so its resources use the chosen locale. */
    fun wrap(base: Context): Context {
        val tag = current(base)
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        Fa.usePersian = tag == FARSI
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
