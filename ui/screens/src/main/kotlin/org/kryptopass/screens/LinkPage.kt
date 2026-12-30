package org.kryptopass.screens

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
import androidx.compose.ui.res.stringResource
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
import kotlinx.coroutines.delay
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

internal enum class Step { Scan, Own, Joining, Compare, Refused, Failed, Done }

private val Linking.State.step get() = when (this) {
    Linking.State.Idle -> Step.Scan
    is Linking.State.Showing -> Step.Own
    is Linking.State.Joining -> Step.Joining
    is Linking.State.Comparing -> Step.Compare
    is Linking.State.Refused -> Step.Refused
    is Linking.State.Failed -> Step.Failed
    is Linking.State.Linked -> Step.Done
}

private val Linking.State.kind get() = when (this) {
    is Linking.State.Joining -> kind
    is Linking.State.Comparing -> kind
    is Linking.State.Refused -> kind
    is Linking.State.Failed -> kind
    is Linking.State.Linked -> kind
    else -> null
}

/** From the code to a linked device, without leaving the page.
 * @param linked goes on somewhere else with the new device, instead of asking here what to share. */
@Composable
internal fun LinkPage(app: Shell, avatar: @Composable (DeviceId) -> Modifier, back: () -> Unit, linked: ((Device) -> Unit)? = null) {
    val linking = app.linking
    val state by linking.state.collectAsState()
    val devices by app.devices.linked.collectAsState()
    val step = state.step
    var typing by remember { mutableStateOf(false) }
    val device = (state as? Linking.State.Linked)?.let { now -> devices.firstOrNull { it.id == now.device } }
    val leave = { if (step == Step.Own) linking.cancel() else back() }
    BackHandler(step == Step.Own) { linking.cancel() }
    // Whoever leaves does not want to go on being offered, nor to find the last link here the next time.
    DisposableEffect(linking) { onDispose { linking.cancel() } }
    LaunchedEffect(step, device != null) {
        when (step) {
            Step.Done -> if (device != null) { app.haptics.confirm(); if (linked != null) { delay(1_100); linked(device) } }
            Step.Refused, Step.Failed -> app.haptics.reject()
            else -> Unit
        }
    }
    // While it goes away, the drawing keeps the last device it had.
    var kind by remember { mutableStateOf(DeviceKind.Computer) }
    state.kind?.let { kind = it }
    KScaffold(
        topBar = { SyncHeader(app, interrupts = false) { KTopBar(if (step == Step.Own) stringResource(R.string.ui_link_own_code) else stringResource(R.string.ui_link), backLabel = stringResource(R.string.ui_back), onBack = leave) } },
        notifications = app.notifications,
    ) { padding ->
        AnimatedContent(
            step.coerceAtMost(Step.Joining), Modifier.fillMaxSize().padding(padding), label = "part",
            transitionSpec = { fadeIn(Kirigami.Motion.medium()) + scaleIn(Kirigami.Motion.slow(), 0.92f) togetherWith fadeOut(Kirigami.Motion.color()) },
        ) { part ->
            when (part) {
                Step.Scan -> Scanning(app, { typing = true }) { app.ask(linking::show) }
                Step.Own -> OwnCode(app, (state as? Linking.State.Showing)?.code)
                else -> Joined(app, step, (state as? Linking.State.Comparing)?.symbols.orEmpty(), (state as? Linking.State.Failed)?.reason, device, kind.icon, device?.let { avatar(it.id) } ?: Modifier, back.takeIf { linked == null })
            }
        }
    }
    if (typing) KTextSheet(stringResource(R.string.ui_link_type_code), stringResource(R.string.ui_code), stringResource(R.string.ui_connect), stringResource(R.string.ui_link_type_code_missing), { typing = false }, { code -> app.ask({ linking.read(code) }) }, monospace = true)
}

@Composable
private fun Scanning(app: Shell, type: () -> Unit, show: () -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
) {
    var seen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(seen) { seen?.let { code -> app.ask({ app.linking.read(code) }, failed = { seen = null; app.say(it) }) } }
    KText(stringResource(R.string.ui_link_scan_text), align = TextAlign.Center)
    app.camera(Modifier.widthIn(max = 340.dp).fillMaxWidth().aspectRatio(1f), seen != null) { if (seen == null) seen = it }
    KFormCard {
        KNavigationItem(stringResource(R.string.ui_link_type_code), type, icon = KdeIcons.DocumentEdit)
        KSeparator()
        KNavigationItem(stringResource(R.string.ui_link_show_code), show, subtitle = stringResource(R.string.ui_link_show_code_text), icon = KdeIcons.ViewBarcodeQr)
    }
}

