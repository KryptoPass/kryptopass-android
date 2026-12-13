package org.kryptopass.android.pairing

import android.content.Context
import android.util.Log
import org.kryptopass.android.BuildConfig

/**
 * Debug-only switch: this phone never dials a peer on its own, it only waits in its LAN
 * listener and relay rooms. Lets a test see the peer dial this phone. A release build ignores it.
 */
internal object DialDebug {
    private const val PREFERENCES = "kryptopass-debug-dial"
    private const val KEY_WAIT_ONLY = "wait_only"

    fun waitOnly(context: Context): Boolean = BuildConfig.DEBUG &&
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(KEY_WAIT_ONLY, false)

    fun setWaitOnly(context: Context, enabled: Boolean): Boolean {
        if (!BuildConfig.DEBUG) return false
        val saved = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_WAIT_ONLY, enabled).commit()
        Log.i("KryptoPassRecovery", "phase=dial_debug wait_only=$enabled saved=$saved")
        return saved
    }
}
