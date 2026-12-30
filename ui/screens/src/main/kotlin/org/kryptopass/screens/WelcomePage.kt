package org.kryptopass.screens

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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

private enum class Stage { Start, Bring, Create, Key, Ready }

/** The first time. Three ways in, always in sight, and all of them end in the padlock that opens. */
@Composable
internal fun WelcomePage(app: Shell, lock: Lock) {
    var stage by remember { mutableStateOf(Stage.Start) }
    // The key of the person: from the computer or from a file, it needs its password just the same.
    var sender by remember { mutableStateOf<Device?>(null) }
    val access by app.access.state.collectAsState()
    // There is already a vault, and only its key is missing. The way is the same, but nothing is created.
    var keyMissing by remember { mutableStateOf(false) }
    if (access == Access.State.KeyMissing) keyMissing = true else if (access == Access.State.Missing) keyMissing = false
    // Another vault was begun with a key that was already here: there is nothing to ask for.
    LaunchedEffect(access) { if (access == Access.State.Open && stage == Stage.Start) lock.open(app.scope) }
    val focus = LocalFocusManager.current
    val back = { stage = Stage.Start }
    val ready = { focus.clearFocus(force = true); app.haptics.confirm(); stage = Stage.Ready }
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
            Stage.Start ->
                if (keyMissing) TroublePage(app, lock, Access.State.KeyMissing, { stage = Stage.Bring }) { sender = null; stage = Stage.Key }
                else Start(app, { app.connecting { stage = Stage.Bring } }, { stage = Stage.Create }) { sender = null; stage = Stage.Key }
            Stage.Bring -> LinkPage(app, { Modifier }, back) { device -> sender = device; stage = Stage.Key }
            Stage.Create -> Create(app, back, ready)
            Stage.Key -> OwnKey(app, sender, keyMissing, back, ready)
            Stage.Ready -> Ready(app, lock)
        }
    }
}

@Composable
private fun Start(app: Shell, bring: () -> Unit, create: () -> Unit, import: () -> Unit) = KScaffold(topBar = { SettingsNotice(app) }, notifications = app.notifications) { padding ->
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        KHeading("KryptoPass", level = 1, primary = true)
        KPager(3, { stringResource(R.string.ui_slide, it + 1, 3) }) { index, current, offset ->
            when (index) {
                0 -> Slide(stringResource(R.string.ui_welcome_yours), stringResource(R.string.ui_welcome_yours_text), offset) { KPadlock(open = false) }
                1 -> Slide(stringResource(R.string.ui_welcome_same), stringResource(R.string.ui_welcome_same_text), offset) { Bond(Step.Joining, KdeIcons.Computer, Modifier) }
                else -> Slide(stringResource(R.string.ui_welcome_pull), stringResource(R.string.ui_welcome_pull_text), offset) { PullingRow(current) }
            }
        }
        KFormCard(Modifier.padding(horizontal = Kirigami.Touch.pageMargin).widthIn(max = 480.dp)) {
            KNavigationItem(stringResource(R.string.ui_bring_vault_pc), bring, subtitle = stringResource(R.string.ui_bring_vault_pc_text), icon = KdeIcons.ViewBarcodeQr)
            KSeparator()
            KNavigationItem(stringResource(R.string.ui_create_vault), create, subtitle = stringResource(R.string.ui_create_vault_text), icon = KdeIcons.ListAdd)
            KSeparator()
            KNavigationItem(stringResource(R.string.ui_import_my_key), import, subtitle = stringResource(R.string.ui_from_file), icon = KdeIcons.DocumentImport)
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
        KPullRow(KPull(stringResource(R.string.ui_password), "••• •••", "") {}, KPull(stringResource(R.string.ui_code), "482 913", "") {}, replay = replay) { moved ->
            KListItem(stringResource(R.string.ui_sample_title), moved, subtitle = "ana@example.test", leading = { KAvatar("C", KdeIcons.UserIdentity) })
        }
        // It only shows how: the finger is for the sheets.
        Box(Modifier.matchParentSize().pointerInput(Unit) {})
    } }
}

