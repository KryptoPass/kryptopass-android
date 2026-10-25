@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.android.R

@Composable
fun EntryEditorScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    val existing = state.entries.find { it.id == route.reference }
    val draft = state.editorDraft(route)
    val kind = draft.kind
    val editorKey = route.draftKey(kind)
    val fields = previewFields(kind)
    fun open(page: Page, context: String = "") = actions.open(UiRoute(page, route.reference, context, editorKey = editorKey))
    PageBody {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            EntryBadge(kind, appearance = draft.appearance, title = draft.title)
            Column(Modifier.weight(1f)) {
                Text(s(kind.title), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = extended.textPrimary)
                Text(s(R.string.editor_hint), style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
            }
            Surface(
                onClick = { open(Page.APPEARANCE) },
                shape = CircleShape,
                color = extended.cardBackground,
                border = if (isDark) null else BorderStroke(1.dp, extended.cardBorder),
                modifier = Modifier.size(44.dp).testTag("entry-appearance"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        Icons.Outlined.Palette,
                        contentDescription = s(R.string.change_icon),
                        tint = extended.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        FormField(PreviewField(R.string.title), draft.title, { draft.title = it }, Modifier.testTag("entry-title"))
        Box(Modifier.testTag("entry-folder")) {
            ActionRow(s(R.string.folder), Icons.Outlined.Folder, state.folders.find { it.id == draft.folder }?.name ?: s(R.string.no_folder)) { open(Page.MOVE_ENTRY, "editor") }
        }
        SectionTitle(s(R.string.entry_information))
        fields.forEachIndexed { index, field ->
            if (field.label !in repeatableLabels(kind)) {
                if (kind == EntryKind.NOTE && field.label == R.string.content) MarkdownEditor(s(field.label), draft.values[index]) { draft.values[index] = it }
                else FormField(field.copy(secret = if (kind == EntryKind.CUSTOM && index % 2 == 1) draft.customHidden else field.secret,
                    multiline = field.multiline || (kind == EntryKind.CUSTOM && index % 2 == 1 && draft.customMultiline)),
                    draft.values[index], { draft.values[index] = it }, Modifier.testTag("entry-field-$index"))
                if (field.label == R.string.password) {
                    TextButton(
                        onClick = { open(Page.PASSWORD_GENERATOR, index.toString()) },
                        colors = ButtonDefaults.textButtonColors(contentColor = extended.accent),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Outlined.AutoAwesome, null, tint = extended.accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(s(R.string.password_generator), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = extended.accent)
                    }
                }
            }
        }
        when (kind) {
            EntryKind.CUSTOM -> {
                ToggleRow(s(R.string.hide_in_detail), draft.customHidden) { draft.customHidden = it }
                ToggleRow(s(R.string.allow_multiple_lines), draft.customMultiline) { draft.customMultiline = it }
                RepeatableFields(draft, listOf(R.string.field_name, R.string.field_value), R.string.add_field)
            }
            EntryKind.IDENTITY -> {
                RepeatableFields(draft, listOf(R.string.document_type, R.string.document_number, R.string.country, R.string.expiry_date), R.string.add_document)
                DraftTextList(draft, R.string.email, R.string.emails, R.string.add_email)
                DraftTextList(draft, R.string.phone, R.string.phones, R.string.add_phone)
            }
            EntryKind.LOGIN -> {
                DraftTextList(draft, R.string.websites, R.string.websites, R.string.add_website)
                ActionRow(s(R.string.read_qr_image), Icons.Outlined.QrCodeScanner, draft.sourceFile.ifEmpty { null }) { open(Page.FILE_PICKER, "qr") }
            }
            EntryKind.WIFI -> ToggleRow(s(R.string.hidden_network), draft.hiddenNetwork) { draft.hiddenNetwork = it }
            EntryKind.SSH -> {
                ActionRow(s(R.string.choose_ssh_file), Icons.Outlined.UploadFile, draft.sourceFile.ifEmpty { s(R.string.no_file_selected) }) { open(Page.FILE_PICKER, "ssh") }
                DraftTextList(draft, R.string.hosts, R.string.hosts, R.string.add_host)
            }
            EntryKind.TOTP -> ActionRow(s(R.string.read_qr_image), Icons.Outlined.QrCodeScanner, draft.sourceFile.ifEmpty { null }) { open(Page.FILE_PICKER, "qr") }
            else -> Unit
        }
        if (kind != EntryKind.NOTE) FormField(PreviewField(R.string.notes, multiline = true), draft.notes, { draft.notes = it }, Modifier.testTag("entry-notes"))
        SectionTitle(s(R.string.access))
        Box(Modifier.testTag("entry-recipients")) {
            ActionRow(s(R.string.recipients), Icons.Outlined.Key, quantityStringResource(R.plurals.access_count, draft.recipients.size, draft.recipients.size)) { open(Page.RECIPIENTS) }
        }
        Box(Modifier.testTag("entry-related")) {
            ActionRow(s(R.string.related_entry), Icons.Outlined.Link, state.entries.find { it.id == draft.relatedEntry }?.title ?: s(R.string.no_related_entry)) { open(Page.MOVE_ENTRY, "related") }
        }
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = extended.cardBackground,
            border = if (isDark) null else BorderStroke(1.dp, extended.cardBorder),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    if (draft.favorite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                    contentDescription = null,
                    tint = if (draft.favorite) Color(0xFFF59E0B) else extended.textSecondary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Marcar como favorito",
                    style = MaterialTheme.typography.bodyLarge,
                    color = extended.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = draft.favorite,
                    onCheckedChange = { draft.favorite = it },
                )
            }
        }
        val canSave = draft.title.isNotBlank() && draft.recipients.isNotEmpty()
        Button(
            onClick = {
                val updated = (existing ?: PreviewEntry("preview-${state.nextEntryId++}", draft.title, kind, draft.folder))
                    .copy(title = draft.title, folder = draft.folder, favorite = draft.favorite, presentation = draft.snapshot())
                actions.saveEntry(route, updated)
            },
            enabled = canSave,
            shape = RoundedCornerShape(25.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = extended.accent,
                contentColor = Color.White,
                disabledContainerColor = if (isDark) Color(0xFF333338) else Color(0xFFD0CFE0),
                disabledContentColor = if (isDark) Color(0xFF666670) else Color(0xFF8E8D9E),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("entry-save"),
        ) {
            Icon(
                Icons.Outlined.Check,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (canSave) Color.White else (if (isDark) Color(0xFF666670) else Color(0xFF8E8D9E)),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Guardar elemento",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (canSave) Color.White else (if (isDark) Color(0xFF666670) else Color(0xFF8E8D9E)),
            )
        }
        if (!canSave) {
            Text(
                text = if (draft.title.isBlank()) "El título es obligatorio para guardar." else "Selecciona al menos una clave en destinatarios.",
                fontSize = 12.sp,
                color = Color(0xFFEF4444),
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun RepeatableFields(draft: EntryDraftUi, labels: List<Int>, addLabel: Int) {
    draft.extraRows.toList().forEach { row -> key(row.id) {
        OutlinedCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s(R.string.additional_fields), Modifier.weight(1f))
                    HintIconButton(s(R.string.move_up), Icons.Outlined.ArrowUpward, Modifier.testTag("extra-${row.id}-up")) {
                        val index = draft.extraRows.indexOfFirst { it.id == row.id }
                        if (index > 0) { draft.extraRows.removeAt(index); draft.extraRows.add(index - 1, row) }
                    }
                    HintIconButton(s(R.string.move_down), Icons.Outlined.ArrowDownward, Modifier.testTag("extra-${row.id}-down")) {
                        val index = draft.extraRows.indexOfFirst { it.id == row.id }
                        if (index < draft.extraRows.lastIndex) { draft.extraRows.removeAt(index); draft.extraRows.add(index + 1, row) }
                    }
                    HintIconButton(s(R.string.remove), Icons.Outlined.Close, Modifier.testTag("extra-${row.id}-remove")) { draft.extraRows.removeAll { it.id == row.id } }
                }
                labels.forEachIndexed { index, label ->
                    FormField(PreviewField(label, secret = draft.kind == EntryKind.CUSTOM && index == 1 && draft.customHidden,
                        multiline = draft.kind == EntryKind.CUSTOM && index == 1 && draft.customMultiline), row.values[index], { value ->
                        val rowIndex = draft.extraRows.indexOfFirst { it.id == row.id }
                        draft.extraRows[rowIndex] = row.copy(values = row.values.toMutableList().apply { this[index] = value })
                    }, Modifier.testTag("extra-${row.id}-field-$index"))
                }
            }
        }
    } }
    OutlinedButton(onClick = { draft.extraRows.add(ExtraFieldUi(draft.nextRow++, List(labels.size) { "" })) },
        modifier = Modifier.fillMaxWidth().testTag("add-extra-field")) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(8.dp)); Text(s(addLabel)) }
}

