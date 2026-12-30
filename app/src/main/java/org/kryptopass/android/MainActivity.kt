package org.kryptopass.android

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.kryptopass.android.platform.Questions
import org.kryptopass.android.platform.withoutOverlays
import org.kryptopass.android.services.Viewfinder
import org.kryptopass.screens.KryptoPassScreens
import org.kryptopass.screens.KryptoPassTheme
import org.kryptopass.settings.SettingsState

/** The window of the app: everything in it is drawn by :screens over the services of [KryptoPassApplication]. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        withoutOverlays()
        val services = (application as KryptoPassApplication).services
        // Born forbidden, and it follows what is on the disk, not what is being chosen.
        allowCaptures(false)
        lifecycleScope.launch { services.keptSettings.map { it.values.privacy.captures }.distinctUntilChanged().collect(::allowCaptures) }
        setContent {
            // Some milliseconds, so that the wrong looks are never seen.
            if (services.keptSettings.collectAsState().value == SettingsState.Loading) return@setContent
            Box(if (Questions.covers(this)) Modifier.focusProperties { onEnter = { cancelFocusChange() } }.clearAndSetSemantics {} else Modifier) {
                KryptoPassScreens(services, { modifier, held, found -> Viewfinder(modifier, held, found) }, onDark = { dark ->
                    val transparent = Color.Transparent.toArgb()
                    val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                    enableEdgeToEdge(style, style)
                    window.isNavigationBarContrastEnforced = false
                })
            }
            KryptoPassTheme(services.settings) { Questions.Host(this) }
        }
    }

    /** Also hides it from the list of recent apps. */
    private fun allowCaptures(allowed: Boolean) {
        if (allowed) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
