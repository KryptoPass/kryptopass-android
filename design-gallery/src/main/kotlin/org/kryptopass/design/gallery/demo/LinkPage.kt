package org.kryptopass.design.gallery.demo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

private enum class Step { Scan, Own, Joining, Compare, Refused, Done }

private class Symbol(val drawing: String, val name: String)

/** The protocol compares seven, so there are seven dots between the devices too. */
private val symbols = listOf(
    Symbol("🐶", "Perro"), Symbol("🦄", "Unicornio"), Symbol("🐘", "Elefante"), Symbol("🐼", "Panda"),
    Symbol("🐧", "Pingüino"), Symbol("🐢", "Tortuga"), Symbol("🐱", "Gato"),
)

/** From the code to a linked device, without leaving the page. Nothing connects here: a tap on the picture stands for the camera. */
@Composable
internal fun LinkPage(demo: Demo, scope: CoroutineScope, avatar: @Composable (Int) -> Modifier, back: () -> Unit) {
    val haptics = rememberKHaptics()
    var step by remember { mutableStateOf(Step.Scan) }
    var typing by remember { mutableStateOf(false) }
    // Whoever shows the code is joined by another phone; whoever reads it, by a computer.
    var phone by remember { mutableStateOf(false) }
    val id = remember { (demo.devices.maxOfOrNull { it.id } ?: -1) + 1 }
    val leave = { if (step == Step.Own) step = Step.Scan else back() }
    BackHandler(step == Step.Own) { step = Step.Scan }
    LaunchedEffect(step) {
        when (step) {
            Step.Joining -> { delay(2_600); step = Step.Compare }
            Step.Done -> haptics.confirm()
            Step.Refused -> haptics.reject()
            else -> Unit
        }
    }
    KScaffold(
        topBar = { SyncHeader(demo.sync, interrupts = false) { KTopBar(if (step == Step.Own) "Mi código" else "Vincular", backLabel = "Volver", onBack = leave) } },
        notifications = demo.notifications,
    ) { padding ->
        AnimatedContent(
            step.coerceAtMost(Step.Joining), Modifier.fillMaxSize().padding(padding), label = "part",
            transitionSpec = { fadeIn(Kirigami.Motion.medium()) + scaleIn(Kirigami.Motion.slow(), 0.92f) togetherWith fadeOut(Kirigami.Motion.color()) },
        ) { part ->
            when (part) {
                Step.Scan -> Scanning({ phone = false; step = Step.Joining }, { typing = true }) { step = Step.Own }
                Step.Own -> OwnCode { phone = true; step = Step.Joining }
                else -> Joined(demo, scope, step, demo.devices.firstOrNull { it.id == id }, if (phone) KdeIcons.Smartphone else KdeIcons.Computer, avatar(id), back) { next ->
                    if (next == Step.Done) demo.devices += Device(
                        id, if (phone) "Móvil de Julia" else "PC del trabajo", if (phone) KdeIcons.Smartphone else KdeIcons.Computer, "Por la red de casa", System.currentTimeMillis(),
                        syncs = false, hasKey = false, fingerprint = "6666 7777 8888 9999 AAAA BBBB",
                    )
                    step = next
                }
            }
        }
    }
    if (typing) CodeSheet({ typing = false }) { typing = false; phone = false; step = Step.Joining }
}

@Composable
private fun Scanning(found: () -> Unit, type: () -> Unit, show: () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
) {
    var seen by remember { mutableStateOf(false) }
    LaunchedEffect(seen) { if (seen) { delay(650); found() } }
    KText("En el otro dispositivo, abre KryptoPass y elige Vincular dispositivo.", align = TextAlign.Center)
    Viewfinder(seen) { seen = true }
    KFormCard {
        KListItem("Escribir el código", onClick = type, leading = { KIcon(KdeIcons.DocumentEdit, null) }, trailing = { KIcon(KdeIcons.GoNext, null) })
        KSeparator()
        KListItem("Mostrar mi código", subtitle = "Para vincular otro teléfono", onClick = show, leading = { KIcon(KdeIcons.ViewBarcodeQr, null) }, trailing = { KIcon(KdeIcons.GoNext, null) })
    }
}

