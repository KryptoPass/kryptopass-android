package org.kryptopass.android

import android.os.Bundle
import android.content.res.Configuration
import android.content.res.Resources
import android.app.UiModeManager
import org.qtproject.qt.android.bindings.QtActivity

class MainActivity : QtActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        KotlinBackend.initialize(assets.open("preview.json").bufferedReader().use { it.readText() })
        KotlinBackend.updateSystemDark(systemDark())
        super.onCreate(savedInstanceState)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        KotlinBackend.updateSystemDark(systemDark())
        super.onConfigurationChanged(newConfig)
    }

    private fun systemDark(): Boolean = when ((getSystemService(UI_MODE_SERVICE) as UiModeManager).nightMode) {
        UiModeManager.MODE_NIGHT_YES -> true
        UiModeManager.MODE_NIGHT_NO -> false
        else -> Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
}
