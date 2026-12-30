package org.kryptopass.android

import android.app.Application
import android.content.res.Configuration
import org.kryptopass.android.platform.Texts
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.services.AppServices

/** What lives as long as the process: the windows, the sync service and the autofill share it. */
class KryptoPassApplication : Application() {
    internal lateinit var services: AppServices
        private set

    override fun onCreate() {
        super.onCreate()
        Texts.start(resources)
        Windows.watch(this)
        services = AppServices(this).apply { start() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Texts.refresh()
    }
}
