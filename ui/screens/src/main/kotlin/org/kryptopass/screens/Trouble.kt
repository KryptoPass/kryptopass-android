package org.kryptopass.screens

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** @param here the vault is in the phone: its padlock is drawn whole. */
private class Trouble(@param:StringRes val title: Int, @param:StringRes val text: Int, val emblem: KdeIcon = KdeIcons.EmblemWarning, val here: Boolean = true)

/** First whether what the person had is still there, and never more than what is known. */
private fun Access.State.trouble(otherKeys: Boolean) = when (this) {
    Access.State.KeyMissing -> Trouble(R.string.ui_trouble_key, if (otherKeys) R.string.ui_trouble_key_other_text else R.string.ui_trouble_key_text)
    Access.State.VaultMissing -> Trouble(R.string.ui_trouble_vault, R.string.ui_trouble_vault_text, here = false)
    Access.State.VaultDamaged -> Trouble(R.string.ui_trouble_damaged, R.string.ui_trouble_damaged_text, KdeIcons.EmblemError)
    Access.State.VaultOtherVersion -> Trouble(R.string.ui_trouble_version, R.string.ui_trouble_version_text, KdeIcons.EmblemInformation)
    Access.State.VaultUnreadable -> Trouble(R.string.ui_trouble_unreadable, R.string.ui_trouble_unreadable_text)
    else -> Trouble(R.string.ui_trouble_keys, R.string.ui_trouble_keys_text)
}

private enum class Ask { Aside, Empty }

/**
 * In the place of the padlock, when the vault cannot be opened. It is the same padlock: once it is solved, it opens.
 *
 * @param state which trouble. It is kept while the vault comes out, when [Access.state] already says another thing.
 * @param bring and [import] the two ways to get the key, only for [Access.State.KeyMissing].
 */
