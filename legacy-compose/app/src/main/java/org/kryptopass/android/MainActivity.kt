package org.kryptopass.android

import android.os.Bundle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.color.DynamicColors
import org.kryptopass.android.databinding.ActivityMainBinding
import org.kryptopass.android.ui.KryptoPassApp
import org.kryptopass.android.ui.Page
import org.kryptopass.android.ui.UiRoute

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.updatePadding(left = bars.left, top = bars.top, right = bars.right, bottom = bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        binding.composeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val page = if (BuildConfig.DEBUG) Page.entries.firstOrNull {
                    it.name == intent.getStringExtra("preview.page")
                } ?: Page.VAULT else Page.VAULT
                KryptoPassApp(initialRoute = UiRoute(page,
                    if (BuildConfig.DEBUG) intent.getStringExtra("preview.reference") ?: "mail" else "mail",
                    if (BuildConfig.DEBUG) intent.getStringExtra("preview.context") ?: "login" else "login"))
            }
        }
    }
}
