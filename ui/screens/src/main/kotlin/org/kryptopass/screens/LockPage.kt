package org.kryptopass.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** How the vault comes out of its padlock. Whether it may be seen is for [Access] to say; this only follows it. */
@Stable
internal class Lock(closed: Boolean) {
    /** Nothing of the vault is even composed while it is closed. */
    var closed by mutableStateOf(closed)
        private set
    /** The padlock is open and the vault is coming out of it. */
    var opening by mutableStateOf(false)
        private set
    /** The finger was already asked for, since it closed. */
    var asked by mutableStateOf(false)
    private val out = Animatable(if (closed) 0f else 1f)
    private var body = Rect.Zero
    private var way: Job? = null

    /** The page of the padlock stays underneath until the vault covers it. */
    val covered get() = !closed && !opening

    fun close() {
        way?.cancel()
        closed = true; opening = false; asked = false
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
internal fun LockPage(app: Shell, lock: Lock) {
    val choices by app.settings.choices.collectAsState()
    val access by app.access.state.collectAsState()
    // Not known yet whether there is a vault: only the padlock, in its place.
    val loading = access == Access.State.Loading
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val resumed = lifecycle == Lifecycle.State.RESUMED
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var typing by remember { mutableStateOf(!choices.finger) }
    var password by remember { mutableStateOf("") }
    var refused by remember { mutableIntStateOf(0) }
    var wrong by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // The keyboard goes with the page: otherwise the search of the vault would inherit it.
    fun enter() { focus.clearFocus(force = true); app.haptics.confirm() }
    fun finger() { if (!loading) app.ask(app.access::openWithFinger, cancelled = { typing = true }, failed = { typing = true; app.say(it) }) { enter() } }
    fun send() {
        if (busy || loading || lock.opening) return
        busy = true
        app.ask({ app.access.open(password.toCharArray()).also { busy = false } }, { wrong = it; refused++; keyboard?.show() }) { password = ""; enter() }
    }
    // Only in front of the person, and once: whoever closes the prompt does not want it again.
    LaunchedEffect(resumed, lock.asked, access) {
        if (resumed && access == Access.State.Closed && !lock.asked && lock.closed && choices.finger) { lock.asked = true; finger() }
    }
    // It takes its place from the start, so that nothing moves the padlock.
    val rest by animateFloatAsState(if (loading) 0f else 1f, Kirigami.Motion.medium(), label = "rest")
    val coming = Modifier.graphicsLayer { alpha = rest.coerceIn(0f, 1f); translationY = (1 - rest) * 12.dp.toPx() }
        .then(if (loading) Modifier.focusProperties { canFocus = false }.clearAndSetSemantics {} else Modifier)
    KScaffold(topBar = { SettingsNotice(app) }, notifications = app.notifications) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            var corner by remember { mutableStateOf(Offset.Zero) }
            KPadlock(lock.opening, Modifier.shake(refused).onGloballyPositioned { corner = it.positionInRoot() }, loading = loading) { lock.placed(it.translate(corner)) }
            KHeading(stringResource(R.string.ui_vault_locked), coming, level = 1, primary = true)
            AnimatedContent(
                typing, coming.widthIn(max = 400.dp).fillMaxWidth(), contentAlignment = Alignment.TopCenter, label = "way",
                transitionSpec = { slideInVertically(Kirigami.Motion.slow()) { it / 6 } + fadeIn(Kirigami.Motion.medium()) togetherWith fadeOut(Kirigami.Motion.color()) },
            ) { written ->
                Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
                    if (written) {
                        KPasswordField(
                            password, { password = it; wrong = null }, stringResource(R.string.ui_password), KFieldAction.Submit(::send), stringResource(R.string.ui_show), stringResource(R.string.ui_hide),
                            Modifier.shake(refused), error = wrong,
                        )
                        KButton(stringResource(R.string.ui_unlock), ::send, Modifier.fillMaxWidth(), KdeIcons.ObjectUnlocked, KButtonStyle.Primary, enabled = password.isNotEmpty(), busy = busy)
                        if (choices.finger) KButton(stringResource(R.string.ui_use_finger), { finger() }, Modifier.fillMaxWidth(), KdeIcons.Fingerprint, KButtonStyle.Flat)
                    } else {
                        KButton(stringResource(R.string.ui_use_finger), { finger() }, Modifier.fillMaxWidth(), KdeIcons.Fingerprint, KButtonStyle.Primary)
                        KButton(stringResource(R.string.ui_type_password), { typing = true }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat)
                    }
                }
            }
        }
    }
}
