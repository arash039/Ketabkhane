package com.ketab.reader.data

import android.content.Context

/**
 * What the shelf cards show, chosen in settings: the book names and the shelf
 * each book belongs to. Stored with the app settings so the library only has
 * to read two flags when it is redrawn.
 */
object LibraryDisplay {

    private const val PREFS = "app_settings"
    private const val KEY_TITLES = "show_titles"
    private const val KEY_FOLDERS = "show_folders"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun showTitles(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TITLES, true)

    fun showFolders(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FOLDERS, false)

    fun setShowTitles(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_TITLES, value).apply()
    }

    fun setShowFolders(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_FOLDERS, value).apply()
    }
}
