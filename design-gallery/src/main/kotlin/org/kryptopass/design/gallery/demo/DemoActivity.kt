package org.kryptopass.design.gallery.demo

import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import org.kryptopass.design.*
import org.kryptopass.screens.KryptoPassScreens
import org.kryptopass.screens.MenuExtra
import org.kryptopass.screens.api.*

/** The screens of `:screens` with invented accounts. `--ez dark true` starts it dark; `--ez mute true` leaves the clipboard
 * alone, does not ask for the finger and starts open; with `--ez locked true`, closed.
 * `--ez welcome true` starts it as the first time. */
class DemoActivity : ComponentActivity() {
    /** Only on a virtual display: the task remembers how it was started, and the person may open it later on the phone. */
    private val mute get() = intent.getBooleanExtra("mute", false) && display?.displayId != Display.DEFAULT_DISPLAY
    private val services by lazy {
        val start = when {
            intent.getBooleanExtra("welcome", false) -> Access.State.Missing
            intent.getBooleanExtra("locked", !mute) -> Access.State.Closed
            else -> Access.State.Open
        }
        DemoServices(this, lifecycleScope, { mute }, start).apply {
            if (intent.hasExtra("dark")) settings.change { it.copy(looks = if (intent.getBooleanExtra("dark", false)) Looks.Dark else Looks.Light) }
            if (start == Access.State.Missing) settings.change { it.copy(finger = false) }
        }
    }

    override fun onResume() { super.onResume(); services.access.resumed(true) }
    override fun onPause() { super.onPause(); services.access.resumed(false) }
    override fun onStop() { super.onStop(); services.access.stopped() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = Case.entries.map { case -> MenuExtra(case.title, KdeIcons.EmblemWarning) { services.vault.find("Banco")?.let { services.vault.part(it, case) } } } + listOf(
            MenuExtra("Carga corta", KdeIcons.ObjectLocked) { services.access.load(250) },
            MenuExtra("Carga larga", KdeIcons.ObjectLocked) { services.access.load(3_000) },
            MenuExtra("Cortar la conexión", KdeIcons.FolderSync) { services.breakNext() },
            MenuExtra("Ver la bienvenida", KdeIcons.HelpAbout) { services.access.forget() },
            MenuExtra("Repetir pistas", KdeIcons.HelpContextual) { services.settings.change { it.copy(pulledToEnd = 0, pulledToStart = 0) } },
        )
        setContent {
            KryptoPassScreens(services, { modifier, found -> Picture(services.tools, modifier, found) }, onDark = { dark ->
                val transparent = Color.Transparent.toArgb()
                val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(style, style)
                window.isNavigationBarContrastEnforced = false
            }, extras)
        }
    }
}

/** A tap stands for the camera. */
@Composable
private fun Picture(tools: Tools, modifier: Modifier, found: (String) -> Unit) = Box(modifier.clickable(onClickLabel = "Leer el código") { found("codigo-inventado") }, Alignment.Center) {
    val code = remember { tools.qr("otro dispositivo") }
    Canvas(Modifier.fillMaxWidth(0.46f).aspectRatio(1f).rotate(-4f)) {
        val margin = size.width * 0.06f
        val cell = (size.width - margin * 2) / code.side
        drawRect(Color.White)
        for (y in 0 until code.side) for (x in 0 until code.side) if (code.dark(x, y)) drawRect(Color.Black, Offset(margin + x * cell, margin + y * cell), Size(cell + 0.5f, cell + 0.5f))
    }
    KText("Demo: toca para leerlo", Modifier.align(Alignment.BottomCenter).padding(Kirigami.Units.largeSpacing), Kirigami.Fonts.smallFont, Color.White.copy(alpha = 0.75f))
}
