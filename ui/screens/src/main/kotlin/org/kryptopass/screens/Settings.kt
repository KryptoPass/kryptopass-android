package org.kryptopass.screens

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

private val Looks.title @Composable get() = when (this) { Looks.System -> stringResource(R.string.ui_looks_system); Looks.Light -> stringResource(R.string.ui_looks_light); Looks.Dark -> stringResource(R.string.ui_looks_dark) }
private val Source.title @Composable get() = when (this) { Source.KeePass -> "KeePass"; Source.Bitwarden -> "Bitwarden"; Source.OnePassword -> "1Password"; Source.Google -> "Google"; Source.Other -> stringResource(R.string.ui_import_other_file) }

internal enum class Part(@param:StringRes val title: Int, val icon: KdeIcon) {
    Security(R.string.ui_settings_security, KdeIcons.ObjectLocked), Autofill(R.string.ui_settings_autofill, KdeIcons.AutoType), Appearance(R.string.ui_settings_appearance, KdeIcons.ColorPicker),
    Sync(R.string.ui_settings_sync, KdeIcons.FolderSync), Backup(R.string.ui_settings_backup, KdeIcons.DocumentSave), Import(R.string.ui_settings_import, KdeIcons.DocumentImport),
    Advanced(R.string.ui_advanced, KdeIcons.Tools), About(R.string.ui_settings_about, KdeIcons.HelpAbout),
}

@Composable
private fun Choices.lastCopy(now: Long) =
    if (!savedKnown) stringResource(R.string.ui_backup_last_unknown) else saved?.let { stringResource(R.string.ui_backup_last, ago(it, now)) } ?: stringResource(R.string.ui_backup_last_none)

@Composable
private fun clearing(seconds: Int?) = if (seconds == null) stringResource(R.string.ui_never) else pluralStringResource(R.plurals.ui_clear_after, seconds, seconds)

/** The colour that Android took from the wallpaper. It exists since Android 12. */
@Composable
internal fun phoneAccent(): Color? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null else colorResource(android.R.color.system_accent1_500)

/** Under each name, how it is set now: often that is all that somebody came to see. */
@Composable
internal fun SettingsPage(app: Shell, now: Long, devices: () -> Unit, open: (Part) -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        val set by app.settings.choices.collectAsState()
        val linked by app.devices.linked.collectAsState()
        KNavigationItem(
            stringResource(R.string.ui_section_devices), devices, icon = KdeIcons.Smartphone,
            subtitle = if (linked.isEmpty()) stringResource(R.string.ui_devices_none_linked) else pluralStringResource(R.plurals.ui_devices_count, linked.size, linked.size),
        )
        Part.entries.forEach { part ->
            KNavigationItem(
                stringResource(part.title), { open(part) }, icon = part.icon,
                subtitle = when (part) {
                    Part.Security -> if (set.finger) stringResource(R.string.ui_opens_with_finger) else stringResource(R.string.ui_opens_with_password)
                    Part.Autofill -> if (set.autofill) stringResource(R.string.ui_on) else stringResource(R.string.ui_off)
                    Part.Appearance -> stringResource(when (set.looks) { Looks.System -> R.string.ui_looks_as_system; Looks.Light -> R.string.ui_looks_light_text; Looks.Dark -> R.string.ui_looks_dark_text })
                    Part.Sync -> if (set.background) stringResource(R.string.ui_sync_background_on) else stringResource(R.string.ui_sync_background_off)
                    Part.Backup -> set.lastCopy(now)
                    Part.Import -> stringResource(R.string.ui_import_text)
                    Part.Advanced -> stringResource(R.string.ui_advanced_text)
                    Part.About -> stringResource(R.string.ui_version_number, app.settings.version)
                },
            )
        }
    }

private enum class Asking { Clear, Network, Server, Unlink }

