package org.kryptopass.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

@Composable
internal fun Device.status(sync: KBusyState, now: Long) = when {
    !connected -> stringResource(R.string.ui_device_offline, ago(last, now))
    !syncs -> stringResource(R.string.ui_device_not_synced)
    sync == KBusyState.Working -> stringResource(R.string.ui_device_syncing)
    else -> stringResource(R.string.ui_device_synced)
}

/** The green dot repeats what the text says, for a quick look. */
@Composable
internal fun DeviceAvatar(device: Device, modifier: Modifier = Modifier, size: Dp = 36.dp) = Box(modifier) {
    KAvatar(null, device.kind.icon, size = size)
    if (device.connected) Box(
        Modifier.align(Alignment.BottomEnd).offset(3.dp, 3.dp).size(size / 3).background(Kirigami.Theme.backgroundColor, CircleShape)
            .padding(2.dp).background(Kirigami.Theme.positiveTextColor, CircleShape),
    )
}

/** The picture of linking before it begins: this phone, the seven dots unlit and the place of the other one. */
@Composable
private fun Waiting(modifier: Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val color = Kirigami.Theme.disabledTextColor
    KAvatar(null, KdeIcons.Smartphone, size = 64.dp)
    Canvas(Modifier.size(128.dp, 64.dp)) { repeat(7) { drawCircle(color, 3.dp.toPx(), Offset(size.width * (it + 0.5f) / 7, size.height / 2)) } }
    Canvas(Modifier.size(64.dp)) {
        val line = 1.5.dp.toPx()
        drawRoundRect(
            color, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(8.dp.toPx()),
            Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
        )
    }
}

@Composable
internal fun DevicesPage(app: Shell, now: Long, avatar: @Composable (Device) -> Modifier, open: (Device) -> Unit, link: () -> Unit, back: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    val devices by app.devices.linked.collectAsState()
    val ownName by app.devices.ownName.collectAsState()
    val sync = app.busy()
    val pull = rememberSyncPull(app)
    KScaffold(
        topBar = {
            SyncHeader(app, pull = pull) {
                KTopBar(stringResource(R.string.ui_section_devices), backLabel = stringResource(R.string.ui_back), onBack = back) {
                    KIconButton(KdeIcons.ListAdd, stringResource(R.string.ui_link), link)
                }
            }
        },
        notifications = app.notifications,
    ) { padding -> KSurface(Modifier.padding(padding).fillMaxSize().pullDown(pull), framed = false) { Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        if (devices.isEmpty()) {
            Waiting(Modifier.align(Alignment.CenterHorizontally).padding(top = Kirigami.Units.gridUnit * 2))
            KPlaceholderMessage(
                stringResource(R.string.ui_devices_empty), explanation = stringResource(R.string.ui_devices_empty_text),
                action = KAction(stringResource(R.string.ui_link), KdeIcons.ViewBarcodeQr, onClick = link),
            )
        } else {
            KListSection(stringResource(R.string.ui_devices_linked))
            devices.forEach { device ->
                key(device.id) {
                    KNavigationItem(device.name, { open(device) }, subtitle = device.status(sync, now), leading = { DeviceAvatar(device, avatar(device)) })
                }
            }
        }
        KListSection(stringResource(R.string.ui_this_phone))
        KListItem(
            ownName, subtitle = stringResource(R.string.ui_this_phone_text), onClick = { renaming = true },
            leading = { KAvatar(null, KdeIcons.Smartphone) }, trailing = { KIcon(KdeIcons.EditRename, null) },
        )
    } } }
    if (renaming) RenameSheet(ownName, { renaming = false }) { name -> app.ask({ app.devices.renameSelf(name) }) }
}

@Composable
internal fun DevicePage(app: Shell, device: Device, now: Long, avatar: Modifier, back: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var unlinking by remember { mutableStateOf(false) }
    val pull = rememberSyncPull(app)
    KScaffold(
        topBar = {
            SyncHeader(app, pull = pull) {
                KTopBar("", backLabel = stringResource(R.string.ui_back), onBack = back) {
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, stringResource(R.string.ui_more_actions), { menu = true })
                        KMenu(menu, { menu = false }) {
                            KMenuItem(stringResource(R.string.ui_change_name), { menu = false; renaming = true }, KdeIcons.EditRename)
                            KMenuItem(
                                if (device.connected) stringResource(R.string.ui_disconnect) else stringResource(R.string.ui_reconnect),
                                { menu = false; app.connecting { app.ask({ app.devices.connect(device.id, !device.connected) }) } },
                                if (device.connected) KdeIcons.NetworkDisconnect else KdeIcons.NetworkConnect,
                            )
                            KMenuItem(stringResource(R.string.ui_unlink), { menu = false; unlinking = true }, KdeIcons.EditDelete)
                        }
                    }
                }
            }
        },
        notifications = app.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KPageHeader(device.name, subtitle = device.status(app.busy(), now)) { DeviceAvatar(device, avatar, 56.dp) }
            KFormCard { Sharing(app, device) }
            KFormCard {
                KListItem(stringResource(R.string.ui_connection), subtitle = device.route ?: stringResource(R.string.ui_connection_waiting), leading = { KIcon(KdeIcons.NetworkWireless, null) })
                KSeparator()
                KFieldRow(stringResource(R.string.ui_fingerprint), stringResource(R.string.ui_copy), { app.copy(device.fingerprint) }, leading = { KIcon(KdeIcons.Fingerprint, null) }) {
                    KText(device.fingerprint, style = Kirigami.Fonts.fixedWidthFont)
                }
            }
        }
    }
    if (renaming) RenameSheet(device.name, { renaming = false }) { name -> app.ask({ app.devices.rename(device.id, name) }) }
    if (unlinking) KPromptDialog(
        stringResource(R.string.ui_unlink_title, device.name),
        if (device.connected) stringResource(R.string.ui_unlink_text) else stringResource(R.string.ui_unlink_offline_text, device.name),
        stringResource(R.string.ui_unlink), stringResource(R.string.ui_cancel), { unlinking = false }, { app.ask({ app.devices.unlink(device.id) }) { back() } },
    )
}

/** What the other device gets. The same in its page and right after linking it. */
@Composable
internal fun Sharing(app: Shell, device: Device) {
    KSwitchItem(stringResource(R.string.ui_sync_vault), device.syncs, { on -> app.ask({ app.devices.sync(device.id, on) }) }, leading = { KIcon(KdeIcons.FolderSync, null) })
    KSeparator()
    KListItem(
        if (device.key != null) stringResource(R.string.ui_has_your_key) else stringResource(R.string.ui_send_your_key), enabled = device.key != null || device.connected,
        subtitle = device.key ?: if (device.connected) stringResource(R.string.ui_needs_your_key) else stringResource(R.string.ui_when_connected),
        onClick = if (device.key != null) null else ({ app.ask({ app.devices.sendKey(device.id) }) { app.say(R.string.ui_key_sent) } }),
        leading = { KIcon(KdeIcons.ViewCertificate, null) },
        trailing = { KIcon(if (device.key != null) KdeIcons.EmblemSuccess else KdeIcons.DocumentSend, null) },
    )
}

@Composable
private fun RenameSheet(name: String, close: () -> Unit, rename: (String) -> Unit) = KTextSheet(stringResource(R.string.ui_change_name), stringResource(R.string.ui_name), stringResource(R.string.ui_save), stringResource(R.string.ui_missing_name), close, rename, name)
