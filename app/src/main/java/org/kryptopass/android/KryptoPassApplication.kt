package org.kryptopass.android

import android.app.Application
import org.kryptopass.android.security.AndroidSecurityGraph

/** The preview UI starts without touching profile storage or Android Keystore. */
class KryptoPassApplication : Application() {
    val securityGraph: AndroidSecurityGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AndroidSecurityGraph(applicationContext)
    }
}
