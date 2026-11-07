package org.kryptopass.android

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.color.DynamicColors
import org.kryptopass.android.ui.KryptoPassApp
import org.kryptopass.android.ui.DeviceBackendBridgeProvider
import org.kryptopass.android.ui.Page
import org.kryptopass.android.ui.UiRoute

class MainActivity : AppCompatActivity() {
    override fun onStart() {
        super.onStart()
        DeviceBackendBridgeProvider.get(applicationContext)?.resumeConnections()
        org.kryptopass.android.pairing.HostingService.applyChoice(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val page = Page.entries.firstOrNull { it.name == intent.getStringExtra("preview.page") } ?: Page.VAULT
        val reference = intent.getStringExtra("preview.reference").orEmpty()
        val context = intent.getStringExtra("preview.context").orEmpty()

        setContent {
            KryptoPassApp(initialRoute = UiRoute(page, reference = reference, context = context))
        }
    }
}
