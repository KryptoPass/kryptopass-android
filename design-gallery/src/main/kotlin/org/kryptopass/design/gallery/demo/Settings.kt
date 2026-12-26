package org.kryptopass.design.gallery.demo

import android.os.Build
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

internal enum class Looks(val title: String) { System("Sistema"), Light("Claro"), Dark("Oscuro") }

internal enum class Part(val title: String, val icon: KdeIcon) {
    Security("Seguridad", KdeIcons.ObjectLocked), Autofill("Autorrelleno", KdeIcons.AutoType), Appearance("Apariencia", KdeIcons.ColorPicker),
    Sync("Sincronización", KdeIcons.FolderSync), Backup("Copias de seguridad", KdeIcons.DocumentSave), Import("Importar", KdeIcons.DocumentImport),
    Advanced("Avanzado", KdeIcons.Tools), About("Acerca de", KdeIcons.HelpAbout),
}

/** What the person chose. How it looks lives in the activity, outside the theme that it changes. */
@Stable
internal class Settings {
    var finger by mutableStateOf(true)
    /** Seconds until what was copied is cleared. Null never does it. */
    var clear by mutableStateOf<Int?>(30)
    var captures by mutableStateOf(false)
    var autofill by mutableStateOf(false)
    var logos by mutableStateOf(false)
    var closed by mutableStateOf(true)
    var onlyVpn by mutableStateOf(false)
    var lanWithVpn by mutableStateOf(true)
    var saved by mutableLongStateOf(System.currentTimeMillis() - 3 * DAY)
    var server by mutableStateOf("sync.example.test")
    var network by mutableStateOf<String?>(null)
}

private fun clearing(seconds: Int?) = if (seconds == null) "Nunca" else "A los $seconds segundos"

/** The colour that Android took from the wallpaper. It exists since Android 12. */
@Composable
internal fun phoneAccent(): Color? =
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) null else Color(LocalContext.current.getColor(android.R.color.system_accent1_500))

/** Under each name, how it is set now: often that is all that somebody came to see. */
@Composable
internal fun SettingsPage(demo: Demo, now: Long, looks: Looks, open: (Part) -> Unit) =
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = Kirigami.Units.largeSpacing)) {
        val set = demo.settings
        Part.entries.forEach { part ->
            KNavigationItem(
                part.title, { open(part) }, icon = part.icon,
                subtitle = when (part) {
                    Part.Security -> if (set.finger) "Abre con la huella" else "Abre con la frase de la clave"
                    Part.Autofill -> if (set.autofill) "Activado" else "Desactivado"
                    Part.Appearance -> if (looks == Looks.System) "Como el sistema" else "Tema ${looks.title.lowercase()}"
                    Part.Sync -> if (set.closed) "También con la app cerrada" else "Solo con la app abierta"
                    Part.Backup -> "Última: ${ago(set.saved, now).lowercase()}"
                    Part.Import -> "Desde otro gestor"
                    Part.Advanced -> "Servidor y red"
                    Part.About -> "Versión 1.0"
                },
            )
        }
    }

private enum class Asking { Clear, Network, Server, Unlink }

