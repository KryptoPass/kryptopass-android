package org.kryptopass.design.gallery.demo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

private enum class Stage { Start, Bring, Create, Key, Ready }

/** The first time. Three ways in, always in sight, and all of them end in the padlock that opens. */
@Composable
internal fun WelcomePage(demo: Demo, lock: Lock, scope: CoroutineScope) {
    var stage by remember { mutableStateOf(Stage.Start) }
    // The key of the person: from the computer or from a file, it needs its password just the same.
    var sender by remember { mutableStateOf<String?>(null) }
    val haptics = rememberKHaptics()
    val focus = LocalFocusManager.current
    val back = { stage = Stage.Start }
    val ready = { focus.clearFocus(force = true); haptics.confirm(); stage = Stage.Ready }
    BackHandler(stage != Stage.Start && stage != Stage.Ready, back)
    AnimatedContent(
        stage, label = "stage",
        transitionSpec = {
            val near = if (targetState > initialState) 1 else -1
            (slideInHorizontally(Kirigami.Motion.slow()) { it / 6 * near } + fadeIn(Kirigami.Motion.medium())) togetherWith
                (slideOutHorizontally(Kirigami.Motion.slow()) { -it / 6 * near } + fadeOut(Kirigami.Motion.medium()))
        },
    ) { at ->
        when (at) {
            Stage.Start -> Start({ stage = Stage.Bring }, { stage = Stage.Create }) { sender = null; stage = Stage.Key }
            Stage.Bring -> LinkPage(demo, scope, { Modifier }, back) { name -> sender = name; stage = Stage.Key }
            Stage.Create -> Create(scope, back, ready)
            Stage.Key -> OwnKey(demo, sender, scope, back, ready)
            Stage.Ready -> Ready(demo, lock, scope)
        }
    }
}

@Composable
private fun Start(bring: () -> Unit, create: () -> Unit, import: () -> Unit) = KScaffold { padding ->
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        KHeading("KryptoPass", level = 1, primary = true)
        KPager(3, { "Lámina ${it + 1} de 3" }) { index, current, offset ->
            when (index) {
                0 -> Slide("Solo tú la abres", "Tus contraseñas, cifradas en este teléfono.", offset) { KPadlock(open = false) }
                1 -> Slide("Igual en todos tus dispositivos", "Se sincronizan entre ellos, sin crear una cuenta.", offset) { Bond(Step.Joining, KdeIcons.Computer, Modifier) }
                else -> Slide("Copia sin abrir nada", "Desliza a un lado la contraseña y al otro el código.", offset) { PullingRow(current) }
            }
        }
        KFormCard(Modifier.padding(horizontal = Kirigami.Touch.pageMargin).widthIn(max = 480.dp)) {
            KNavigationItem("Traer mi bóveda del PC", bring, subtitle = "Con un código QR", icon = KdeIcons.ViewBarcodeQr)
            KSeparator()
            KNavigationItem("Crear una bóveda", create, subtitle = "Si es tu primera vez", icon = KdeIcons.ListAdd)
            KSeparator()
            KNavigationItem("Importar mi clave", import, subtitle = "Un archivo OpenPGP", icon = KdeIcons.DocumentImport)
        }
    }
}

