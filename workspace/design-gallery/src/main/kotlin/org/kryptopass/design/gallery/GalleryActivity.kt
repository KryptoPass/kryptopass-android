package org.kryptopass.design.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** Start on a given state with `--ei page 0..3`, `--ez dark true` and `--ez accent true`. */
class GalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val system = isSystemInDarkTheme()
            var dark by rememberSaveable { mutableStateOf(intent.getBooleanExtra("dark", system)) }
            var accent by rememberSaveable { mutableStateOf(intent.getBooleanExtra("accent", false)) }
            SideEffect {
                val transparent = Color.Transparent.toArgb()
                val style = if (dark) SystemBarStyle.dark(transparent) else SystemBarStyle.light(transparent, transparent)
                enableEdgeToEdge(style, style)
                window.isNavigationBarContrastEnforced = false
            }
            KirigamiTheme(dark, if (accent) Color(0xFF9B59B6) else null) {
                Gallery(intent.getIntExtra("page", 0), dark, { dark = !dark }, accent, { accent = !accent })
            }
        }
    }
}

private class Section(val name: String, val icon: KdeIcon)

private val sections = listOf(
    Section("Lista", KdeIcons.SecurityHigh), Section("Controles", KdeIcons.Configure),
    Section("Tokens", KdeIcons.ColorPicker), Section("Iconos", KdeIcons.Favorite),
)

@Composable
private fun Gallery(first: Int, dark: Boolean, toggleDark: () -> Unit, accent: Boolean, toggleAccent: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(first.coerceIn(sections.indices)) }
    var menu by remember { mutableStateOf(false) }
    val notifications = rememberKNotifications()
    val scope = rememberCoroutineScope()
    KScaffold(
        topBar = {
            KTopBar(sections[page].name) {
                KIconButton(KdeIcons.ColorPicker, "Cambiar entre claro y oscuro", toggleDark)
                Box {
                    KIconButton(KdeIcons.OverflowMenu, "Más opciones", { menu = true })
                    KMenu(menu, { menu = false }) {
                        KMenuItem(if (dark) "Tema claro" else "Tema oscuro", { menu = false; toggleDark() }, KdeIcons.ColorPicker)
                        KMenuItem(if (accent) "Azul de Breeze" else "Otro color de énfasis", { menu = false; toggleAccent() }, KdeIcons.Favorite)
                    }
                }
            }
        },
        bottomBar = {
            KBottomBar { sections.forEachIndexed { index, it -> KBottomBarItem(it.name, it.icon, page == index) { page = index } } }
        },
        floatingButton = {
            if (page == 0) KFloatingButton(KdeIcons.ListAdd, "Nuevo elemento", { scope.launch { notifications.show("Elemento creado", "Deshacer") } })
        },
        notifications = notifications,
    ) { padding ->
        Box(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            when (page) { 0 -> ListPage(); 1 -> ControlsPage(); 2 -> TokensPage(); else -> IconsPage() }
        }
    }
}

private class Sample(val title: String, val subtitle: String, val icon: KdeIcon, val starred: Boolean = false)

private val samples = listOf(
    Sample("Correo personal", "ana@example.test", KdeIcons.MailMessage, true),
    Sample("Banco", "ana.martinez", KdeIcons.WalletOpen, true),
    Sample("Servidor de casa", "root en casa.example.test", KdeIcons.NetworkServer),
    Sample("Tarjeta de débito", "Termina en 4242", KdeIcons.ViewFinancialAccountCreditCard),
    Sample("Wi-Fi de la oficina", "WPA2", KdeIcons.NetworkWireless),
    Sample("Ideas para este mes", "Nota", KdeIcons.DocumentEdit),
    Sample("Clave SSH", "ed25519", KdeIcons.UtilitiesTerminal),
    Sample("Editor de fotos", "Licencia", KdeIcons.License),
    Sample("Foro de KDE", "ana", KdeIcons.Globe),
    Sample("Pasaporte", "Identidad", KdeIcons.UserIdentity),
)