@Composable
internal fun SettingPage(
    app: Shell, part: Part, now: Long, openKey: (KeyId) -> Unit, back: () -> Unit,
) {
    val set by app.settings.choices.collectAsState()
    val change = app.settings::change
    // What is not going to be kept may not look as if it were.
    val health by app.settings.health.collectAsState()
    val can = health == Settings.Health.Fine
    val pull = rememberSyncPull(app)
    var asking by remember { mutableStateOf<Asking?>(null) }
    val keys by app.keys.all.collectAsState()
    val devices by app.devices.linked.collectAsState()
    KScaffold(
        topBar = { SyncHeader(app, pull = pull) { KTopBar(stringResource(part.title), backLabel = stringResource(R.string.ui_back), onBack = back) } },
        notifications = app.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            when (part) {
                Part.Security -> KFormCard {
                    KSwitchItem(stringResource(R.string.ui_open_with_finger), set.finger, { on -> app.ask({ app.settings.finger(on) }) }, enabled = can, leading = { KIcon(KdeIcons.Fingerprint, null) })
                    KSeparator()
                    KNavigationItem(stringResource(R.string.ui_clear_copied), { asking = Asking.Clear }, subtitle = clearing(set.clear), enabled = can, icon = KdeIcons.EditPaste)
                    KSeparator()
                    KSwitchItem(stringResource(R.string.ui_allow_captures), set.captures, { on -> change { it.copy(captures = on) } }, enabled = can, leading = { KIcon(KdeIcons.CameraPhoto, null) })
                }
                Part.Autofill -> KFormCard {
                    KSwitchItem(stringResource(R.string.ui_fill_other_apps), set.autofill, { on -> app.ask({ app.settings.autofill(on) }) }, leading = { KIcon(KdeIcons.AutoType, null) })
                }
                Part.Appearance -> {
                    KChoiceTiles(Looks.entries, set.looks, { it.title }, { looks -> change { it.copy(looks = looks) } }, enabled = can) { Preview(it) }
                    KFormCard {
                        if (phoneAccent() != null) {
                            KSwitchItem(stringResource(R.string.ui_wallpaper_colour), set.accent, { on -> change { it.copy(accent = on) } }, enabled = can, leading = { KIcon(KdeIcons.ColorPicker, null) })
                            KSeparator()
                        }
                        KSwitchItem(stringResource(R.string.ui_site_icons), set.logos, { on -> change { it.copy(logos = on) } }, enabled = can, subtitle = stringResource(R.string.ui_site_icons_text), leading = { KIcon(KdeIcons.Globe, null) })
                    }
                }
                Part.Sync -> KFormCard {
                    KSwitchItem(stringResource(R.string.ui_sync_background), set.background, { on -> change { it.copy(background = on) } }, enabled = can, subtitle = stringResource(R.string.ui_sync_background_text), leading = { KIcon(KdeIcons.Notifications, null) })
                    KSeparator()
                    KSwitchItem(stringResource(R.string.ui_only_vpn), set.onlyVpn, { on -> change { it.copy(onlyVpn = on) } }, enabled = can, leading = { KIcon(KdeIcons.NetworkVpn, null) })
                    KSeparator()
                    KSwitchItem(stringResource(R.string.ui_lan_with_vpn), set.lanWithVpn, { on -> change { it.copy(lanWithVpn = on) } }, enabled = can, leading = { KIcon(KdeIcons.NetworkWireless, null) })
                }
                Part.Backup -> KFormCard {
                    KNavigationItem(
                        stringResource(R.string.ui_backup_now), { app.ask(app.settings::backUp) { app.say(R.string.ui_backup_saved) } },
                        subtitle = set.lastCopy(now), icon = KdeIcons.DocumentSave,
                    )
                    KSeparator()
                    keys.firstOrNull { it.vault }?.let { key ->
                        KNavigationItem(stringResource(R.string.ui_backup_key), { openKey(key.id) }, subtitle = key.name, icon = KdeIcons.ViewCertificate)
                        KSeparator()
                    }
                    KNavigationItem(stringResource(R.string.ui_backup_restore), { app.ask(app.settings::restore) { app.say(R.string.ui_vault_restored) } }, icon = KdeIcons.EditUndo)
                }
                Part.Import -> KFormCard {
                    Source.entries.forEachIndexed { index, source ->
                        if (index > 0) KSeparator()
                        KNavigationItem(source.title, { app.ask({ app.settings.import(source) }) }, icon = if (source == Source.Other) KdeIcons.DocumentOpen else KdeIcons.WalletOpen)
                    }
                }
                Part.Advanced -> {
                    KFormCard {
                        KNavigationItem(stringResource(R.string.ui_server), { asking = Asking.Server }, subtitle = set.server, enabled = can, icon = KdeIcons.NetworkServer)
                        KSeparator()
                        KNavigationItem(stringResource(R.string.ui_lan_interface), { asking = Asking.Network }, subtitle = set.network ?: stringResource(R.string.ui_all), enabled = can, icon = KdeIcons.NetworkWireless)
                    }
                    if (devices.isNotEmpty()) KFormCard { KNavigationItem(stringResource(R.string.ui_unlink_all), { asking = Asking.Unlink }, icon = KdeIcons.NetworkDisconnect) }
                }
                Part.About -> KFormCard {
                    KListItem("KryptoPass", subtitle = stringResource(R.string.ui_version_number, app.settings.version), leading = { KIcon(KdeIcons.WalletOpen, null) })
                    KSeparator()
                    KListItem(stringResource(R.string.ui_license), subtitle = stringResource(R.string.ui_license_name), leading = { KIcon(KdeIcons.License, null) })
                    KSeparator()
                    KListItem(stringResource(R.string.ui_icons_and_colours), subtitle = stringResource(R.string.ui_icons_and_colours_text), leading = { KIcon(KdeIcons.ColorPicker, null) })
                    KSeparator()
                    KNavigationItem(stringResource(R.string.ui_source_code), app.tools::openSource, icon = KdeIcons.FormatTextCode)
                }
            }
        }
    }
    val close = { asking = null }
    when (asking) {
        Asking.Clear -> KOptionSheet(stringResource(R.string.ui_clear_copied), listOf(15, 30, 60, null), set.clear, { clearing(it) }, close) { time -> change { it.copy(clear = time) } }
        Asking.Network -> KOptionSheet(stringResource(R.string.ui_lan_interface), listOf(null) + app.settings.networks, set.network, { it ?: stringResource(R.string.ui_all) }, close) { name -> change { it.copy(network = name) } }
        Asking.Server -> KTextSheet(stringResource(R.string.ui_server), stringResource(R.string.ui_address), stringResource(R.string.ui_save), stringResource(R.string.ui_missing_address), close, { address ->
            val before = set.server
            change { it.copy(server = address) }
            if (app.settings.choices.value.server == before && address != before) app.say(R.string.ui_wrong_address)
        }, set.server)
        Asking.Unlink -> KPromptDialog(stringResource(R.string.ui_unlink_all_title), stringResource(R.string.ui_unlink_all_text), stringResource(R.string.ui_unlink), stringResource(R.string.ui_cancel), close, {
            app.ask(app.devices::unlinkAll) { app.say(R.string.ui_unlinked_all) }
        })
        null -> Unit
    }
}

