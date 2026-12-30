package org.kryptopass.vault

import java.util.UUID
import org.kryptopass.core.CustomField
import org.kryptopass.core.FieldValue
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemState
import org.kryptopass.core.OpenedItem
import org.kryptopass.template.Issue

private const val MAX_TITLE = 512

/** What can be typed. What is worked out of another field, or is not known, is not here, and saving keeps it. */
internal fun formOf(id: UUID?, template: String, title: String, folder: UUID?, document: ItemDocument?): EntryForm {
    val known = Templates.of(template)
    val fields = known?.fields.orEmpty().filter { !it.derived }.map { field ->
        FormField(
            field.id, Templates.label(field), Templates.kindOf(field), document?.list(field.id).orEmpty(), field.multiple,
            Templates.waits(known!!, field), Templates.options(field), field.generator != null,
        )
    }
    val added = document?.custom.orEmpty().map { FormField("custom:" + it.id, it.key, it.kind, listOf(it.value)) }
    return EntryForm(id, template, title, folder, fields + added)
}

/** @param base what it was opened from; null for a new one. @return as it would be stored. */
internal fun filled(form: EntryForm, base: OpenedItem?): Pair<ItemState, ItemDocument> {
    val template = Templates.of(form.template)
    val state = base?.state ?: ItemState("", null, favorite = false, trashed = false, form.template, icon = null)
    val document = base?.document ?: ItemDocument.empty(form.template, template?.version?.toLong() ?: 1)
    val data = LinkedHashMap(data(state, document))
    fun set(name: String, value: Any?) { if (value == null) data.remove(name) else data[name] = value }
    set(StateField.TITLE, form.title.trim())
    set(StateField.FOLDER, form.folder)
    for (field in form.fields) {
        val texts = field.values.filter { it.isNotBlank() }
        val before = data[field.name]
        val declared = template?.field(field.name)
        when {
            before is CustomField -> set(field.name, texts.firstOrNull()?.let { before.copy(value = it) })
            declared == null || declared.derived -> {}
            declared.multiple -> set(field.name, texts.takeIf { it.isNotEmpty() }?.let(FieldValue::Many))
            else -> set(field.name, texts.firstOrNull()?.let(FieldValue::One))
        }
    }
    val (now, written) = data.item(state, document, state.trashed, listOf(document))
    return now to Templates.normalized(written)
}

internal fun titleProblem(title: String): Problem? = when {
    title.isBlank() -> Problem(Issue.REQUIRED)
    title.toByteArray().size > MAX_TITLE -> Problem(Issue.TOO_LONG, MAX_TITLE)
    title.any { Character.isISOControl(it) } -> Problem(Issue.INVALID_CHARACTERS)
    else -> null
}
