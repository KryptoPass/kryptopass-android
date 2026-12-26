package org.kryptopass.design.gallery.demo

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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** @param route how it is reached now, in words. Null while there is no connection: why, nobody can know from here. */
internal data class Device(
    val id: Int, val name: String, val icon: KdeIcon, val route: String?, val last: Long,
    val syncs: Boolean = true, val hasKey: Boolean = true, val fingerprint: String = "0000 1111 2222 3333 4444 5555",
) {
    val connected get() = route != null
    fun status(sync: Sync, now: Long) = when {
        !connected -> "Sin conexión. Última vez: ${ago(last, now).lowercase()}"
        !syncs -> "Conectado, sin sincronizar"
        sync.state == KBusyState.Working -> "Conectado, sincronizando"
        else -> "Conectado, al día"
    }
}

internal fun sampleDevices(now: Long = System.currentTimeMillis()) = listOf(
    Device(0, "Portátil de Ana", KdeIcons.ComputerLaptop, "Por la red de casa", now),
    Device(1, "PC de casa", KdeIcons.Computer, null, now - 86_400_000L - 1),
)

/** The green dot repeats what the text says, for a quick look. */
@Composable
internal fun DeviceAvatar(device: Device, modifier: Modifier = Modifier, size: Dp = 36.dp) = Box(modifier) {
    KAvatar(null, device.icon, size = size)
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
internal fun DevicesPage(demo: Demo, now: Long, avatar: @Composable (Device) -> Modifier, open: (Device) -> Unit, link: () -> Unit) {
    var renaming by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        if (demo.devices.isEmpty()) {
            Waiting(Modifier.align(Alignment.CenterHorizontally).padding(top = Kirigami.Units.gridUnit * 2))
            KPlaceholderMessage(
                "Ningún dispositivo", explanation = "Vincula tu PC u otro teléfono para tener la misma bóveda en los dos.",
                action = KAction("Vincular", KdeIcons.ViewBarcodeQr, onClick = link),
            )
        } else {
            ListSection("Vinculados")
            demo.devices.forEach { device ->
                key(device.id) {
                    KListItem(
                        device.name, subtitle = device.status(demo.sync, now), onClick = { open(device) },
                        leading = { DeviceAvatar(device, avatar(device)) }, trailing = { KIcon(KdeIcons.GoNext, null) },
                    )
                }
            }
        }
        ListSection("Este teléfono")
        KListItem(
            demo.ownName, subtitle = "Así lo ven los demás", onClick = { renaming = true },
            leading = { KAvatar(null, KdeIcons.Smartphone) }, trailing = { KIcon(KdeIcons.EditRename, null) },
        )
    }
    if (renaming) RenameSheet(demo.ownName, { renaming = false }) { demo.ownName = it }
}

@Composable
internal fun DevicePage(demo: Demo, device: Device, now: Long, scope: CoroutineScope, avatar: Modifier, back: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var unlinking by remember { mutableStateOf(false) }
    val pull = rememberSyncPull(demo)
    KScaffold(
        topBar = {
            SyncHeader(demo.sync, pull = pull) {
                KTopBar("", backLabel = "Volver", onBack = back) {
                    Box {
                        KIconButton(KdeIcons.OverflowMenu, "Más acciones", { menu = true })
                        KMenu(menu, { menu = false }) {
                            KMenuItem("Cambiar nombre", { menu = false; renaming = true }, KdeIcons.EditRename)
                            KMenuItem(
                                if (device.connected) "Desconectar" else "Volver a conectar",
                                { menu = false; demo.update(device.copy(route = if (device.connected) null else "Por la red de casa", last = now)) },
                                if (device.connected) KdeIcons.NetworkDisconnect else KdeIcons.NetworkConnect,
                            )
                            KMenuItem("Desvincular", { menu = false; unlinking = true }, KdeIcons.EditDelete)
                        }
                    }
                }
            }
        },
        notifications = demo.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.CenterVertically) {
                DeviceAvatar(device, avatar, 56.dp)
                Column {
                    KHeading(device.name, level = 1, primary = true)
                    KText(device.status(demo.sync, now), style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
                }
            }
            KFormCard { Sharing(demo, device, scope) }
            KFormCard {
                KListItem("Conexión", subtitle = device.route ?: "Se conectará sola cuando lo encuentre", leading = { KIcon(KdeIcons.NetworkWireless, null) })
                KSeparator()
                KFieldRow("Huella", "Copiar", { demo.copy(device.fingerprint) }, leading = { KIcon(KdeIcons.Fingerprint, null) }) {
                    KText(device.fingerprint, style = Kirigami.Fonts.fixedWidthFont)
                }
            }
        }
    }
    if (renaming) RenameSheet(device.name, { renaming = false }) { demo.update(device.copy(name = it)) }
    if (unlinking) KDialog("¿Desvincular ${device.name}?", { unlinking = false }, buttons = {
        KButton("Cancelar", { unlinking = false })
        KButton("Desvincular", { unlinking = false; demo.identify("Desvincular ${device.name}") { back(); demo.devices.removeAll { it.id == device.id } } }, style = KButtonStyle.Danger)
    }) {
        KText("Dejará de recibir cambios. Lo que ya tiene guardado se queda allí.")
        if (!device.connected) KText("Ahora no está conectado: desvincula también este teléfono desde ${device.name}.")
    }
}

/** What the other device gets. The same in its page and right after linking it. */
@Composable
internal fun Sharing(demo: Demo, device: Device, scope: CoroutineScope) {
    KSwitchItem("Sincronizar la bóveda", device.syncs, { demo.update(device.copy(syncs = it)); if (it && device.connected) demo.sync.run() }, leading = { KIcon(KdeIcons.FolderSync, null) })
    KSeparator()
    KListItem(
        if (device.hasKey) "Tiene tu clave" else "Enviarle tu clave", enabled = device.hasKey || device.connected,
        subtitle = if (device.hasKey) "ana@example.test" else if (device.connected) "Sin ella no puede abrir la bóveda" else "Cuando se conecte",
        onClick = if (device.hasKey) null else ({ demo.identify("Enviar tu clave") { demo.update(device.copy(hasKey = true)); scope.launch { demo.notifications.show("Clave enviada") } } }),
        leading = { KIcon(KdeIcons.ViewCertificate, null) },
        trailing = { KIcon(if (device.hasKey) KdeIcons.EmblemSuccess else KdeIcons.DocumentSend, null) },
    )
}

@Composable
private fun RenameSheet(name: String, close: () -> Unit, rename: (String) -> Unit) = KSheet(close, title = "Cambiar nombre") {
    var text by remember { mutableStateOf(name) }
    var checked by remember { mutableStateOf(false) }
    val form = rememberKFormState()
    KForm({ checked = true; if (text.isNotBlank()) { rename(text.trim()); close() } }, Modifier.imePadding().padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), form) {
        KTextField(text, { text = it }, "Nombre", error = if (checked && text.isBlank()) "Escribe un nombre" else null)
        KButton("Guardar", form::submit, Modifier.align(Alignment.End), style = KButtonStyle.Primary)
    }
}