@Composable
private fun Form(app: Shell, title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) = KScaffold(topBar = { KTopBar(title, backLabel = stringResource(R.string.ui_back), onBack = back) }, notifications = app.notifications) { padding ->
    Column(
        Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit), content = content,
    )
}

@Composable
private fun Create(app: Shell, back: () -> Unit, done: () -> Unit) = Form(app, stringResource(R.string.ui_create_vault), back) {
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
            app.ask({ app.access.create(name.trim(), email.trim(), password.toCharArray()).also { busy = false } }) { done() }
        }
    }, state = form) {
        KTextField(name, { name = it }, stringResource(R.string.ui_name), error = if (checked && name.isBlank()) stringResource(R.string.ui_missing_name) else null)
        KTextField(email, { email = it }, stringResource(R.string.ui_email), error = if (checked && !email.looksRight()) stringResource(R.string.ui_missing_email) else null, autoCorrect = false)
        KPasswordField(password, { password = it }, stringResource(R.string.ui_password), stringResource(R.string.ui_show), stringResource(R.string.ui_hide), error = if (checked && password.length < SHORTEST) pluralStringResource(R.plurals.ui_at_least, SHORTEST, SHORTEST) else null)
        KPasswordField(again, { again = it }, stringResource(R.string.ui_repeat_password), stringResource(R.string.ui_show), stringResource(R.string.ui_hide), error = if (checked && again != password) stringResource(R.string.ui_again_not_first) else null)
        KText(stringResource(R.string.ui_password_forgotten), color = Kirigami.Theme.secondaryTextColor)
        KButton(stringResource(R.string.ui_create), form::submit, Modifier.fillMaxWidth(), style = KButtonStyle.Primary, busy = busy)
    }
}

/** @param sender the device that sent the key; null, it comes from a file. @param vaultHere its vault is already here. */
@Composable
private fun OwnKey(app: Shell, sender: Device?, vaultHere: Boolean, back: () -> Unit, done: () -> Unit) = Form(app, if (sender == null) stringResource(R.string.ui_import_key) else if (vaultHere) stringResource(R.string.ui_bring_key) else stringResource(R.string.ui_bring_vault), back) {
    val keyboard = LocalSoftwareKeyboardController.current
    var owner by remember { mutableStateOf<Owner?>(null) }
    // Each try waits again. Null while there is something to wait for.
    var attempt by remember { mutableIntStateOf(0) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sender, attempt) {
        if (sender == null) return@LaunchedEffect
        when (val outcome = app.access.receiveKey(sender.id)) {
            is Outcome.Done -> owner = outcome.value
            is Outcome.Failed -> { app.haptics.reject(); problem = app.reason(outcome) }
            Outcome.Cancelled -> back()
        }
    }
    DisposableEffect(Unit) { onDispose { app.access.dropNewKey() } }
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf<String?>(null) }
    var refused by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var again by remember { mutableStateOf("") }
    var fingerOnly by remember { mutableStateOf(false) }
    fun send() {
        if (busy || password.isEmpty()) return
        if (owner?.locked == false) {
            wrong = if (password.length < SHORTEST) app.plural(R.plurals.ui_at_least, SHORTEST, SHORTEST) else if (again != password) app.text(R.string.ui_again_not_second) else null
            if (wrong != null) { refused++; return }
        }
        busy = true
        app.ask({ app.access.begin(password.toCharArray()).also { busy = false } }, { wrong = it; refused++; keyboard?.show() }) { done() }
    }
    val key = owner
    if (key == null) KFormCard {
        if (problem != null) KNavigationItem(stringResource(R.string.ui_try_again), { problem = null; attempt++ }, subtitle = problem, icon = KdeIcons.ViewRefresh)
        else if (sender != null) KListItem(stringResource(R.string.ui_waiting_key), subtitle = stringResource(R.string.ui_send_from, sender.name), leading = { KIcon(KdeIcons.ViewCertificate, null) })
        else KNavigationItem(stringResource(R.string.ui_choose_file), { app.ask(app.access::chooseKey) { owner = it } }, subtitle = stringResource(R.string.ui_choose_file_text), icon = KdeIcons.DocumentOpen)
    } else {
        KFormCard(title = sender?.let { stringResource(R.string.ui_received_from, it.name) }) { KListItem(key.name, subtitle = key.email.ifBlank { null }, leading = { KAvatar(null, KdeIcons.ViewCertificate) }) }
        if (!key.locked) KText(stringResource(R.string.ui_key_without_password))
        KPasswordField(
            password, { password = it; wrong = null }, if (key.locked) stringResource(R.string.ui_key_password) else stringResource(R.string.ui_new_password),
            if (key.locked) KFieldAction.Submit(::send) else KFieldAction.Next, stringResource(R.string.ui_show), stringResource(R.string.ui_hide), Modifier.shake(refused), error = wrong,
        )
        if (!key.locked) KPasswordField(again, { again = it; wrong = null }, stringResource(R.string.ui_repeat_password), KFieldAction.Submit(::send), stringResource(R.string.ui_show), stringResource(R.string.ui_hide))
        KButton(stringResource(R.string.ui_follow), ::send, Modifier.fillMaxWidth(), style = KButtonStyle.Primary, enabled = password.isNotEmpty(), busy = busy)
        if (!key.locked) KButton(stringResource(R.string.ui_finger_only), { fingerOnly = true }, Modifier.fillMaxWidth(), KdeIcons.Fingerprint, KButtonStyle.Flat, enabled = !busy)
        if (fingerOnly) KPromptDialog(
            stringResource(R.string.ui_finger_only_title), stringResource(R.string.ui_finger_only_text), stringResource(R.string.ui_use_finger), stringResource(R.string.ui_cancel), { fingerOnly = false },
            { busy = true; app.ask({ app.access.beginWithFinger().also { busy = false } }) { done() } }, style = KButtonStyle.Primary,
        )
    }
}