@Composable
internal fun SettingPage(
    demo: Demo, part: Part, now: Long, scope: CoroutineScope, looks: MutableState<Looks>, accent: MutableState<Boolean>, openKey: (Int) -> Unit, back: () -> Unit,
) {
    val set = demo.settings
    val pull = rememberSyncPull(demo)
    var asking by remember { mutableStateOf<Asking?>(null) }
    fun say(text: String) { scope.launch { demo.notifications.show(text) } }
    KScaffold(
        topBar = { SyncHeader(demo.sync, pull = pull) { KTopBar(part.title, backLabel = "Volver", onBack = back) } },
        notifications = demo.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().pullDown(pull).verticalScroll(rememberScrollState()).padding(padding).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            when (part) {
                Part.Security -> KFormCard {
                    KSwitchItem("Abrir con la huella", set.finger, { on -> demo.identify("Abrir con la huella") { set.finger = on } }, leading = { KIcon(KdeIcons.Fingerprint, null) })
                    KSeparator()
                    KNavigationItem("Borrar lo copiado", { asking = Asking.Clear }, subtitle = clearing(set.clear), icon = KdeIcons.EditPaste)
                    KSeparator()
                    KSwitchItem("Permitir capturas de pantalla", set.captures, { set.captures = it }, leading = { KIcon(KdeIcons.CameraPhoto, null) })
                }
                Part.Autofill -> KFormCard {
                    KSwitchItem("Rellenar en otras apps", set.autofill, { set.autofill = it; if (it) say("Aquí Android pedirá elegir KryptoPass") }, leading = { KIcon(KdeIcons.AutoType, null) })
                }
                Part.Appearance -> {
                    KChoiceTiles(Looks.entries, looks.value, Looks::title, { looks.value = it }) { Preview(it) }
                    KFormCard {
                        if (phoneAccent() != null) {
                            KSwitchItem("Color del fondo de pantalla", accent.value, { accent.value = it }, leading = { KIcon(KdeIcons.ColorPicker, null) })
                            KSeparator()
                        }
                        KSwitchItem("Iconos de los sitios", set.logos, { set.logos = it }, subtitle = "Se descargan de cada web", leading = { KIcon(KdeIcons.Globe, null) })
                    }
                }
                Part.Sync -> KFormCard {
                    KSwitchItem("Con la app cerrada", set.closed, { set.closed = it }, subtitle = "Deja una notificación fija", leading = { KIcon(KdeIcons.Notifications, null) })
                    KSeparator()
                    KSwitchItem("Solo por VPN", set.onlyVpn, { set.onlyVpn = it }, leading = { KIcon(KdeIcons.NetworkVpn, null) })
                    KSeparator()
                    KSwitchItem("Red local con VPN", set.lanWithVpn, { set.lanWithVpn = it }, leading = { KIcon(KdeIcons.NetworkWireless, null) })
                }
                Part.Backup -> KFormCard {
                    KNavigationItem(
                        "Guardar una copia", { demo.identify("Guardar una copia de la bóveda") { set.saved = now; say("Copia guardada") } },
                        subtitle = "Última: ${ago(set.saved, now).lowercase()}", icon = KdeIcons.DocumentSave,
                    )
                    KSeparator()
                    demo.keys.firstOrNull { it.vault }?.let { key ->
                        KNavigationItem("Clave que la abre", { openKey(key.id) }, subtitle = key.name, icon = KdeIcons.ViewCertificate)
                        KSeparator()
                    }
                    KNavigationItem("Restaurar una copia", { say("Aquí se elegirá el archivo") }, icon = KdeIcons.EditUndo)
                }
                Part.Import -> KFormCard {
                    listOf("KeePass", "Bitwarden", "1Password", "Google", "Otro archivo").forEachIndexed { index, name ->
                        if (index > 0) KSeparator()
                        KNavigationItem(name, { say("Aquí se elegirá el archivo") }, icon = if (name == "Otro archivo") KdeIcons.DocumentOpen else KdeIcons.WalletOpen)
                    }
                }
                Part.Advanced -> {
                    KFormCard {
                        KNavigationItem("Servidor", { asking = Asking.Server }, subtitle = set.server, icon = KdeIcons.NetworkServer)
                        KSeparator()
                        KNavigationItem("Interfaz de red local", { asking = Asking.Network }, subtitle = set.network ?: "Todas", icon = KdeIcons.NetworkWireless)
                    }
                    if (demo.devices.isNotEmpty()) KFormCard { KNavigationItem("Desvincular todos los dispositivos", { asking = Asking.Unlink }, icon = KdeIcons.NetworkDisconnect) }
                }
                Part.About -> KFormCard {
                    KListItem("KryptoPass", subtitle = "Versión 1.0", leading = { KIcon(KdeIcons.WalletOpen, null) })
                    KSeparator()
                    KListItem("Licencia", subtitle = "GPL-3.0 o posterior", leading = { KIcon(KdeIcons.License, null) })
                    KSeparator()
                    KListItem("Iconos y colores", subtitle = "Breeze, de KDE", leading = { KIcon(KdeIcons.ColorPicker, null) })
                    KSeparator()
                    KNavigationItem("Código fuente", { say("Aquí se abrirá el navegador") }, icon = KdeIcons.FormatTextCode)
                }
            }
        }
    }
    val close = { asking = null }
    when (asking) {
        Asking.Clear -> KOptionSheet("Borrar lo copiado", listOf(15, 30, 60, null), set.clear, ::clearing, close) { set.clear = it }
        Asking.Network -> KOptionSheet("Interfaz de red local", listOf(null, "wlan0"), set.network, { it ?: "Todas" }, close) { set.network = it }
        Asking.Server -> KTextSheet("Servidor", "Dirección", "Guardar", "Escribe una dirección", close, { set.server = it }, set.server)
        Asking.Unlink -> KPromptDialog("¿Desvincular todos?", "La bóveda y tus claves se quedan en este teléfono.", "Desvincular", "Cancelar", close, {
            demo.identify("Desvincular todos los dispositivos") { demo.devices.clear(); say("Ningún dispositivo vinculado") }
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
