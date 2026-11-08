package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import org.kryptopass.android.R
import org.kryptopass.android.vault.CustomRecord
import org.kryptopass.android.vault.EntryContent
import org.kryptopass.android.vault.SecretGenerator
import org.kryptopass.android.vault.TemplateRules
import org.kryptopass.template.Field
import org.kryptopass.template.Section

/**
 * The editor of an item, built from its template: one section per template section and one
 * control per field, chosen by the field's type. A field added to the XML appears here with no
 * code. [errors] are the template's problems keyed `field:<id>`, `custom:<n>` and `item`.
 */
@Composable
internal fun TemplateForm(
    content: EntryContent.Templated,
    errors: Map<String, String>,
    busy: Boolean,
    onContent: (EntryContent.Templated) -> Unit,
) {
    val template = TemplateRules.library.template(content.template)
    if (template == null) {
        InlineMessage("Este tipo no está entre las plantillas de esta versión; sus datos se conservan.", kind = MessageKind.Warning)
        return
    }
    // The section that takes the person's own fields; added fields are stored there.
    val customSection = template.sections.lastOrNull { it.customFields != null }
    for (section in template.sections) {
        val fields = section.fields.filter { it.id != NOTES }
        val takesCustom = section == customSection
        if (fields.isEmpty() && !takesCustom) continue
        SectionTitle(TemplateRules.sectionTitle(section))
        for (field in fields) {
            FieldControl(field, content.list(field.id), errors["field:${field.id}"], !busy) { texts ->
                onContent(content.with(field.id, texts))
            }
        }
        if (takesCustom) AddedFields(section, content, errors, busy, onContent)
    }
    errors["item"]?.let { InlineMessage(it, kind = MessageKind.Error) }
}

private const val NOTES = "notes"

/** One field: the control its type calls for, its catalog label, `*` when required. */
@Composable
private fun FieldControl(field: Field, texts: List<String>, error: String?, enabled: Boolean, onTexts: (List<String>) -> Unit) {
    val label = TemplateRules.label(field) + if (field.required) " *" else ""
    val value = texts.firstOrNull().orEmpty()
    val generator = field.generator?.let { TemplateRules.library.generators[it] }
    var showGenerator by remember { mutableStateOf(false) }
    when {
        // Computed by the app from another field: shown, never typed.
        field.derived -> if (value.isNotEmpty()) {
            FormField(PreviewField(R.string.title, customLabel = label, multiline = field.multiline), value, {}, enabled = false)
        }
        field.multiple -> {
            Text(label, style = MaterialTheme.typography.labelLarge)
            texts.forEachIndexed { index, text ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FormField(PreviewField(R.string.title, secret = field.concealed, customLabel = label), text, { next ->
                        onTexts(texts.toMutableList().also { it[index] = next })
                    }, Modifier.weight(1f), enabled = enabled)
                    HintIconButton("Quitar", Icons.Outlined.Close, enabled = enabled) {
                        onTexts(texts.filterIndexed { i, _ -> i != index })
                    }
                }
            }
            TextButton(enabled = enabled && texts.size < (field.multipleMax ?: Int.MAX_VALUE), onClick = { onTexts(texts + "") }) {
                Icon(Icons.Outlined.Add, null)
                Text("Agregar")
            }
            error?.let { InlineMessage(it, kind = MessageKind.Error) }
        }
        field.type == "choice" -> {
            Text(label, style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (choice in field.choices) {
                    KryptoFilterChip(
                        selected = value == choice,
                        onClick = { if (enabled) onTexts(if (value == choice) emptyList() else listOf(choice)) },
                        label = TemplateRules.optionLabel(choice),
                    )
                }
            }
            error?.let { InlineMessage(it, kind = MessageKind.Error) }
        }
        field.type == "boolean" -> {
            ToggleRow(label, value == "true", enabled = enabled) { checked ->
                onTexts(if (checked) listOf("true") else emptyList())
            }
            error?.let { InlineMessage(it, kind = MessageKind.Error) }
        }
        // The private key is imported on Desktop, never typed on the phone; what is stored stays.
        field.type == "ssh-private-key" -> InlineMessage(
            if (value.isEmpty()) "$label: se importa en Desktop." else "$label: guardada; se cambia en Desktop.",
        )
        else -> {
            val hint = when {
                field.type == "date" && field.precision == "month" -> " (AAAA-MM)"
                field.type == "date" -> " (AAAA-MM-DD)"
                else -> ""
            }
            FormField(
                PreviewField(R.string.title, secret = field.concealed, multiline = field.multiline, customLabel = label + hint),
                value, { next -> onTexts(if (next.isEmpty()) emptyList() else listOf(next)) },
                enabled = enabled, error = error,
            )
            if (generator != null) {
                TextButton(enabled = enabled, onClick = { showGenerator = true }) {
                    Icon(Icons.Outlined.AutoAwesome, null)
                    Text(if (generator.id == "pin") "Generar PIN" else "Generar contraseña")
                }
            }
        }
    }
    if (showGenerator && generator != null) {
        GeneratorDialog(generator, field.generatorLength, onDismiss = { showGenerator = false }) { result ->
            onTexts(listOf(result))
            showGenerator = false
        }
    }
}

