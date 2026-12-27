package org.kryptopass.screens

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
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** What is being created: the usual ones first. */
@Composable
internal fun TemplateSheet(app: Shell, close: () -> Unit, choose: (Template) -> Unit) = KSheet(close, title = "Nuevo") {
    var all by remember { mutableStateOf(false) }
    val kinds = app.vault.templates.filter { all || it.usual }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = Kirigami.Touch.pageMargin).padding(bottom = Kirigami.Touch.pageMargin), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        kinds.chunked(3).forEach { row ->
            Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                row.forEach { kind ->
                    KSurface(Modifier.weight(1f).fillMaxHeight(), ColorSet.Button) {
                        Column(
                            Modifier.fillMaxWidth().fillMaxHeight().clip(Kirigami.Shapes.card).clickable(role = Role.Button) { close(); choose(kind) }.heightIn(min = 92.dp).padding(Kirigami.Units.largeSpacing),
                            Arrangement.spacedBy(Kirigami.Units.largeSpacing, Alignment.CenterVertically), Alignment.CenterHorizontally,
                        ) {
                            KIcon(kind.id.icon, null, size = Kirigami.Units.iconSizes.medium)
                            KText(kind.title, style = Kirigami.Fonts.smallFont, align = TextAlign.Center)
                        }
                    }
                }
                // The last row keeps the width of the others.
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (!all) KButton("Más tipos", { all = true }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat)
    }
}