/** Dark on white in both themes, or cameras would not read it. */
@Composable
internal fun Code(code: QrCode, modifier: Modifier = Modifier, name: String = stringResource(R.string.ui_qr_code)) = Canvas(
    modifier.aspectRatio(1f).clip(Kirigami.Shapes.card).background(Color.White).padding(10.dp).semantics { contentDescription = name },
) {
    val cell = size.width / code.side
    // A little over its place, so that no thin line is left between two squares.
    for (y in 0 until code.side) for (x in 0 until code.side) if (code.dark(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
}

@Composable
private fun OwnCode(app: Shell, code: String?) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit), Alignment.CenterHorizontally,
) {
    // It goes away with the last code it had.
    var last by remember { mutableStateOf(code) }
    if (code != null) last = code
    KText(stringResource(R.string.ui_link_read_code), align = TextAlign.Center)
    last?.let { text ->
        remember(text) { app.tools.qr(text) }?.let { Code(it, Modifier.widthIn(max = 340.dp).fillMaxWidth()) }
        KFormCard { KListItem(stringResource(R.string.ui_link_copy_code), onClick = { app.copy(text) }, leading = { KIcon(KdeIcons.EditCopy, null) }) }
    }
}

/** Both devices stay in sight all the way, and what is between them tells how it goes. */
@Composable
private fun Joined(app: Shell, step: Step, compared: List<Linking.Symbol>, problem: String?, device: Device?, icon: KdeIcon, avatar: Modifier, leave: (() -> Unit)?) = Column(Modifier.fillMaxSize()) {
    var shown by remember { mutableIntStateOf(0) }
    // They fade out once they are answered, so they are still needed.
    var symbols by remember { mutableStateOf(compared) }
    if (compared.isNotEmpty()) symbols = compared
    var reason by remember { mutableStateOf(problem) }
    if (problem != null) reason = problem
    val restart = app.linking::cancel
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
                    Step.Compare -> stringResource(R.string.ui_link_compare) to stringResource(R.string.ui_link_compare_text)
                    Step.Refused -> stringResource(R.string.ui_link_refused) to stringResource(R.string.ui_link_refused_text)
                    Step.Failed -> stringResource(R.string.ui_link_failed) to reason
                    Step.Done -> stringResource(R.string.ui_link_done, device?.name.orEmpty()) to null
                    else -> stringResource(R.string.ui_link_connecting) to null
                }
                Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally) {
                    KHeading(title, level = 1, primary = true)
                    if (text != null) KText(text, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
                }
                if (at == Step.Compare) Symbols(symbols, shown)
                if (at == Step.Done && device != null && leave != null) KFormCard { Sharing(app, device) }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        when (step) {
            Step.Compare -> {
                // Nobody can compare what is not there yet.
                val ready = shown == symbols.size
                KButton(stringResource(R.string.ui_no), { app.ask({ app.linking.answer(false) }) }, Modifier.weight(1f), enabled = ready)
                KButton(stringResource(R.string.ui_link_same), { app.ask({ app.linking.answer(true) }) }, Modifier.weight(1f), style = KButtonStyle.Primary, enabled = ready)
            }
            Step.Refused, Step.Failed -> KButton(stringResource(R.string.ui_try_again), restart, Modifier.weight(1f), style = KButtonStyle.Primary)
            Step.Done -> if (leave != null) KButton(stringResource(R.string.ui_done), leave, Modifier.weight(1f), style = KButtonStyle.Primary)
            else -> KButton(stringResource(R.string.ui_cancel), restart, Modifier.weight(1f))
        }
    }
}

/** The protocol compares seven symbols, so there are seven dots between the devices too. */
private const val DOTS = 7

/** Two devices and seven dots: they run while it connects, wait lit for the answer, and are gone once the two touch. */
@Composable
internal fun Bond(step: Step, icon: KdeIcon, avatar: Modifier) {
    val colors = Kirigami.Theme
    val haste by animateFloatAsState(if (step == Step.Joining) 1f else 0f, Kirigami.Motion.medium(), label = "haste")
    val lit by animateFloatAsState(if (step == Step.Refused || step == Step.Failed) 0f else 1f, Kirigami.Motion.medium(), label = "lit")
    val gap by animateDpAsState(when (step) { Step.Done -> 0.dp; Step.Refused, Step.Failed -> 168.dp; else -> 128.dp }, Kirigami.Motion.elastic(), label = "gap")
    val turn by rememberInfiniteTransition("bond").animateFloat(0f, 1f, infiniteRepeatable(tween(1_500, easing = LinearEasing)), "turn")
    Box(Modifier.height(80.dp), Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            KAvatar(null, KdeIcons.Smartphone, size = 64.dp)
            Canvas(Modifier.width(gap.coerceAtLeast(0.dp)).height(24.dp)) {
                val dots = DOTS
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
private fun Symbols(symbols: List<Linking.Symbol>, shown: Int) = Column(verticalArrangement = Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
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
