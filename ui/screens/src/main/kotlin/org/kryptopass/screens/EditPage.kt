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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.kryptopass.design.*
import org.kryptopass.screens.api.*

/** What is being created: the usual ones first. */
@Composable
internal fun TemplateSheet(app: Shell, close: () -> Unit, choose: (Template) -> Unit) = KSheet(close, title = stringResource(R.string.ui_new)) {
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
        if (!all) KButton(stringResource(R.string.ui_more_types), { all = true }, Modifier.fillMaxWidth(), style = KButtonStyle.Flat)
    }
}

@Composable
internal fun EditPage(app: Shell, original: Draft, avatar: Modifier, back: () -> Unit, saved: (ItemId) -> Unit) {
    var draft by remember { mutableStateOf(original) }
    val icon = remember { original.id?.let { id -> app.vault.items.value?.firstOrNull { it.id == id } }?.icon }
    var shown by remember { mutableStateOf(original.fields.filter { !it.extra || it.values.any(String::isNotEmpty) }.map { it.name }.toSet()) }
    var problems by remember { mutableStateOf(emptyMap<String, String>()) }
    var generator by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<DraftField?>(null) }
    var adding by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var refused by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Only for this item: what a strange site asks for must not make the next ones weaker.
    var recipe by remember { mutableStateOf(SecretRecipe()) }
    val address = draft.fields.firstOrNull { it.type == FieldType.Site }?.values?.firstOrNull(String::isNotBlank)
    val form = rememberKFormState()
    val isNew = original.id == null
    val leave = { if (draft != original) leaving = true else back() }
    fun put(name: String, values: List<String>) {
        draft = draft.copy(fields = draft.fields.map { if (it.name == name) it.copy(values = values) else it })
        problems = problems - name
    }
    fun save() {
        if (busy) return
        refused = if (draft.title.isBlank()) app.text(R.string.ui_missing_name) else null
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
                KTopBar(if (isNew) draft.template.title else stringResource(R.string.ui_edit), backLabel = stringResource(R.string.ui_back), onBack = leave) {
                    KButton(stringResource(R.string.ui_save), form::submit, Modifier.padding(end = Kirigami.Units.largeSpacing), style = KButtonStyle.Primary, busy = busy)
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
                    ItemAvatar(app.icons, icon, initial(draft.title, draft.template.id), draft.template.id.icon, avatar, 56.dp)
                    this@KForm.KTextField(draft.title, { draft = draft.copy(title = it); refused = null }, stringResource(R.string.ui_name), Modifier.weight(1f), error = refused)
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
                                            trailing = if (field.generated) ({ KIconButton(KdeIcons.ViewRefresh, stringResource(R.string.ui_make_another), { app.ask({ app.tools.make(recipe, address) }) { if (it.notice != null) generator = field.name else { app.tools.used(recipe); set(it.secret) } } }) }) else null,
                                        )
                                        if (field.generated) KButton(stringResource(R.string.ui_password_options), { generator = field.name }, icon = KdeIcons.Configure, style = KButtonStyle.Flat)
                                    }
                                    FieldType.Hidden -> this@KForm.KPasswordField(value, ::set, field.label, stringResource(R.string.ui_show), stringResource(R.string.ui_hide), error = error)
                                    FieldType.Code -> this@KForm.KTextField(
                                        value, ::set, field.label, placeholder = stringResource(R.string.ui_code_key_hint), monospace = true, autoCorrect = false, error = error,
                                        trailing = { KIconButton(KdeIcons.ViewBarcodeQr, stringResource(R.string.ui_scan_qr), { app.ask(app.tools::scanCode) { set(it) } }) },
                                    )
                                    FieldType.Multiline -> this@KForm.KTextField(value, ::set, field.label, minLines = 8, error = error)
                                    FieldType.Notes -> this@KForm.KTextField(value, ::set, field.label, minLines = 3, error = error)
                                    FieldType.Choice -> KFormCard { KNavigationItem(field.label, { picking = field }, subtitle = field.options.firstOrNull { it.first == value }?.second ?: stringResource(R.string.ui_not_chosen), icon = field.type.icon) }
                                    FieldType.Switch -> KFormCard { KSwitchItem(field.label, value == "true", { set(it.toString()) }) }
                                    else -> this@KForm.KTextField(value, ::set, field.label, keyboardType = field.type.keyboard, autoCorrect = field.type == FieldType.Text, error = error)
                                }
                            }
                            if (field.many && values.last().isNotEmpty()) KButton(stringResource(R.string.ui_add_other), { put(field.name, values + "") }, icon = KdeIcons.ListAdd, style = KButtonStyle.Flat)
                        }
                    }
                }
            }
            KFormCard { KNavigationItem(stringResource(R.string.ui_folder), { choosing = true }, subtitle = draft.folder?.name ?: stringResource(R.string.ui_none), icon = KdeIcons.Folder) }
            if (draft.fields.any { it.name !in shown }) KButton(stringResource(R.string.ui_add_field), { adding = true }, Modifier.fillMaxWidth(), KdeIcons.ListAdd)
        }
    }
    generator?.let { name -> GeneratorSheet(app, recipe, { recipe = it }, { generator = null }, address) { put(name, listOf(it)) } }
    picking?.let { field ->
        KOptionSheet(field.label, listOf("") + field.options.map { it.first }, field.values.firstOrNull().orEmpty(), { value -> field.options.firstOrNull { it.first == value }?.second ?: stringResource(R.string.ui_not_chosen) }, { picking = null }) { put(field.name, listOf(it)) }
    }
    if (adding) KSheet({ adding = false }, title = stringResource(R.string.ui_add_field)) {
        draft.fields.filter { it.name !in shown }.forEach { field -> KListItem(field.label, onClick = { shown = shown + field.name; adding = false }, leading = { KIcon(field.type.icon, null) }) }
    }
    if (choosing) FolderSheet(app, stringResource(R.string.ui_folder), draft.folder?.id, stringResource(R.string.ui_none), { choosing = false }) { draft = draft.copy(folder = it) }
    if (leaving) KPromptDialog(
        stringResource(R.string.ui_discard_changes), if (isNew) stringResource(R.string.ui_discard_new_text) else stringResource(R.string.ui_discard_text, original.title),
        stringResource(R.string.ui_discard), stringResource(R.string.ui_keep_editing), { leaving = false }, back,
    )
}

private val FieldType.keyboard get() = when (this) {
    FieldType.Email, FieldType.Person -> KeyboardType.Email
    FieldType.Phone -> KeyboardType.Phone
    FieldType.Number, FieldType.Card -> KeyboardType.Number
    FieldType.Site -> KeyboardType.Uri
    else -> KeyboardType.Text
}