@Composable
internal fun EditPage(app: Shell, original: Draft, avatar: Modifier, back: () -> Unit, saved: (ItemId) -> Unit) {
    var draft by remember { mutableStateOf(original) }
    var shown by remember { mutableStateOf(original.fields.filter { !it.extra || it.values.any(String::isNotEmpty) }.map { it.name }.toSet()) }
    var problems by remember { mutableStateOf(emptyMap<String, String>()) }
    var generator by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<DraftField?>(null) }
    var adding by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val folders by app.vault.folders.collectAsState()
    val form = rememberKFormState()
    val isNew = original.id == null
    val leave = { if (draft != original) leaving = true else back() }
    fun put(name: String, values: List<String>) {
        draft = draft.copy(fields = draft.fields.map { if (it.name == name) it.copy(values = values) else it })
        problems = problems - name
    }
    fun save() {
        if (busy) return
        refused = if (draft.title.isBlank()) "Escribe un nombre" else null
        if (refused != null) return
        busy = true
        app.ask({ app.vault.save(draft).also { busy = false } }) { result ->
            refused = result.title
            problems = result.problems
            // What is wrong may be in a field that was still waiting to be added.
            shown = shown + result.problems.keys
            result.id?.let(saved)
        }
    }

    BackHandler(draft != original) { leaving = true }
    KScaffold(
        topBar = {
            SyncHeader(app, interrupts = false) {
                KTopBar(if (isNew) draft.template.title else "Editar", backLabel = "Volver", onBack = leave) {
                    KButton("Guardar", form::submit, Modifier.padding(end = Kirigami.Units.largeSpacing), style = KButtonStyle.Primary, busy = busy)
                }
            }
        },
        notifications = app.notifications,
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding().verticalScroll(rememberScrollState()).padding(Kirigami.Touch.pageMargin),
            Arrangement.spacedBy(Kirigami.Units.gridUnit),
        ) {
            KForm(::save, state = form) {
                // The same places as in the item: nothing moves when it starts being edited.
                Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), verticalAlignment = Alignment.Top) {
                    KAvatar(initial(draft.title, draft.template.id), draft.template.id.icon, avatar, 56.dp)
                    this@KForm.KTextField(draft.title, { draft = draft.copy(title = it); refused = null }, "Nombre", Modifier.weight(1f), error = refused)
                }
                draft.fields.filter { it.name in shown }.forEach { field ->
                    key(field.name) {
                        Column(verticalArrangement = Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
                            val values = field.values.ifEmpty { listOf("") }
                            values.forEachIndexed { index, value ->
                                fun set(text: String) = put(field.name, values.toMutableList().also { it[index] = text })
                                val error = problems[field.name].takeIf { index == values.lastIndex }
                                when (field.type) {
                                    FieldType.Password -> Column {
                                        this@KForm.KTextField(
                                            value, ::set, field.label, monospace = true, keyboardType = KeyboardType.Password, autoCorrect = false, error = error,
                                            trailing = if (field.generated) ({ KIconButton(KdeIcons.ViewRefresh, "Generar otra", { set(app.tools.generate(app.recipe)) }) }) else null,
                                        )
                                        if (field.generated) KButton("Opciones de la contraseña", { generator = field.name }, icon = KdeIcons.Configure, style = KButtonStyle.Flat)
                                    }
                                    FieldType.Hidden -> this@KForm.KPasswordField(value, ::set, field.label, "Mostrar", "Ocultar", error = error)
                                    FieldType.Code -> this@KForm.KTextField(
                                        value, ::set, field.label, placeholder = "Clave que da el sitio", monospace = true, autoCorrect = false, error = error,
                                        trailing = { KIconButton(KdeIcons.ViewBarcodeQr, "Escanear QR", { app.ask(app.tools::scanCode) { set(it) } }) },
                                    )
                                    FieldType.Multiline -> this@KForm.KTextField(value, ::set, field.label, minLines = 8, error = error)
                                    FieldType.Notes -> this@KForm.KTextField(value, ::set, field.label, minLines = 3, error = error)
                                    FieldType.Choice -> KFormCard { KNavigationItem(field.label, { picking = field }, subtitle = field.options.firstOrNull { it.first == value }?.second ?: "Sin elegir", icon = field.type.icon) }
                                    FieldType.Switch -> KFormCard { KSwitchItem(field.label, value == "true", { set(it.toString()) }) }
                                    else -> this@KForm.KTextField(value, ::set, field.label, keyboardType = field.type.keyboard, autoCorrect = field.type == FieldType.Text, error = error)
                                }
                            }
                            if (field.many && values.last().isNotEmpty()) KButton("Añadir otro", { put(field.name, values + "") }, icon = KdeIcons.ListAdd, style = KButtonStyle.Flat)
                        }
                    }
                }
            }
            KFormCard { KNavigationItem("Carpeta", { choosing = true }, subtitle = draft.folder?.name ?: "Ninguna", icon = KdeIcons.Folder) }
            if (draft.fields.any { it.name !in shown }) KButton("Añadir campo", { adding = true }, Modifier.fillMaxWidth(), KdeIcons.ListAdd)
        }
    }
    generator?.let { name -> GeneratorSheet(app, { generator = null }) { put(name, listOf(it)) } }
    picking?.let { field ->
        KOptionSheet(field.label, listOf("") + field.options.map { it.first }, field.values.firstOrNull().orEmpty(), { value -> field.options.firstOrNull { it.first == value }?.second ?: "Sin elegir" }, { picking = null }) { put(field.name, listOf(it)) }
    }
    if (adding) KSheet({ adding = false }, title = "Añadir campo") {
        draft.fields.filter { it.name !in shown }.forEach { field -> KListItem(field.label, onClick = { shown = shown + field.name; adding = false }, leading = { KIcon(field.type.icon, null) }) }
    }
    if (choosing) KOptionSheet("Carpeta", listOf(null) + folders, draft.folder, { it?.name ?: "Ninguna" }, { choosing = false }) { draft = draft.copy(folder = it) }
    if (leaving) KPromptDialog(
        "Descartar cambios", if (isNew) "Este elemento no se ha guardado." else "Los cambios de «${original.title}» se perderán.",
        "Descartar", "Seguir editando", { leaving = false }, back,
    )
}

private val FieldType.keyboard get() = when (this) {
    FieldType.Email, FieldType.Person -> KeyboardType.Email
    FieldType.Phone -> KeyboardType.Phone
    FieldType.Number, FieldType.Card -> KeyboardType.Number
    FieldType.Site -> KeyboardType.Uri
    else -> KeyboardType.Text
}
