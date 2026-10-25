package org.kryptopass.android.ui

import android.content.Context
import androidx.core.content.edit

/** Only display choices are persisted here; never vault content or editor drafts. */
internal object AppearancePreferences {
    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("kp_display_prefs", Context.MODE_PRIVATE)

    fun theme(context: Context): Int = preferences(context).getInt("theme", 0).takeIf { it in 0..2 } ?: 0

    fun dynamicColors(context: Context): Boolean = preferences(context).getBoolean("dynamic_colors", true)

    fun save(context: Context, theme: Int, dynamicColors: Boolean) {
        preferences(context).edit {
            putInt("theme", theme)
            putBoolean("dynamic_colors", dynamicColors)
        }
    }
}