/** The system may be either, so it shows both. */
@Composable
private fun Preview(looks: Looks) {
    KirigamiTheme(looks == Looks.Dark) { Miniature() }
    if (looks == Looks.System) Box(Modifier.fillMaxSize().clip(corner)) { KirigamiTheme(true) { Miniature() } }
}

private val corner = GenericShape { size, _ -> moveTo(size.width, 0f); lineTo(size.width, size.height); lineTo(0f, size.height); close() }

/** The vault in a few strokes. */
@Composable
private fun Miniature() = KColorSet(ColorSet.View) {
    val colors = Kirigami.Theme
    Column(Modifier.fillMaxSize().background(colors.backgroundColor)) {
        KColorSet(ColorSet.Header) { Box(Modifier.fillMaxWidth().weight(0.18f).background(Kirigami.Theme.backgroundColor)) }
        Column(Modifier.weight(0.82f).padding(8.dp), Arrangement.SpaceEvenly) {
            repeat(3) { index ->
                Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(14.dp).clip(Kirigami.Shapes.corner).background(if (index == 0) colors.highlightColor else colors.separatorColor))
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Box(Modifier.fillMaxWidth(0.8f).height(3.dp).background(colors.textColor))
                        Box(Modifier.fillMaxWidth(0.5f).height(3.dp).background(colors.disabledTextColor))
                    }
                }
            }
        }
    }
}
