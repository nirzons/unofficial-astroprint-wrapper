package io.github.unofficial.cloud3dwrapper

import android.content.Context
import android.content.SharedPreferences

/**
 * Persisted user preferences for the unofficial WebView wrapper shell.
 */
class AppPreferences(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var isDarkTheme: Boolean
        get() = prefs.getBoolean(KEY_IS_DARK_THEME, true)
        set(value) = prefs.edit().putBoolean(KEY_IS_DARK_THEME, value).apply()

    var keepScreenOnMonitor: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON_MONITOR, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON_MONITOR, value).apply()

    var hasAcceptedDisclaimer: Boolean
        get() = prefs.getBoolean(KEY_HAS_ACCEPTED_DISCLAIMER, false)
        set(value) = prefs.edit().putBoolean(KEY_HAS_ACCEPTED_DISCLAIMER, value).apply()

    companion object {
        private const val PREFS_NAME = "cloud3d_wrapper_prefs"
        private const val KEY_IS_DARK_THEME = "is_dark_theme"
        private const val KEY_KEEP_SCREEN_ON_MONITOR = "keep_screen_on_monitor"
        private const val KEY_HAS_ACCEPTED_DISCLAIMER = "has_accepted_disclaimer"
    }
}
