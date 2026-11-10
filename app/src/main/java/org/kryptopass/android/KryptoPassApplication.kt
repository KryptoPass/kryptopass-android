package org.kryptopass.android

import android.app.Application
import org.kryptopass.android.security.AndroidSecurityGraph

/** Security dependencies remain lazy; private-key import requires an explicit foreground action. */
class KryptoPassApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        org.kryptopass.android.approval.ApprovalCenter.install(this)
    }

    val securityGraph: AndroidSecurityGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AndroidSecurityGraph(applicationContext)
    }
}
