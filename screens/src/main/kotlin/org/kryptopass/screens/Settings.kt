package org.kryptopass.screens

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

private val Looks.title get() = when (this) { Looks.System -> "Sistema"; Looks.Light -> "Claro"; Looks.Dark -> "Oscuro" }
private val Source.title get() = when (this) { Source.KeePass -> "KeePass"; Source.Bitwarden -> "Bitwarden"; Source.OnePassword -> "1Password"; Source.Google -> "Google"; Source.Other -> "Otro archivo" }

internal enum class Part(val title: String, val icon: KdeIcon) {
    Security("Seguridad", KdeIcons.ObjectLocked), Autofill("Autorrelleno", KdeIcons.AutoType), Appearance("Apariencia", KdeIcons.ColorPicker),
    Sync("Sincronización", KdeIcons.FolderSync), Backup("Copias de seguridad", KdeIcons.DocumentSave), Import("Importar", KdeIcons.DocumentImport),
    Advanced("Avanzado", KdeIcons.Tools), About("Acerca de", KdeIcons.HelpAbout),
}

private fun clearing(seconds: Int?) = if (seconds == null) "Nunca" else "A los $seconds segundos"

/** The colour that Android took from the wallpaper. It exists since Android 12. */
@Composable
internal fun phoneAccent(): Color? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null else colorResource(android.R.color.system_accent1_500)