/** What makes it comfortable, asked for once and here. Both can be left for later. */
@Composable
private fun Ready(app: Shell, lock: Lock) = KScaffold(notifications = app.notifications) { padding ->
    val set by app.settings.choices.collectAsState()
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        var corner by remember { mutableStateOf(Offset.Zero) }
        KPadlock(lock.opening, Modifier.onGloballyPositioned { corner = it.positionInRoot() }) { lock.placed(it.translate(corner)) }
        KHeading(stringResource(R.string.ui_vault_ready), level = 1, primary = true)
        KFormCard(Modifier.widthIn(max = 480.dp)) {
            KSwitchItem(stringResource(R.string.ui_open_with_finger), set.finger, { on -> app.ask({ app.settings.finger(on) }) }, leading = { KIcon(KdeIcons.Fingerprint, null) })
            KSeparator()
            KSwitchItem(stringResource(R.string.ui_fill_other_apps), set.autofill, { on -> app.ask({ app.settings.autofill(on) }) }, leading = { KIcon(KdeIcons.AutoType, null) })
            AnimatedVisibility(set.autofill) {
                Column(Modifier.padding(Kirigami.Units.gridUnit), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
                    Keyboard()
                    KText(stringResource(R.string.ui_autofill_text), style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
                }
            }
        }
        KButton(stringResource(R.string.ui_open_vault), { app.haptics.confirm(); lock.open(app.scope) }, Modifier.widthIn(max = 480.dp).fillMaxWidth(), style = KButtonStyle.Primary, enabled = !lock.opening)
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
                KText(stringResource(R.string.ui_sample_title), style = Kirigami.Fonts.smallFont)
                KText("ana@example.test", style = Kirigami.Fonts.smallFont, color = colors.secondaryTextColor)
            }
        }
        for (keys in listOf(10, 9, 7)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            repeat(keys) { Box(Modifier.size(18.dp, 20.dp).clip(Kirigami.Shapes.corner).background(colors.separatorColor)) }
        }
    }
}

private const val SHORTEST = 8