/** The drawing comes a little later than its words. */
@Composable
private fun Slide(title: String, text: String, offset: () -> Float, drawing: @Composable () -> Unit) = Column(
    Modifier.fillMaxWidth().padding(horizontal = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally,
) {
    Box(Modifier.fillMaxWidth().height(150.dp).graphicsLayer { translationX = offset() * 60.dp.toPx() }.clearAndSetSemantics {}, Alignment.Center) { drawing() }
    KHeading(title, level = 2, primary = true)
    KText(text, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
}

/** The row of the vault, pulled by itself to one side and to the other. */
@Composable
private fun PullingRow(current: Boolean) {
    var replay by remember { mutableStateOf<KPullReplay?>(null) }
    LaunchedEffect(current) {
        var side = KPullSide.ToEnd
        while (current) {
            delay(900)
            replay = KPullReplay(side)
            side = if (side == KPullSide.ToEnd) KPullSide.ToStart else KPullSide.ToEnd
            delay(1_900)
        }
    }
    KSurface(Modifier.widthIn(max = 480.dp).fillMaxWidth()) { Box {
        KPullRow(KPull("Contraseña", "••• •••", "") {}, KPull("Código", "482 913", "") {}, replay = replay) { moved ->
            KListItem("Correo personal", moved, subtitle = "ana@example.test", leading = { KAvatar("C", KdeIcons.UserIdentity) })
        }
        // It only shows how: the finger is for the sheets.
        Box(Modifier.matchParentSize().pointerInput(Unit) {})
    } }
}

@Composable
private fun Form(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) = KScaffold(topBar = { KTopBar(title, backLabel = "Volver", onBack = back) }) { padding ->
    Column(
        Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), content = content,
    )
}

@Composable
private fun Create(scope: CoroutineScope, back: () -> Unit, done: () -> Unit) = Form("Crear una bóveda", back) {
    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var checked by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val form = rememberKFormState()
    KForm({
        checked = true
        if (!busy && name.isNotBlank() && email.looksRight() && password.length >= SHORTEST && again == password) {
            busy = true
            scope.launch { delay(900); done() }
        }
    }, state = form) {
        KTextField(name, { name = it }, "Nombre", error = if (checked && name.isBlank()) "Escribe un nombre" else null)
        KTextField(email, { email = it }, "Correo", error = if (checked && !email.looksRight()) "Escribe un correo" else null, autoCorrect = false)
        KPasswordField(password, { password = it }, "Contraseña", "Mostrar", "Ocultar", error = if (checked && password.length < SHORTEST) "Al menos $SHORTEST caracteres" else null)
        KPasswordField(again, { again = it }, "Repite la contraseña", "Mostrar", "Ocultar", error = if (checked && again != password) "No es igual que la primera" else null)
        KText("Si la olvidas, nadie puede recuperarla.", color = Kirigami.Theme.secondaryTextColor)
        KButton("Crear", form::submit, Modifier.fillMaxWidth(), style = KButtonStyle.Primary, busy = busy)
    }
}

/** @param sender the device that sent the key; null, it comes from a file. */
@Composable
private fun OwnKey(demo: Demo, sender: String?, scope: CoroutineScope, back: () -> Unit, done: () -> Unit) = Form(if (sender == null) "Importar mi clave" else "Traer mi bóveda", back) {
    val haptics = rememberKHaptics()
    val keyboard = LocalSoftwareKeyboardController.current
    var chosen by remember { mutableStateOf(sender != null) }
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var refused by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    fun send() {
        if (busy || password.isEmpty()) return
        busy = true
        scope.launch {
            delay(900)
            busy = false
            if (password == DEMO_PASSWORD) done() else { wrong = true; refused++; haptics.reject(); keyboard?.show() }
        }
    }
    val key = demo.keys.first { it.own }
    if (!chosen) KFormCard { KNavigationItem("Elegir el archivo", { chosen = true }, subtitle = "La clave privada, .asc o .gpg", icon = KdeIcons.DocumentOpen) }
    else {
        KFormCard(title = sender?.let { "Recibida de $it" }) { KListItem(key.name, subtitle = key.email, leading = { KeyAvatar(key) }) }
        KPasswordField(
            password, { password = it; wrong = false }, "Contraseña de la clave", KFieldAction.Submit(::send), "Mostrar", "Ocultar",
            Modifier.shake(refused), error = if (wrong) "Contraseña incorrecta. En esta demo es «$DEMO_PASSWORD»" else null,
        )
        KButton("Seguir", ::send, Modifier.fillMaxWidth(), style = KButtonStyle.Primary, enabled = password.isNotEmpty(), busy = busy)
    }
}

/** What makes it comfortable, asked for once and here. Both can be left for later. */
@Composable
private fun Ready(demo: Demo, lock: Lock, scope: CoroutineScope) = KScaffold(notifications = demo.notifications) { padding ->
    val haptics = rememberKHaptics()
    val set = demo.settings
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        var corner by remember { mutableStateOf(Offset.Zero) }
        KPadlock(lock.opening, Modifier.onGloballyPositioned { corner = it.positionInRoot() }) { lock.placed(it.translate(corner)) }
        KHeading("Tu bóveda está lista", level = 1, primary = true)
        KFormCard(Modifier.widthIn(max = 480.dp)) {
            KSwitchItem("Abrir con la huella", set.finger, { on -> if (on) demo.identify("Abrir con la huella") { set.finger = true } else set.finger = false }, leading = { KIcon(KdeIcons.Fingerprint, null) })
            KSeparator()
            KSwitchItem("Rellenar en otras apps", set.autofill, { set.autofill = it }, leading = { KIcon(KdeIcons.AutoType, null) })
            AnimatedVisibility(set.autofill) {
                Column(Modifier.padding(Kirigami.Units.gridUnit), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
                    Keyboard()
                    KText("Tu cuenta sale encima del teclado: tócala y se rellena.", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
                }
            }
        }
        KButton("Abrir la bóveda", { haptics.confirm(); lock.open(scope) }, Modifier.widthIn(max = 480.dp).fillMaxWidth(), style = KButtonStyle.Primary, enabled = !lock.opening)
    }
}

/** A small keyboard with the account above it, where Android shows it. */
@Composable
private fun Keyboard() = KColorSet(ColorSet.Window) {
    val colors = Kirigami.Theme
    val gap = 4.dp
    Column(
        Modifier.widthIn(max = 260.dp).fillMaxWidth().clip(Kirigami.Shapes.card).background(colors.backgroundColor)
            .border(Kirigami.Units.border, colors.separatorColor, Kirigami.Shapes.card).padding(Kirigami.Units.largeSpacing).clearAndSetSemantics {},
        Arrangement.spacedBy(gap), Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.padding(bottom = gap).clip(Kirigami.Shapes.corner).border(Kirigami.Units.border * 2, colors.highlightColor, Kirigami.Shapes.corner)
                .padding(horizontal = Kirigami.Units.largeSpacing, vertical = Kirigami.Units.smallSpacing),
            Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterVertically,
        ) {
            KIcon(KdeIcons.UserIdentity, null)
            Column {
                KText("Correo personal", style = Kirigami.Fonts.smallFont)
                KText("ana@example.test", style = Kirigami.Fonts.smallFont, color = colors.secondaryTextColor)
            }
        }
        for (keys in listOf(10, 9, 7)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            repeat(keys) { Box(Modifier.size(18.dp, 20.dp).clip(Kirigami.Shapes.corner).background(colors.separatorColor)) }
        }
    }
}

private const val SHORTEST = 8
