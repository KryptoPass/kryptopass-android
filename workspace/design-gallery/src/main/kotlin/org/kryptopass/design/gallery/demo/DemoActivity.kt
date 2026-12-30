package org.kryptopass.design.gallery.demo

import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlin.math.PI
import kotlin.math.sin
import org.kryptopass.design.*
import org.kryptopass.screens.KryptoPassScreens
import org.kryptopass.screens.KryptoPassTheme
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
        var choosing by mutableStateOf(false)
        val extras = listOf(MenuExtra("Algo va mal", KdeIcons.StateError) { choosing = true }) + Case.entries.map { case -> MenuExtra(case.title, KdeIcons.EmblemWarning) { services.vault.find("Banco")?.let { services.vault.part(it, case) } } } + listOf(
            MenuExtra("Carga corta", KdeIcons.ObjectLocked) { services.access.load(250) },
            MenuExtra("Carga larga", KdeIcons.ObjectLocked) { services.access.load(3_000) },
            MenuExtra("Cortar la conexión", KdeIcons.FolderSync) { services.breakNext() },
            MenuExtra("Ver la bienvenida", KdeIcons.HelpAbout) { services.access.forget() },
            MenuExtra("Repetir pistas", KdeIcons.HelpContextual) { services.settings.change { it.copy(pulledToEnd = 0, pulledToStart = 0) } },
        )
        setContent {
            KryptoPassScreens(services, { modifier, held, found -> Viewfinder(modifier, held) { Picture(services.tools, Modifier.fillMaxSize(), found) } }, onDark = { dark ->
                val transparent = Color.Transparent.toArgb()
                val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(style, style)
                window.isNavigationBarContrastEnforced = false
            }, extras)
            if (choosing) KryptoPassTheme(services.settings) {
                KOptionSheet("Algo va mal", Trouble.entries, null, { it?.title.orEmpty() }, { choosing = false }) { it?.let(services.access::trouble) }
            }
        }
    }
}

/** A tap stands for the camera. */
@Composable
private fun Picture(tools: Tools, modifier: Modifier, found: (String) -> Unit) = Box(modifier.clickable(onClickLabel = "Leer el código") { found("codigo-inventado") }, Alignment.Center) {
    val code = remember { tools.qr("otro dispositivo") } ?: return@Box
    Canvas(Modifier.fillMaxWidth(0.46f).aspectRatio(1f).rotate(-4f)) {
        val margin = size.width * 0.06f
        val cell = (size.width - margin * 2) / code.side
        drawRect(Color.White)
        for (y in 0 until code.side) for (x in 0 until code.side) if (code.dark(x, y)) drawRect(Color.Black, Offset(margin + x * cell, margin + y * cell), Size(cell + 0.5f, cell + 0.5f))
    }
    KText("Demo: toca para leerlo", Modifier.align(Alignment.BottomCenter).padding(Kirigami.Units.largeSpacing), Kirigami.Fonts.smallFont, Color.White.copy(alpha = 0.75f))
}

/** The corners wander while they look for a code, and close on it when they find it. */
@Composable
private fun Viewfinder(modifier: Modifier, seen: Boolean, camera: @Composable () -> Unit) {
    val colors = Kirigami.Theme
    val turn by rememberInfiniteTransition("look").animateFloat(0f, 1f, infiniteRepeatable(tween(3_200, easing = LinearEasing)), "breath")
    val hold by animateFloatAsState(if (seen) 1f else 0f, Kirigami.Motion.elastic(), label = "hold")
    // A camera picture is dark in both themes.
    Box(
        modifier.clip(Kirigami.Shapes.dialog).background(Color(0xFF101214)),
        Alignment.Center,
    ) {
        camera()
        Canvas(Modifier.fillMaxSize()) {
            val breath = sin(turn * 2 * PI.toFloat()) * 5.dp.toPx() * (1 - hold)
            val side = size.width * (0.76f - 0.2f * hold) + breath
            val near = (size.width - side) / 2
            val far = near + side
            val arm = 30.dp.toPx()
            val color = lerp(colors.highlightColor, colors.positiveTextColor, hold.coerceIn(0f, 1f))
            for (x in listOf(near to 1, far to -1)) for (y in listOf(near to 1, far to -1)) {
                val corner = Offset(x.first, y.first)
                drawLine(color, corner, corner + Offset(arm * x.second, 0f), 4.dp.toPx(), StrokeCap.Round)
                drawLine(color, corner, corner + Offset(0f, arm * y.second), 4.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}
