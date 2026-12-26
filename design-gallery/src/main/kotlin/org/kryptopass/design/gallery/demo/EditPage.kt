package org.kryptopass.design.gallery.demo

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.kryptopass.design.*

/** What is being created: the six usual kinds first. */
@Composable
internal fun KindSheet(close: () -> Unit, choose: (Kind) -> Unit) = KSheet(close, title = "Nuevo") {
    var all by remember { mutableStateOf(false) }
    val kinds = if (all) Kind.entries else Kind.entries.take(6)
    Column(Modifier.padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        kinds.chunked(3).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                row.forEach { kind ->
                    KSurface(Modifier.weight(1f).fillMaxHeight(), ColorSet.Button) {
                        Column(
                            Modifier.fillMaxWidth().fillMaxHeight().clip(Kirigami.Shapes.card).clickable(role = Role.Button) { close(); choose(kind) }.heightIn(min = 92.dp).padding(Kirigami.Units.largeSpacing),
                            Arrangement.spacedBy(Kirigami.Units.largeSpacing, Alignment.CenterVertically), Alignment.CenterHorizontally,
                        ) {
                            KIcon(kind.icon, null, size = Kirigami.Units.iconSizes.medium)
                            KText(kind.title, style = Kirigami.Fonts.smallFont, align = TextAlign.Center)
                        }
                    }
                }
            }
        }
        if (!all) KButton("Más tipos", { all = true }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat)
    }
}

/** A new item already brings its password. That is not a change of the person, so leaving asks nothing. */
internal fun blank(kind: Kind, folder: String?, recipe: Recipe) =
    Item(-1, "", kind, kind.fields.map { if (it.type == Type.Password && kind == Kind.Login) it.copy(value = recipe.make()) else it }, folder)

@Composable
internal fun EditPage(demo: Demo, original: Item, recipe: Recipe, onRecipe: (Recipe) -> Unit, scope: CoroutineScope, avatar: Modifier, back: () -> Unit, saved: (Int) -> Unit) {
    var draft by remember { mutableStateOf(original) }
    var shown by remember { mutableStateOf(original.fields.filter { !it.added || it.value.isNotEmpty() }.map { it.label }.toSet()) }
    var generator by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    val form = rememberKFormState()
    val isNew = original.id < 0
    val leave = { if (draft != original) leaving = true else back() }
    fun set(label: String, value: String) { draft = draft.copy(fields = draft.fields.map { if (it.label == label) it.copy(value = value, issue = null) else it }) }

    BackHandler(draft != original) { leaving = true }
    KScaffold(
        topBar = {
            SyncHeader(demo.sync, interrupts = false) {
                KTopBar(if (isNew) draft.kind.title else "Editar", backLabel = "Volver", onBack = leave) {
                    KButton("Guardar", form::submit, Modifier.padding(end = Kirigami.Units.largeSpacing), style = KButtonStyle.Primary)
                }
            }
        },
        notifications = demo.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KForm({ checked = true; if (draft.title.isNotBlank()) saved(demo.save(draft)) }, state = form) {
                // The same places as in the item: nothing moves when it starts being edited.
                Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.Top) {
                    KAvatar(draft.initial, draft.kind.icon, avatar, 56.dp)
                    this@KForm.KTextField(draft.title, { draft = draft.copy(title = it) }, "Nombre", Modifier.weight(1f), error = if (checked && draft.title.isBlank()) "Escribe un nombre" else null)
                }
                draft.fields.filter { it.label in shown }.forEach { field ->
                    key(field.label) {
                        when (field.type) {
                            Type.Password -> Column {
                                this@KForm.KTextField(
                                    field.value, { set(field.label, it) }, field.label, monospace = true, keyboardType = KeyboardType.Password, autoCorrect = false,
                                    trailing = { KIconButton(KdeIcons.ViewRefresh, "Generar otra", { set(field.label, recipe.make()) }) },
                                )
                                KButton("Opciones de la contraseña", { generator = field.label }, icon = KdeIcons.Configure, style = KButtonStyle.Flat)
                            }
                            Type.Hidden -> KPasswordField(field.value, { set(field.label, it) }, field.label, "Mostrar", "Ocultar")
                            Type.Code -> KTextField(
                                field.value, { set(field.label, it) }, field.label, placeholder = "Clave que da el sitio", monospace = true, autoCorrect = false,
                                trailing = { KIconButton(KdeIcons.ViewBarcodeQr, "Escanear QR", { scope.launch { demo.notifications.show("Aquí se abrirá la cámara") } }) },
                            )
                            Type.Long -> KTextField(field.value, { set(field.label, it) }, field.label, minLines = if (draft.kind == Kind.Note) 8 else 3)
                            Type.Site -> KTextField(field.value, { set(field.label, it) }, field.label, keyboardType = KeyboardType.Uri, autoCorrect = false)
                            Type.Text -> KTextField(
                                field.value, { set(field.label, it) }, field.label, autoCorrect = field.label != "Usuario",
                                keyboardType = when (field.label) { "Correo", "Usuario" -> KeyboardType.Email; "Teléfono" -> KeyboardType.Phone; "Número" -> KeyboardType.Number; else -> KeyboardType.Text },
                            )
                        }
                    }
                }
            }
            KFormCard { KListItem("Carpeta", subtitle = draft.folder ?: "Ninguna", onClick = { choosing = true }, leading = { KIcon(KdeIcons.Folder, null) }, trailing = { KIcon(KdeIcons.GoNext, null) }) }
            if (draft.fields.any { it.label !in shown }) KButton("Añadir campo", { adding = true }, Modifier.fillMaxWidth(), KdeIcons.ListAdd)
        }
    }
    generator?.let { label -> GeneratorSheet({ generator = null }, recipe, onRecipe, demo::copy) { set(label, it) } }
    if (adding) KSheet({ adding = false }, title = "Añadir campo") {
        draft.fields.filter { it.label !in shown }.forEach { field -> KListItem(field.label, onClick = { shown = shown + field.label; adding = false }, leading = { KIcon(field.icon, null) }) }
    }
    if (choosing) KSheet({ choosing = false }, title = "Carpeta") {
        (listOf(null) + demo.folders).forEach { folder -> KRadioItem(folder ?: "Ninguna", draft.folder == folder, { draft = draft.copy(folder = folder); choosing = false }) }
    }
    if (leaving) KDialog("Descartar cambios", { leaving = false }, buttons = {
        KButton("Seguir editando", { leaving = false })
        KButton("Descartar", { leaving = false; back() }, style = KButtonStyle.Danger)
    }) { KText(if (isNew) "Este elemento no se ha guardado." else "Los cambios de «${original.title}» se perderán.") }
}