@Composable
private fun DraftTextList(draft: EntryDraftUi, field: Int, title: Int, addLabel: Int) {
    SectionTitle(s(title))
    draft.lists[field].orEmpty().forEach { row -> key(row.id) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FormField(PreviewField(field), row.value, { value ->
                draft.lists[field] = draft.lists[field].orEmpty().map { if (it.id == row.id) it.copy(value = value) else it }
            }, Modifier.weight(1f).testTag("list-$field-${row.id}"))
            HintIconButton(s(R.string.remove), Icons.Outlined.Close) { draft.lists[field] = draft.lists[field].orEmpty().filter { it.id != row.id } }
        }
    } }
    TextButton(onClick = { draft.lists[field] = draft.lists[field].orEmpty() + TextRowUi(draft.nextRow++, "") },
        modifier = Modifier.testTag("add-list-$field")) { Icon(Icons.Outlined.Add, null); Text(s(addLabel)) }
}

@Composable
fun RepeatableInput(label: String, addLabel: String) {
    val rows = remember { mutableStateListOf("") }
    SectionTitle(label)
    rows.indices.forEach { index -> Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(rows[index], { rows[index] = it }, label = { Text(label) }, modifier = Modifier.weight(1f))
        HintIconButton(s(R.string.remove), Icons.Outlined.Close) { rows.removeAt(index) }
    } }
    TextButton(onClick = { rows.add("") }) { Icon(Icons.Outlined.Add, null); Text(addLabel) }
}

