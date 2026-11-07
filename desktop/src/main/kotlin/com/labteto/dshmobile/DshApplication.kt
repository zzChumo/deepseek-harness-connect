package com.labteto.dshmobile

import android.content.Context

/**
 * Desktop counterpart of the Android Application class.
 *
 * The only thing the shared sources ask of it is the theme mirror that has to be readable before
 * composition starts (DataStore is coroutine-only). On Windows the same key/value is read and
 * written through the desktop Context's file-backed preferences.
 */
object DshApplication {
    private const val UI_PREFS = "ui_prefs"
    private const val KEY_THEME = "theme_preference"

    fun storedThemePreference(context: Context): String? =
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE).getString(KEY_THEME, null)

    fun storeThemePreference(context: Context, themePreference: String) {
        context.getSharedPreferences(UI_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, themePreference)
            .apply()
    }
}