/** The corners wander while they look for a code, and close on it when they find it. */
@Composable
private fun Viewfinder(seen: Boolean, tap: () -> Unit) {
    val colors = Kirigami.Theme
    val turn by rememberInfiniteTransition("look").animateFloat(0f, 1f, infiniteRepeatable(tween(3_200, easing = LinearEasing)), "breath")
    val hold by animateFloatAsState(if (seen) 1f else 0f, Kirigami.Motion.elastic(), label = "hold")
    // A camera picture is dark in both themes.
    Box(
        Modifier.widthIn(max = 340.dp).fillMaxWidth().aspectRatio(1f).clip(Kirigami.Shapes.dialog).background(Color(0xFF101214))
            .clickable(enabled = !seen, onClickLabel = "Leer el código", onClick = tap),
        Alignment.Center,
    ) {
        InventedCode(Modifier.fillMaxWidth(0.46f).graphicsLayer { rotationZ = -4f * (1 - hold); alpha = 0.55f + 0.45f * hold.coerceIn(0f, 1f) })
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
        KText("Demo: toca para leerlo", Modifier.align(Alignment.BottomCenter).padding(Kirigami.Units.largeSpacing), Kirigami.Fonts.smallFont, Color.White.copy(alpha = 0.75f))
    }
}

/** It looks like a QR code and says nothing. Dark on white in both themes, or cameras would not read a real one. */
@Composable
internal fun InventedCode(modifier: Modifier = Modifier) {
    val cells = remember { Random(7).let { random -> List(CELLS * CELLS) { random.nextBoolean() } } }
    Canvas(modifier.aspectRatio(1f).clip(Kirigami.Shapes.card).background(Color.White).padding(10.dp)) {
        val cell = size.width / CELLS
        fun square(x: Int, y: Int, side: Int, color: Color) = drawRect(color, Offset(x * cell, y * cell), Size(side * cell + 0.5f, side * cell + 0.5f))
        cells.forEachIndexed { index, dark -> if (dark) square(index % CELLS, index / CELLS, 1, Color.Black) }
        for ((x, y) in listOf(0 to 0, CELLS - 7 to 0, 0 to CELLS - 7)) {
            square((x - 1).coerceAtLeast(0), (y - 1).coerceAtLeast(0), 8, Color.White)
            square(x, y, 7, Color.Black); square(x + 1, y + 1, 5, Color.White); square(x + 2, y + 2, 3, Color.Black)
        }
    }
}

private const val CELLS = 25

@Composable
private fun OwnCode(read: () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
) {
    KText("Léelo desde Vincular en el otro teléfono.", align = TextAlign.Center)
    InventedCode(Modifier.widthIn(max = 340.dp).fillMaxWidth().clickable(onClickLabel = "Leer el código", onClick = read))
    KText("Demo: toca el código, como si el otro lo leyera", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
}

@Composable
private fun CodeSheet(close: () -> Unit, join: () -> Unit) = KSheet(close, title = "Escribir el código") {
    var code by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf(false) }
    val form = rememberKFormState()
    KForm({ checked = true; if (code.isNotBlank()) join() }, Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), form) {
        KTextField(code, { code = it }, "Código", error = if (checked && code.isBlank()) "Cópialo del otro dispositivo" else null, monospace = true, autoCorrect = false)
        KButton("Conectar", form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
    }
}

/** Both devices stay in sight all the way, and what is between them tells how it goes. */
@Composable
private fun Joined(demo: Demo, scope: CoroutineScope, step: Step, device: Device?, icon: KdeIcon, avatar: Modifier, leave: () -> Unit, go: (Step) -> Unit) = Column(Modifier.fillMaxSize()) {
    var shown by remember { mutableIntStateOf(0) }
    LaunchedEffect(step) { if (step == Step.Compare) { shown = 0; repeat(symbols.size) { delay(130); shown++ } } }
    Column(
        Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(Kirigami.Units.gridUnit))
        Bond(step, icon, avatar)
        AnimatedContent(
            step, label = "words", contentAlignment = Alignment.TopCenter,
            transitionSpec = { slideInVertically(Kirigami.Motion.slow()) { it / 8 } + fadeIn(Kirigami.Motion.medium()) togetherWith fadeOut(Kirigami.Motion.color()) },
        ) { at ->
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally) {
                val (title, text) = when (at) {
                    Step.Compare -> "¿Son iguales?" to "Mira el otro dispositivo: los mismos siete, en el mismo orden."
                    Step.Refused -> "No se ha vinculado" to "Alguien podría estar en medio de la conexión. Inténtalo con un código nuevo."
                    Step.Done -> "${device?.name.orEmpty()}, vinculado" to null
                    else -> "Conectando" to null
                }
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally) {
                    KHeading(title, level = 1, primary = true)
                    if (text != null) KText(text, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
                }
                if (at == Step.Compare) Symbols(shown)
                if (at == Step.Done && device != null) KFormCard { Sharing(demo, device, scope) }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        when (step) {
            Step.Compare -> {
                // Nobody can compare what is not there yet.
                val ready = shown == symbols.size
                KButton("No", { go(Step.Refused) }, Modifier.weight(1f), enabled = ready)
                KButton("Son iguales", { demo.identify("Vincular dispositivo") { go(Step.Done) } }, Modifier.weight(1f), style = KButtonStyle.Primary, enabled = ready)
            }
            Step.Refused -> KButton("Intentar de nuevo", { go(Step.Scan) }, Modifier.weight(1f), style = KButtonStyle.Primary)
            Step.Done -> KButton("Listo", leave, Modifier.weight(1f), style = KButtonStyle.Primary)
            else -> KButton("Cancelar", { go(Step.Scan) }, Modifier.weight(1f))
        }
    }
}

