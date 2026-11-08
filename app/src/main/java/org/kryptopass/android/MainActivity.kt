package org.kryptopass.android

import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.DynamicColors
import org.kryptopass.android.ui.KryptoPassApp
import org.kryptopass.android.ui.DeviceBackendBridgeProvider
import org.kryptopass.android.ui.Page
import org.kryptopass.android.ui.UiRoute
import org.kryptopass.android.security.ScreenCapturePreferences

class MainActivity : AppCompatActivity() {
    private val screenCaptureListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ScreenCapturePreferences.KEY_ALLOW_SCREENSHOTS) {
            ScreenCapturePreferences.applyToWindow(this, window)
        }
    }

    override fun onStart() {
        super.onStart()
        DeviceBackendBridgeProvider.get(applicationContext)?.resumeConnections()
        org.kryptopass.android.pairing.HostingService.applyChoice(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ScreenCapturePreferences.applyToWindow(this, window)
        ScreenCapturePreferences.preferences(this).registerOnSharedPreferenceChangeListener(screenCaptureListener)

        val page = Page.entries.firstOrNull { it.name == intent.getStringExtra("preview.page") } ?: Page.VAULT
        val reference = intent.getStringExtra("preview.reference").orEmpty()
        val context = intent.getStringExtra("preview.context").orEmpty()

        setContent {
            KryptoPassApp(initialRoute = UiRoute(page, reference = reference, context = context))
        }
    }

    override fun onDestroy() {
        ScreenCapturePreferences.preferences(this).unregisterOnSharedPreferenceChangeListener(screenCaptureListener)
        super.onDestroy()
    }
}