/** Under each name, how it is set now: often that is all that somebody came to see. */
@Composable
internal fun SettingsPage(app: Shell, now: Long, open: (Part) -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        val set by app.settings.choices.collectAsState()
        Part.entries.forEach { part ->
            KNavigationItem(
                part.title, { open(part) }, icon = part.icon,
                subtitle = when (part) {
                    Part.Security -> if (set.finger) "Abre con la huella" else "Abre con la contraseña"
                    Part.Autofill -> if (set.autofill) "Activado" else "Desactivado"
                    Part.Appearance -> if (set.looks == Looks.System) "Como el sistema" else "Tema ${set.looks.title.lowercase()}"
                    Part.Sync -> if (set.background) "También con la app cerrada" else "Solo con la app abierta"
                    Part.Backup -> "Última: " + (set.saved?.let { ago(it, now).lowercase() } ?: "ninguna")
                    Part.Import -> "Desde otro gestor"
                    Part.Advanced -> "Servidor y red"
                    Part.About -> "Versión ${app.settings.version}"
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
    val pull = rememberSyncPull(app)
    var asking by remember { mutableStateOf<Asking?>(null) }
    val keys by app.keys.all.collectAsState()
    val devices by app.devices.linked.collectAsState()
    KScaffold(
        topBar = { SyncHeader(app, pull = pull) { KTopBar(part.title, backLabel = "Volver", onBack = back) } },
        notifications = app.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            when (part) {
                Part.Security -> KFormCard {
                    KSwitchItem("Abrir con la huella", set.finger, { on -> app.ask({ app.settings.finger(on) }) }, leading = { KIcon(KdeIcons.Fingerprint, null) })
                    KSeparator()
                    KNavigationItem("Borrar lo copiado", { asking = Asking.Clear }, subtitle = clearing(set.clear), icon = KdeIcons.EditPaste)
                    KSeparator()
                    KSwitchItem("Permitir capturas de pantalla", set.captures, { on -> change { it.copy(captures = on) } }, leading = { KIcon(KdeIcons.CameraPhoto, null) })
                }
                Part.Autofill -> KFormCard {
                    KSwitchItem("Rellenar en otras apps", set.autofill, { on -> app.ask({ app.settings.autofill(on) }) }, leading = { KIcon(KdeIcons.AutoType, null) })
                }
                Part.Appearance -> {
                    KChoiceTiles(Looks.entries, set.looks, { it.title }, { looks -> change { it.copy(looks = looks) } }) { Preview(it) }
                    KFormCard {
                        if (phoneAccent() != null) {
                            KSwitchItem("Color del fondo de pantalla", set.accent, { on -> change { it.copy(accent = on) } }, leading = { KIcon(KdeIcons.ColorPicker, null) })
                            KSeparator()
                        }
                        KSwitchItem("Iconos de los sitios", set.logos, { on -> change { it.copy(logos = on) } }, subtitle = "Se descargan de cada web", leading = { KIcon(KdeIcons.Globe, null) })
                    }
                }
                Part.Sync -> KFormCard {
                    KSwitchItem("Con la app cerrada", set.background, { on -> change { it.copy(background = on) } }, subtitle = "Deja una notificación fija", leading = { KIcon(KdeIcons.Notifications, null) })
                    KSeparator()
                    KSwitchItem("Solo por VPN", set.onlyVpn, { on -> change { it.copy(onlyVpn = on) } }, leading = { KIcon(KdeIcons.NetworkVpn, null) })
                    KSeparator()
                    KSwitchItem("Red local con VPN", set.lanWithVpn, { on -> change { it.copy(lanWithVpn = on) } }, leading = { KIcon(KdeIcons.NetworkWireless, null) })
                }
                Part.Backup -> KFormCard {
                    KNavigationItem(
                        "Guardar una copia", { app.ask(app.settings::backUp) { app.say("Copia guardada") } },
                        subtitle = "Última: " + (set.saved?.let { ago(it, now).lowercase() } ?: "ninguna"), icon = KdeIcons.DocumentSave,
                    )
                    KSeparator()
                    keys.firstOrNull { it.vault }?.let { key ->
                        KNavigationItem("Clave que la abre", { openKey(key.id) }, subtitle = key.name, icon = KdeIcons.ViewCertificate)
                        KSeparator()
                    }
                    KNavigationItem("Restaurar una copia", { app.ask(app.settings::restore) { app.say("Bóveda restaurada") } }, icon = KdeIcons.EditUndo)
                }
                Part.Import -> KFormCard {
                    Source.entries.forEachIndexed { index, source ->
                        if (index > 0) KSeparator()
                        KNavigationItem(source.title, { app.ask({ app.settings.import(source) }) }, icon = if (source == Source.Other) KdeIcons.DocumentOpen else KdeIcons.WalletOpen)
                    }
                }
                Part.Advanced -> {
                    KFormCard {
                        KNavigationItem("Servidor", { asking = Asking.Server }, subtitle = set.server, icon = KdeIcons.NetworkServer)
                        KSeparator()
                        KNavigationItem("Interfaz de red local", { asking = Asking.Network }, subtitle = set.network ?: "Todas", icon = KdeIcons.NetworkWireless)
                    }
                    if (devices.isNotEmpty()) KFormCard { KNavigationItem("Desvincular todos los dispositivos", { asking = Asking.Unlink }, icon = KdeIcons.NetworkDisconnect) }
                }
                Part.About -> KFormCard {
                    KListItem("KryptoPass", subtitle = "Versión ${app.settings.version}", leading = { KIcon(KdeIcons.WalletOpen, null) })
                    KSeparator()
                    KListItem("Licencia", subtitle = "GPL-3.0 o posterior", leading = { KIcon(KdeIcons.License, null) })
                    KSeparator()
                    KListItem("Iconos y colores", subtitle = "Breeze, de KDE", leading = { KIcon(KdeIcons.ColorPicker, null) })
                    KSeparator()
                    KNavigationItem("Código fuente", app.tools::openSource, icon = KdeIcons.FormatTextCode)
                }
            }
        }
    }
    val close = { asking = null }
    when (asking) {
        Asking.Clear -> KOptionSheet("Borrar lo copiado", listOf(15, 30, 60, null), set.clear, ::clearing, close) { time -> change { it.copy(clear = time) } }
        Asking.Network -> KOptionSheet("Interfaz de red local", listOf(null) + app.settings.networks, set.network, { it ?: "Todas" }, close) { name -> change { it.copy(network = name) } }
        Asking.Server -> KTextSheet("Servidor", "Dirección", "Guardar", "Escribe una dirección", close, { address -> change { it.copy(server = address) } }, set.server)
        Asking.Unlink -> KPromptDialog("¿Desvincular todos?", "La bóveda y tus claves se quedan en este teléfono.", "Desvincular", "Cancelar", close, {
            app.ask(app.devices::unlinkAll) { app.say("Ningún dispositivo vinculado") }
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