@Composable
internal fun TroublePage(app: Shell, lock: Lock, state: Access.State, bring: () -> Unit = {}, import: () -> Unit = {}) = KScaffold(topBar = { SettingsNotice(app) }, notifications = app.notifications) { padding ->
    val trouble = remember(state) { state.trouble(app.access.otherKeys) }
    var ask by remember { mutableStateOf<Ask?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun start(work: suspend () -> Outcome<Unit>) { if (!busy && !lock.opening) { busy = true; app.ask({ work().also { busy = false } }) } }
    Column(
        Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
        Arrangement.spacedBy(Kirigami.Units.gridUnit * 2, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        var corner by remember { mutableStateOf(Offset.Zero) }
        val emblem by animateFloatAsState(if (lock.opening) 0f else 1f, Kirigami.Motion.fast(), label = "emblem")
        Box {
            KPadlock(lock.opening, Modifier.onGloballyPositioned { corner = it.positionInRoot() }, there = trouble.here || lock.opening) { lock.placed(it.translate(corner)) }
            KIcon(trouble.emblem, null, Modifier.align(Alignment.BottomEnd).graphicsLayer { alpha = emblem.coerceIn(0f, 1f) }, Kirigami.Units.iconSizes.large)
        }
        Column(Modifier.widthIn(max = 480.dp), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
            KHeading(stringResource(trouble.title), level = 1, primary = true)
            KText(stringResource(trouble.text), color = Kirigami.Theme.secondaryTextColor, align = TextAlign.Center)
        }
        if (state == Access.State.KeyMissing) KFormCard(Modifier.widthIn(max = 480.dp)) {
            KNavigationItem(stringResource(R.string.ui_bring_key), { app.connecting(bring) }, subtitle = stringResource(R.string.ui_bring_key_text), icon = KdeIcons.ViewBarcodeQr)
            KSeparator()
            KNavigationItem(stringResource(R.string.ui_import_key), import, subtitle = stringResource(R.string.ui_from_file), icon = KdeIcons.DocumentImport)
        }
        Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterHorizontally) {
            when (state) {
                Access.State.KeyMissing -> Unit
                Access.State.VaultOtherVersion -> KButton(stringResource(R.string.ui_find_update), app.tools::openUpdates, Modifier.fillMaxWidth(), KdeIcons.CloudDownload, KButtonStyle.Primary)
                else -> KButton(stringResource(R.string.ui_try_again), { start(app.access::retry) }, Modifier.fillMaxWidth(), KdeIcons.ViewRefresh, KButtonStyle.Primary, busy = busy)
            }
            // Never where the vault may still be read, nor over keys that are there.
            when (state) {
                Access.State.KeyMissing, Access.State.VaultDamaged, Access.State.VaultOtherVersion -> KButton(stringResource(R.string.ui_start_other), { ask = Ask.Aside }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat, enabled = !busy)
                Access.State.VaultMissing -> KButton(stringResource(R.string.ui_start_empty), { ask = Ask.Empty }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat, enabled = !busy)
                else -> Unit
            }
        }
    }
    when (ask) {
        Ask.Aside -> KPromptDialog(
            stringResource(R.string.ui_start_other_title), stringResource(R.string.ui_start_other_text),
            stringResource(R.string.ui_start_other_yes), stringResource(R.string.ui_cancel), { ask = null }, { start(app.access::setAside) },
        )
        Ask.Empty -> KPromptDialog(
            stringResource(R.string.ui_start_empty_title), stringResource(R.string.ui_start_empty_text),
            stringResource(R.string.ui_start_empty_yes), stringResource(R.string.ui_cancel), { ask = null }, { start(app.access::startEmpty) }, style = KButtonStyle.Primary,
        )
        null -> Unit
    }
}

/** While the settings cannot be read, in every page: it is why nothing connects. Under the bar of the page or, without one, on top of it. */
@Composable
internal fun SettingsNotice(app: Shell, bar: Boolean = false) {
    val health by app.settings.health.collectAsState()
    if (health == Settings.Health.Fine) return
    val row = @Composable { KNoticeRow(stringResource(R.string.ui_settings_unreadable), { app.mending = true }, detail = stringResource(R.string.ui_settings_unreadable_detail)) }
    if (bar) row() else KColorSet(ColorSet.Window) {
        Box(Modifier.background(Kirigami.Theme.backgroundColor).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) { row() }
    }
}

/** What can be done about settings that cannot be read, from wherever it was asked. */
@Composable
internal fun MendSheet(app: Shell) {
    val health by app.settings.health.collectAsState()
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(health) { if (health == Settings.Health.Fine) app.mending = false }
    if (!app.mending || health == Settings.Health.Fine) return
    val close = { app.mending = false }
    // Its own notifications would stay behind the sheet, so it goes away before anything is said.
    fun start(work: suspend () -> Outcome<Unit>, then: () -> Unit = {}) { if (!busy) { busy = true; app.ask({ work().also { busy = false; close() } }) { app.haptics.confirm(); then() } } }
    KSheet(close, title = if (health == Settings.Health.Newer) stringResource(R.string.ui_settings_newer) else stringResource(R.string.ui_settings_unreadable)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit)) {
            KText(when (health) {
                Settings.Health.Damaged -> stringResource(R.string.ui_settings_damaged_text)
                Settings.Health.Newer -> stringResource(R.string.ui_settings_newer_text)
                else -> stringResource(R.string.ui_settings_passing_text)
            })
            Column(verticalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                if (health == Settings.Health.Newer) KButton(stringResource(R.string.ui_find_update), { close(); app.tools.openUpdates() }, Modifier.fillMaxWidth(), KdeIcons.CloudDownload, KButtonStyle.Primary)
                else KButton(stringResource(R.string.ui_try_again), { start(app.settings::reload) }, Modifier.fillMaxWidth(), KdeIcons.ViewRefresh, KButtonStyle.Primary, busy = busy)
                if (health == Settings.Health.Damaged) KButton(stringResource(R.string.ui_settings_reset), { start(app.settings::startOver) { app.say(R.string.ui_settings_were_reset) } }, Modifier.fillMaxWidth(), style = KButtonStyle.Danger, enabled = !busy)
            }
        }
    }
}
