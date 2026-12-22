package org.kryptopass.android.pairing

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * Android 17 blocks the local network, sockets and mDNS alike, until the person allows it. Earlier
 * versions leave it open and have nothing to ask.
 */
internal object LocalNetworkPermission {
    /** The runtime permission this Android version enforces, or null when it enforces none. */
    fun required(sdk: Int = Build.VERSION.SDK_INT): String? =
        if (sdk >= 37) "android.permission.ACCESS_LOCAL_NETWORK" else null

    fun granted(context: Context): Boolean {
        val permission = required() ?: return true
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
}
