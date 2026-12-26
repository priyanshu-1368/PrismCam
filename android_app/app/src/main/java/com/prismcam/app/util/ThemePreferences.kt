package com.prismcam.app.util

import android.content.Context
import com.prismcam.app.model.PrismThemeId

/**
 * Isolated synchronous persistence for the user's selected PrismCam theme.
 *
 * Stored in its own SharedPreferences file ("prismcam_theme_prefs") completely separate from
 * stream/camera settings so service restarts, Reset Settings, or fast process kills can NEVER
 * revert the theme back to Prism Lime.
 */
object ThemePreferences {
    private const val PREFS_NAME = "prismcam_theme_prefs"
    private const val KEY_SELECTED_THEME_ID = "selected_theme_id"

    fun loadTheme(context: Context): PrismThemeId {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SELECTED_THEME_ID, null)
        return PrismThemeId.fromNameOrNull(raw) ?: PrismThemeId.PRISM_LIME
    }

    /** Synchronously commits theme selection to disk so it survives immediate force-stop / swipe kill. */
    fun saveTheme(context: Context, themeId: PrismThemeId): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.edit()
            .putString(KEY_SELECTED_THEME_ID, themeId.name)
            .commit()
    }
}