@Composable
private fun GeneratorDialog(
    generator: org.kryptopass.template.Generator,
    fieldLength: Int?,
    onDismiss: () -> Unit,
    onGenerate: (String) -> Unit,
) {
    var length by remember { mutableStateOf((fieldLength ?: generator.length).toString()) }
    var selected by remember { mutableStateOf(generator.classes.filterValues { it }.keys.toSet()) }
    var excluded by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val labels = mapOf("lower" to "Minúsculas", "upper" to "Mayúsculas", "digits" to "Números", "symbols" to "Símbolos")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (generator.id == "pin") "Generar PIN" else "Generar contraseña") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Se incluirá al menos un carácter de cada clase seleccionada.")
                OutlinedTextField(length, { length = it; error = null }, label = { Text("Longitud (${generator.minLength}–${generator.maxLength})") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                generator.classes.keys.forEach { id ->
                    val label = labels[id]
                    if (label != null) ToggleRow(label, id in selected) { checked ->
                        selected = if (checked) selected + id else selected - id
                        error = null
                    }
                }
                OutlinedTextField(excluded, { excluded = it; error = null }, label = { Text("Caracteres que quieres excluir") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                error?.let { InlineMessage(it, kind = MessageKind.Error) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
        confirmButton = {
            TextButton(onClick = {
                val count = length.toIntOrNull()
                val result = if (count != null && count in generator.minLength..generator.maxLength)
                    SecretGenerator.generate(count, selected, excluded) else null
                if (result == null) error = "Revisa la longitud, las clases y los caracteres excluidos."
                else onGenerate(result)
            }) { Text("Generar") }
        },
    )
}

/** The fields the person added, in the section the template lets them live in. */
@Composable
private fun AddedFields(
    section: Section,
    content: EntryContent.Templated,
    errors: Map<String, String>,
    busy: Boolean,
    onContent: (EntryContent.Templated) -> Unit,
) {
    fun update(records: List<CustomRecord>) = onContent(content.copy(custom = records))
    content.custom.forEachIndexed { index, record ->
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Campo añadido ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    HintIconButton("Quitar", Icons.Outlined.Close, enabled = !busy) {
                        update(content.custom.filterIndexed { i, _ -> i != index })
                    }
                }
                fun edit(next: CustomRecord) = update(content.custom.toMutableList().also { it[index] = next })
                FormField(PreviewField(R.string.title, customLabel = "Nombre"), record.key, { edit(record.copy(key = it)) }, enabled = !busy)
                FormField(
                    PreviewField(R.string.title, secret = record.concealed, multiline = record.multiline, customLabel = "Valor"),
                    record.value, { edit(record.copy(value = it)) }, enabled = !busy,
                )
                ToggleRow("Ocultar valor", record.concealed, enabled = !busy) { edit(record.copy(concealed = it)) }
                ToggleRow("Permitir varias líneas", record.multiline, enabled = !busy) { edit(record.copy(multiline = it)) }
                errors["custom:$index"]?.let { InlineMessage(it, kind = MessageKind.Error) }
            }
        }
    }
    TextButton(
        enabled = !busy && content.custom.size < (section.customFields ?: 0),
        onClick = { update(content.custom + CustomRecord(UUID.randomUUID().toString(), "", "", false, false)) },
    ) {
        Icon(Icons.Outlined.Add, null)
        Text("Agregar campo")
    }
}
