package org.kryptopass.design.gallery.demo

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** Whether the vault can be seen. It lives in the activity, which closes it when the person leaves. */
@Stable
internal class Lock(closed: Boolean) {
    /** Nothing of the vault is even composed while it is closed. */
    var closed by mutableStateOf(closed)
        private set
    /** The padlock is open and the vault is coming out of it. */
    var opening by mutableStateOf(false)
        private set
    var resumed by mutableStateOf(false)
    /** The finger was already asked for, since it closed. */
    var asked by mutableStateOf(false)
    /** The prompt of the system is in front: its PIN page counts as leaving, and must not close anything. */
    private var prompting = false
    private var left = false
    private val out = Animatable(if (closed) 0f else 1f)
    private var body = Rect.Zero
    private var way: Job? = null

    /** The page of the padlock stays underneath until the vault covers it. */
    val covered get() = !closed && !opening

    fun close() {
        if (prompting) { left = true; return }
        way?.cancel()
        closed = true; opening = false; asked = false
    }

    fun promptOpened() { prompting = true; left = false }

    fun promptClosed(done: Boolean, scope: CoroutineScope) {
        prompting = false
        // Without an answer, whoever went away may have gone for good: coming back from the PIN page takes a moment.
        if (left && !done) scope.launch { delay(700); if (!resumed) close() }
        left = false
    }

    fun open(scope: CoroutineScope) {
        if (opening || !closed) return
        opening = true
        way = scope.launch {
            out.snapTo(0f)
            // The shackle goes first.
            delay(280)
            closed = false
            // Drawing the vault for the first time takes longer than a frame, and would eat the movement.
            repeat(3) { withFrameNanos {} }
            out.animateTo(1f, Kirigami.Motion.slow())
            opening = false
        }
    }

    fun placed(body: Rect) { this.body = body }

    /** The vault grows from the body of the padlock until it fills the screen. */
    fun Modifier.comingOut() = graphicsLayer {
        val part = out.value.coerceIn(0f, 1f)
        if (!opening || part >= 1f) return@graphicsLayer
        // The body of the padlock turns into the vault while it starts to grow.
        alpha = (part * 5).coerceAtMost(1f)
        clip = true
        shape = Door(lerp(body, Rect(0f, 0f, size.width, size.height), part), (24.dp * part).toPx())
    }

    private class Door(private val rect: Rect, private val corner: Float) : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rounded(RoundRect(rect, CornerRadius(corner)))
    }
}

/** The finger is asked for at once. If it is not there or does not work, the password waits below. */
@Composable
internal fun LockPage(demo: Demo, lock: Lock, scope: CoroutineScope) {
    val haptics = rememberKHaptics()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var typing by remember { mutableStateOf(!demo.settings.finger) }
    var password by remember { mutableStateOf("") }
    var refused by remember { mutableIntStateOf(0) }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    // The keyboard goes with the page: otherwise the search of the vault would inherit it.
    fun enter() { focus.clearFocus(force = true); haptics.confirm(); lock.open(scope) }
    fun finger() = demo.identify("Abrir la bóveda", refused = { typing = true }) { enter() }
    fun send() {
        if (busy || lock.opening) return
        scope.launch {
            busy = true
            delay(600)
            busy = false
            if (password == DEMO_PASSWORD) { password = ""; enter() } else { wrong = true; refused++; haptics.reject(); keyboard?.show() }
        }
    }
    // Only in front of the person, and once: whoever closes the prompt does not want it again.
    LaunchedEffect(lock.resumed, lock.asked) {
        if (lock.resumed && !lock.asked && lock.closed && demo.settings.finger) { lock.asked = true; finger() }
    }
    KScaffold(notifications = demo.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            var corner by remember { mutableStateOf(Offset.Zero) }
            KPadlock(lock.opening, Modifier.shake(refused).onGloballyPositioned { corner = it.positionInRoot() }) { lock.placed(it.translate(corner)) }
            KHeading("Bóveda bloqueada", level = 1, primary = true)
            AnimatedContent(
                typing, Modifier.widthIn(max = 400.dp).fillMaxWidth(), contentAlignment = Alignment.TopCenter, label = "way",
                transitionSpec = { slideInVertically(Kirigami.Motion.slow()) { it / 6 } + fadeIn(Kirigami.Motion.medium()) togetherWith fadeOut(Kirigami.Motion.color()) },
            ) { written ->
                Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
                    if (written) {
                        KPasswordField(
                            password, { password = it; wrong = false }, "Contraseña", KFieldAction.Submit(::send), "Mostrar", "Ocultar",
                            Modifier.shake(refused), error = if (wrong) "Contraseña incorrecta. En esta demo es «$DEMO_PASSWORD»" else null,
                        )
                        KButton("Desbloquear", ::send, Modifier.fillMaxWidth(), KdeIcons.ObjectUnlocked, KButtonStyle.Primary, enabled = password.isNotEmpty(), busy = busy)
                        if (demo.settings.finger) KButton("Usar la huella", { finger() }, Modifier.fillMaxWidth(), KdeIcons.Fingerprint, KButtonStyle.Flat)
                    } else {
                        KButton("Usar la huella", { finger() }, Modifier.fillMaxWidth(), KdeIcons.Fingerprint, KButtonStyle.Primary)
                        KButton("Escribir la contraseña", { typing = true }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat)
                    }
                }
            }
        }
    }
}

internal const val DEMO_PASSWORD = "demo"