@Composable
fun ChoiceOptions(options: List<String>) {
    var selected by remember { mutableIntStateOf(0) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEachIndexed { index, option -> FilterChip(selected == index, { selected = index }, label = { Text(option) }) }
    }
}

@Composable
fun MarkdownEditor(label: String, value: String, enabled: Boolean = true, onValue: (String) -> Unit) {
    var preview by remember { mutableStateOf(false) }
    var overflow by remember { mutableStateOf(false) }
    SectionTitle(label)
    Row {
        FilterChip(!preview, { preview = false }, label = { Text(s(R.string.edit)) })
        Spacer(Modifier.width(8.dp))
        FilterChip(preview, { preview = true }, label = { Text(s(R.string.preview)) })
    }
    if (preview) OutlinedCard { Column(Modifier.fillMaxWidth().padding(16.dp)) { MarkdownPreview(value) } }
    else {
        FlowRow(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(Triple("B", "**", R.string.format_bold), Triple("I", "*", R.string.format_italic),
                Triple("H", "# ", R.string.format_heading), Triple("•", "- ", R.string.format_list),
                Triple("<>", "`", R.string.format_code)).forEach { (text, marker, labelId) ->
                val hint = s(labelId)
                IconHint(hint) {
                    TextButton(enabled = enabled, onClick = { onValue(value + marker) }, contentPadding = PaddingValues(8.dp),
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).semantics { contentDescription = hint }) {
                        Text(text, fontWeight = if (text == "B") FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            Box {
                HintIconButton(s(R.string.more_formatting), Icons.Outlined.MoreVert, enabled = enabled) { overflow = true }
                DropdownMenu(overflow, onDismissRequest = { overflow = false }) {
                    listOf(R.string.link to "[Texto](https://ejemplo.test)", R.string.quote to "> ", R.string.table to "\n| Columna | Valor |\n| --- | --- |\n| Ejemplo | Texto |", R.string.task_list to "\n- [ ] ", R.string.spoiler to "||texto||", R.string.highlight to "==texto==", R.string.strikethrough to "~~texto~~").forEach { (id, marker) ->
                        DropdownMenuItem(enabled = enabled, text = { Text(s(id)) }, onClick = { onValue(value + marker); overflow = false })
                    }
                }
            }
        }
        OutlinedTextField(value, onValue, enabled = enabled, label = { Text(label) }, modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp), minLines = 6,
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace))
    }
}

@Composable
fun MarkdownPreview(source: String) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        source.lines().forEach { line ->
            when {
                line.startsWith("# ") -> Text(line.removePrefix("# "), style = MaterialTheme.typography.headlineSmall)
                line.startsWith("## ") -> Text(line.removePrefix("## "), style = MaterialTheme.typography.titleLarge)
                line.startsWith("- [ ] ") -> Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(false, null); Text(line.removePrefix("- [ ] ")) }
                line.startsWith("- ") -> Text("• " + line.removePrefix("- "), style = MaterialTheme.typography.bodyLarge)
                line.startsWith("> ") -> Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) { Text(line.removePrefix("> "), modifier = Modifier.padding(12.dp)) }
                line.isNotBlank() -> Text(line.replace("**", ""), style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (source.isBlank()) Text(s(R.string.empty_preview), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
