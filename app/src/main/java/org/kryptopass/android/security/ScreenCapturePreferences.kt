package org.kryptopass.android.security

import android.content.Context
import android.view.Window
import android.view.WindowManager

/** A local display preference; screen capture stays blocked until explicitly allowed. */
internal object ScreenCapturePreferences {
    const val KEY_ALLOW_SCREENSHOTS = "allow_screenshots"

    fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("kp_security_prefs", Context.MODE_PRIVATE)

    fun isAllowed(context: Context): Boolean =
        preferences(context).getBoolean(KEY_ALLOW_SCREENSHOTS, false)

    fun setAllowed(context: Context, allowed: Boolean) {
        preferences(context).edit().putBoolean(KEY_ALLOW_SCREENSHOTS, allowed).apply()
    }

    fun applyToWindow(context: Context, window: Window) {
        if (isAllowed(context)) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
