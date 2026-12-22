package org.kryptopass.android

import android.app.Application
import org.kryptopass.android.core.SharedCore

/** Process-wide setup; private-key import requires an explicit foreground action. */
class KryptoPassApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        org.kryptopass.android.approval.ApprovalCenter.install(this)
        SharedCore.start(debug = BuildConfig.DEBUG)
    }
}
