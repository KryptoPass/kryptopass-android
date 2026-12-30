package org.kryptopass.android.platform

import android.content.Context
import android.os.Build
import android.provider.Settings
import org.kryptopass.devices.DeviceName

/** The name the person gave this phone in the system settings, else its model. */
internal fun phoneName(context: Context): String {
    val given = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
    return (DeviceName.of(given.orEmpty()) ?: DeviceName.of(Build.MODEL.orEmpty()))?.text.orEmpty()
}