@Composable
private fun ListPage() {
    var query by rememberSaveable { mutableStateOf("") }
    var starred by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val visible = samples.filter { (!starred || it.starred) && it.title.contains(query, ignoreCase = true) }
    KSurface(Modifier.fillMaxSize(), framed = false) {
        Column {
            Column(Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(top = Kirigami.Units.largeSpacing)) {
                KSearchField(query, { query = it }, "Buscar en la bóveda", "Borrar búsqueda")
                Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                    KChip("Favoritos", starred, { starred = it }, icon = KdeIcons.Starred)
                    KChip("Papelera", false, {}, icon = KdeIcons.UserTrash)
                }
            }
            KSeparator()
            if (visible.isEmpty()) KPlaceholderMessage(
                "Sin resultados", icon = KdeIcons.EditFind, explanation = "Ningún elemento coincide con la búsqueda.",
                action = KAction("Quitar filtros", KdeIcons.EditClear) { query = ""; starred = false },
            ) else LazyColumn(contentPadding = PaddingValues(top = Kirigami.Units.smallSpacing, bottom = Kirigami.Units.gridUnit * 5)) {
                items(visible, key = { it.title }) { item ->
                    KListItem(
                        item.title, subtitle = item.subtitle, selected = selected == item.title,
                        onClick = { selected = if (selected == item.title) null else item.title },
                        leading = { KIcon(item.icon, null, size = Kirigami.Units.iconSizes.medium) },
                        trailing = if (item.starred) ({ KIcon(KdeIcons.Starred, "Favorito", tint = Kirigami.Theme.disabledTextColor) }) else null,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ControlsPage() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column {
        KTabBar(listOf("Botones", "Formulario", "Mensajes"), tab, { tab = it })
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) { when (tab) { 0 -> Buttons(); 1 -> Form(); else -> Messages() } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Buttons() {
    var dialog by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var order by rememberSaveable { mutableStateOf("Nombre") }
    var name by rememberSaveable { mutableStateOf("Móvil de Ana") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing), verticalArrangement = Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
        KButton("Normal", {}, icon = KdeIcons.EditCopy)
        KButton("Principal", {}, icon = KdeIcons.DialogOk, style = KButtonStyle.Primary)
        KButton("Plano", {}, icon = KdeIcons.ViewHistory, style = KButtonStyle.Flat)
        KButton("Eliminar", {}, icon = KdeIcons.EditDelete, style = KButtonStyle.Danger)
        KButton("Desactivado", {}, enabled = false)
        KButton("Guardando", {}, busy = true)
    }
    KButton("Desbloquear", {}, Modifier.fillMaxWidth(), KdeIcons.ObjectUnlocked, KButtonStyle.Primary)
    val haptics = rememberKHaptics()
    KFormCard(title = "Vibración") {
        KListItem("Acción completada", subtitle = "Copiar, desbloquear, guardar", onClick = haptics::confirm)
        KSeparator()
        KListItem("Acción rechazada", subtitle = "Contraseña incorrecta", onClick = haptics::reject)
    }
    KFormCard(title = "Ventanas") {
        KNavigationItem("Pregunta", { dialog = true })
        KSeparator()
        KNavigationItem("Hoja inferior", { sheet = true })
        KSeparator()
        KNavigationItem("Elegir una opción", { choosing = true }, subtitle = order, icon = KdeIcons.ViewSort)
        KSeparator()
        KNavigationItem("Escribir un nombre", { writing = true }, subtitle = name, icon = KdeIcons.EditRename, badge = KdeIcons.EmblemWarning.takeIf { name.length > 20 })
    }
    if (dialog) KPromptDialog("Eliminar elemento", "«Banco» se moverá a la papelera.", "Eliminar", "Cancelar", { dialog = false }, {})
    if (choosing) KOptionSheet("Ordenar por", listOf("Nombre", "Último cambio", "Cambio más antiguo"), order, { it }, { choosing = false }) { order = it }
    if (writing) KTextSheet("Cambiar nombre", "Nombre", "Guardar", "Escribe un nombre", { writing = false }, { name = it }, name)
    KPageHeader("Una página con un nombre bastante largo", subtitle = "Lo que la sitúa") { KAvatar("U", KdeIcons.Folder, size = 56.dp) }
    KFormCard {
        KExpandableItem("Avanzado", icon = KdeIcons.Tools) {
            KListItem("Tipo", subtitle = "Lo que pocos buscan")
            KSeparator()
            KNavigationItem("Otra página", {})
            KSeparator()
            KNavigationItem("Sin la primera línea", {}, subtitle = "\nNo deja un hueco")
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.gridUnit), verticalAlignment = Alignment.CenterVertically) {
        var open by remember { mutableStateOf(false) }
        var refused by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(false) }
        LaunchedEffect(loading) { if (loading) { delay(1_500); loading = false } }
        KPadlock(open, Modifier.shake(refused), 64.dp, loading)
        KPadlock(false, size = 64.dp, there = false)
        KButton(if (open) "Cerrar" else "Abrir", { open = !open })
        KButton("Negar", { refused++; haptics.reject() })
        KButton("Cargar", { open = false; loading = true })
    }
    KPager(3, { "Lámina ${it + 1} de 3" }) { index, _, offset ->
        KText("Lámina ${index + 1}", Modifier.fillMaxWidth().graphicsLayer { translationX = offset() * 60.dp.toPx() }, align = TextAlign.Center)
    }
    KListSection("Un tramo de una lista")
    var tile by rememberSaveable { mutableStateOf("Cuadro") }
    KChoiceTiles(listOf("Cuadro", "Círculo", "Nada"), tile, { it }, { tile = it }) { shown ->
        KSurface(Modifier.fillMaxSize(), framed = false) {
            Box(contentAlignment = Alignment.Center) { if (shown != "Nada") KIcon(if (shown == "Cuadro") KdeIcons.ObjectLocked else KdeIcons.Globe, null) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.gridUnit), verticalAlignment = Alignment.CenterVertically) {
        var mark by remember { mutableStateOf<KMark?>(null) }
        LaunchedEffect(mark) { if (mark != null) { delay(1_400); mark = null } }
        KMarkedIcon(mark) { KIcon(KdeIcons.ObjectLocked, null) }
        KButton("Marcar", { mark = KMark(KMarkShape.Padlock, true) })
        KTimeRing(0.6f, size = 32.dp)
        KTimeRing(0.1f, size = 32.dp)
    }
    if (sheet) KSheet({ sheet = false }, title = "Nuevo elemento") {
        KListItem("Inicio de sesión", onClick = { sheet = false }, leading = { KIcon(KdeIcons.UserIdentity, null) })
        KListItem("Nota", onClick = { sheet = false }, leading = { KIcon(KdeIcons.DocumentEdit, null) })
        KListItem("Tarjeta de pago", onClick = { sheet = false }, leading = { KIcon(KdeIcons.WalletOpen, null) })
    }
}

@Composable
private fun Form() {
    var name by rememberSaveable { mutableStateOf("Banco") }
    var password by remember { mutableStateOf("ejemplo-1234") }
    var url by rememberSaveable { mutableStateOf("banco,example") }
    var sync by rememberSaveable { mutableStateOf(true) }
    var vpn by rememberSaveable { mutableStateOf(false) }
    var check by rememberSaveable { mutableStateOf(true) }
    var theme by rememberSaveable { mutableIntStateOf(0) }
    var notes by rememberSaveable { mutableStateOf("") }
    var checked by rememberSaveable { mutableStateOf(false) }
    val form = rememberKFormState()
    KForm({ checked = true }, state = form) {
        KTextField(name, { name = it }, "Nombre", error = if (checked && name.isBlank()) "Escribe un nombre" else null)
        KPasswordField(password, { password = it }, "Contraseña", "Mostrar contraseña", "Ocultar contraseña")
        KTextField(notes, { notes = it }, "Notas", placeholder = "Opcional", minLines = 3)
        KTextField(url, { url = it }, "Sitio web", error = if ("." in url) null else "Escribe una dirección válida", keyboardType = KeyboardType.Uri, autoCorrect = false)
        KButton("Guardar", form::submit, Modifier.fillMaxWidth(), KdeIcons.DocumentSave, KButtonStyle.Primary)
    }
    KFormCard(title = "Sincronización") {
        KSwitchItem("Sincronizar", sync, { sync = it }, leading = { KIcon(KdeIcons.FolderSync, null) })
        KSeparator()
        KSwitchItem("Solo por VPN", vpn, { vpn = it }, enabled = sync, leading = { KIcon(KdeIcons.NetworkVpn, null) })
    }
    KFormCard(Modifier.selectableGroup(), "Tema") {
        listOf("Del sistema", "Claro", "Oscuro").forEachIndexed { index, it -> KRadioItem(it, theme == index, { theme = index }) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        KCheckBox(check, { check = it }); KText("Casilla", Modifier.weight(1f))
        KText("Suelto"); KSwitch(vpn, { vpn = it })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Messages() {
    KInlineMessage("Hay una versión más reciente en otro dispositivo.")
    KInlineMessage("Copia de seguridad creada.", type = KMessageType.Positive, closeLabel = "Cerrar", onClose = {})
    KInlineMessage("Esta clave caduca en 5 días.", type = KMessageType.Warning)
    KInlineMessage("No se pudo conectar con el portátil.", type = KMessageType.Error, action = KAction("Reintentar", KdeIcons.ViewRefresh) {})
    var busy by remember { mutableStateOf(KBusyState.Idle) }
    KSurface(Modifier.fillMaxWidth()) {
        KBusyHeader(busy, "Trabajo de ejemplo", notice = { KNoticeRow("Hace falta una decisión", { busy = KBusyState.Idle }) }) {
            KHeading("Cabecera con trabajo de fondo", Modifier.padding(Kirigami.Touch.pageMargin), level = 4)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        KButton("Trabajar", { busy = KBusyState.Working })
        KButton("Terminar", { busy = KBusyState.Done })
        KButton("Fallar", { busy = KBusyState.Failed })
        KButton("Avisar", { busy = KBusyState.Attention })
    }
    KNoticeRow("No se puede conectar", {}, detail = "Con lo que eso causa, si no se entiende solo")
    var pulled by remember { mutableIntStateOf(70) }
    Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.gridUnit), verticalAlignment = Alignment.CenterVertically) {
        KRefreshArrows({ pulled / 100f }, pulled == 100, size = 48.dp)
        KSlider(pulled, { pulled = it }, 0..100, "Cuánto se ha tirado", Modifier.weight(1f))
    }
    KStrengthMeter(pulled / 100f, if (pulled < 40) "Débil" else if (pulled < 70) "Aceptable" else "Muy fuerte", if (pulled < 40) KMessageType.Error else if (pulled < 70) KMessageType.Warning else KMessageType.Positive)
    KProgressBar(0.6f)
    KProgressBar(null)
    KSurface(Modifier.fillMaxWidth()) {
        KPlaceholderMessage("Bóveda vacía", icon = KdeIcons.ObjectLocked, action = KAction("Nuevo elemento", KdeIcons.ListAdd) {})
    }
}

@Composable
private fun TokensPage() = Column(
    Modifier.verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.gridUnit),
) {
    KFormCard(title = "Texto") {
        Column(Modifier.padding(Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.smallSpacing)) {
            (1..4).forEach { KHeading("Título $it", level = it) }
            KText("Texto normal, Noto Sans")
            KText("Texto pequeño", style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor)
            KText("0O 1lI {contraseña}", style = Kirigami.Fonts.fixedWidthFont)
        }
    }
    ColorSet.entries.forEach { set ->
        KHeading(set.name, level = 4, primary = true)
        KSurface(Modifier.fillMaxWidth(), set) {
            val colors = Kirigami.Theme
            Column(Modifier.padding(Kirigami.Units.largeSpacing * 1.5f), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                KText("Texto normal")
                KText("Texto secundario", style = Kirigami.Fonts.smallFont, color = colors.secondaryTextColor)
                Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                    listOf(
                        colors.alternateBackgroundColor, colors.highlightColor, colors.linkColor, colors.visitedLinkColor,
                        colors.positiveTextColor, colors.neutralTextColor, colors.negativeTextColor,
                    ).forEach {
                        Box(Modifier.size(Kirigami.Units.iconSizes.medium).clip(Kirigami.Shapes.corner).background(it).border(Kirigami.Units.border, colors.separatorColor, Kirigami.Shapes.corner))
                    }
                }
            }
        }
    }
}

private val allIcons = KdeIcons::class.java.declaredFields.filter { it.type == KdeIcon::class.java }.map { field ->
    field.isAccessible = true
    field.name to field.get(KdeIcons) as KdeIcon
}

@Composable
private fun IconsPage() = KSurface(Modifier.fillMaxSize(), framed = false) {
    LazyVerticalGrid(GridCells.Adaptive(Kirigami.Units.gridUnit * 5), contentPadding = PaddingValues(Kirigami.Units.largeSpacing)) {
        items(allIcons, key = { it.first }) { (name, icon) ->
            Column(Modifier.padding(Kirigami.Units.largeSpacing), Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally) {
                KIcon(icon, null, size = Kirigami.Units.iconSizes.medium)
                KText(name, style = Kirigami.Fonts.smallFont, align = TextAlign.Center, maxLines = 2)
            }
        }
    }
}
