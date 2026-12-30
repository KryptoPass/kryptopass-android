package org.kryptopass.android.platform

import android.app.Activity
import android.os.Build
import android.view.WindowManager

/**
 * For a window that opens over other apps and where a secret is written or a permission is given: it is never captured,
 * whatever the settings say, and nothing drawn on top of it can lead a touch.
 */
internal fun Activity.guard() {
    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    window.decorView.filterTouchesWhenObscured = true
    withoutOverlays()
}

/** Nothing of other apps is drawn on top of it. */
internal fun Activity.withoutOverlays() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window.setHideOverlayWindows(true)
}