/** Two devices and seven dots: they run while it connects, wait lit for the answer, and are gone once the two touch. */
@Composable
private fun Bond(step: Step, icon: KdeIcon, avatar: Modifier) {
    val colors = Kirigami.Theme
    val haste by animateFloatAsState(if (step == Step.Joining) 1f else 0f, Kirigami.Motion.medium(), label = "haste")
    val lit by animateFloatAsState(if (step == Step.Refused) 0f else 1f, Kirigami.Motion.medium(), label = "lit")
    val gap by animateDpAsState(when (step) { Step.Done -> 0.dp; Step.Refused -> 168.dp; else -> 128.dp }, Kirigami.Motion.elastic(), label = "gap")
    val turn by rememberInfiniteTransition("bond").animateFloat(0f, 1f, infiniteRepeatable(tween(1_500, easing = LinearEasing)), "turn")
    Box(Modifier.height(80.dp), Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KAvatar(null, KdeIcons.Smartphone, size = 64.dp)
            Canvas(Modifier.width(gap.coerceAtLeast(0.dp)).height(24.dp)) {
                val dots = symbols.size
                for (index in 0 until dots) {
                    val place = (index + 0.5f) / dots
                    val wave = 0.5f + 0.5f * sin((place - turn) * 2 * PI.toFloat())
                    val radius = (2.dp + 2.dp * (1 - haste + haste * wave)).toPx() * (size.width / 128.dp.toPx()).coerceAtMost(1f)
                    val color = lerp(colors.separatorColor, colors.highlightColor, lit * (1 - haste * (1 - wave)))
                    drawCircle(color, radius, Offset(size.width * place, size.height / 2 - 3.dp.toPx() * wave * haste))
                }
            }
            KAvatar(null, icon, avatar, 64.dp)
        }
        if (step == Step.Done) {
            // It lands when the two devices meet, not before.
            val size = remember { Animatable(0f) }
            LaunchedEffect(Unit) { delay(180); size.animateTo(1f, Kirigami.Motion.elastic()) }
            KIcon(KdeIcons.EmblemSuccess, null, Modifier.graphicsLayer { scaleX = size.value; scaleY = size.value }, 32.dp)
        }
    }
}

@Composable
private fun Symbols(shown: Int) = Column(verticalArrangement = Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
    // Four and three: seven in one row would be too small to compare at a glance.
    symbols.withIndex().chunked(4).forEach { row ->
        Row(Modifier.fillMaxWidth(), Arrangement.Center) {
            row.forEach { (index, symbol) ->
                val there by animateFloatAsState(if (index < shown) 1f else 0f, Kirigami.Motion.elastic(), label = "symbol")
                Column(
                    Modifier.weight(1f, fill = false).widthIn(min = 80.dp).clearAndSetSemantics { contentDescription = "${index + 1}, ${symbol.name}" }
                        .graphicsLayer { alpha = there.coerceIn(0f, 1f); scaleX = 0.3f + 0.7f * there; scaleY = scaleX; translationY = -48.dp.toPx() * (1 - there) },
                    Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally,
                ) {
                    KText(symbol.drawing, style = Kirigami.Fonts.defaultFont.copy(fontSize = 44.sp, lineHeight = 54.sp))
                    KText(symbol.name, style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, maxLines = 1)
                }
            }
        }
    }
}
