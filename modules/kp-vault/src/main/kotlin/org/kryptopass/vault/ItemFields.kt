package org.kryptopass.vault

import java.util.UUID
import org.kryptopass.core.CustomField
import org.kryptopass.core.FieldValue
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemIcon
import org.kryptopass.core.ItemState
import org.kryptopass.core.OpenedItem

/** What a value is, to say how it is written, shown and copied. */
enum class ValueKind(val secret: Boolean = false) {
    Text, Person, Email, Phone, Number, Card, Date, Network, Site, Multiline, Notes, Choice, Switch,
    Password(true), Hidden(true), Code(true),
}

/**
 * One value of an item, without the value.
 * @param name the id of the field in its template, `custom:` and an id for one that the person added, or one of [StateField].
 * @param index which one, where a field admits several.
 * @param label null for those of [StateField]: whoever shows them names them.
 */
data class FieldInfo(val name: String, val index: Int, val label: String?, val kind: ValueKind)

/** The names of what an item has outside its fields. */
object StateField {
    const val TITLE = ":title"
    const val FOLDER = ":folder"
    const val FAVORITE = ":favorite"
    const val ICON = ":icon"
}

private const val CUSTOM = "custom:"

/**
 * An item as separate data that can be compared and joined one by one. What is empty is not there. A list is a single
 * datum. The trash is apart: it is about the whole item.
 */
internal typealias ItemData = Map<String, Any>

internal fun OpenedItem.data(): ItemData = data(state, document)

internal fun data(state: ItemState, document: ItemDocument): ItemData = buildMap {
    put(StateField.TITLE, state.title)
    val template = Templates.of(document.template)
    // What is worked out of the private key goes wherever the key goes: on its own it says nothing.
    val follows = if (template?.privateKeyOf(document) == null) emptySet() else template.fields.filter { it.derived }.map { it.id }.toSet()
    val order = template?.fields.orEmpty().map { it.id }
    document.values.entries.sortedBy { (id, _) -> order.indexOf(id).let { if (it < 0) order.size else it } }
        .forEach { (id, value) -> if (id !in follows && value.texts.any(String::isNotEmpty)) put(id, value) }
    document.custom.forEach { put(CUSTOM + it.id, it) }
    state.folder?.let { put(StateField.FOLDER, it) }
    if (state.favorite) put(StateField.FAVORITE, true)
    // The logo of a site is worked out of its address: it was not chosen by anybody.
    state.icon?.takeIf { it !is ItemIcon.Favicon }?.let { put(StateField.ICON, it) }
}

/** Back to an item like [like]. @param others where what follows a private key can be taken from. */
internal fun ItemData.item(like: OpenedItem, trashed: Boolean, others: List<OpenedItem> = emptyList()): Pair<ItemState, ItemDocument> =
    item(like.state, like.document, trashed, others.map { it.document } + like.document)

internal fun ItemData.item(state: ItemState, document: ItemDocument, trashed: Boolean, sources: List<ItemDocument>): Pair<ItemState, ItemDocument> {
    val values = LinkedHashMap<String, FieldValue>()
    val custom = ArrayList<CustomField>()
    for ((name, value) in this) when (value) {
        is FieldValue -> values[name] = value
        is CustomField -> custom += value
    }
    val made = ItemDocument(document.template, document.templateVersion, values, custom)
    val template = Templates.of(document.template)
    val key = template?.privateKeyOf(made)
    val derived = if (template == null || key == null) emptyMap() else {
        val known = sources.firstOrNull { template.privateKeyOf(it) == key }
        val now = SshKey.read(key)
        template.fields.filter { it.derived }.mapNotNull { field ->
            val value = known?.values?.get(field.id) ?: now?.valueOf(field.type)?.let(FieldValue::One)
            value?.let { field.id to it }
        }.toMap()
    }
    return ItemState(
        this[StateField.TITLE] as? String ?: state.title, this[StateField.FOLDER] as? UUID, this[StateField.FAVORITE] == true,
        trashed, state.template, this[StateField.ICON] as? ItemIcon ?: state.icon?.takeIf { it is ItemIcon.Favicon },
    ) to ItemDocument(document.template, document.templateVersion, values + derived, custom)
}

/** What there is of [name] in words, or null if it is empty. A switch is `true` or `false`. */
internal fun textOf(value: Any?, name: String, template: String, folder: (UUID) -> List<String>): String? = when (value) {
    null -> null
    is String -> value
    is UUID -> folder(value).joinToString(" / ").ifEmpty { null }
    is Boolean -> value.toString()
    is ItemIcon.Theme -> value.name
    is ItemIcon.Image -> value.asset.toString().takeLast(8)
    is CustomField -> value.value
    is FieldValue -> value.texts.filter(String::isNotEmpty).joinToString("\n") { Templates.shown(template, name, it) }
    else -> null
}?.ifEmpty { null }

/** What [name] is. [value] is any one that it has, which is all that is known of a field that the person added. */
internal fun infoOf(name: String, template: String, value: Any?, index: Int = 0): FieldInfo = when {
    name == StateField.FAVORITE -> FieldInfo(name, 0, null, ValueKind.Switch)
    name.startsWith(':') -> FieldInfo(name, 0, null, ValueKind.Text)
    value is CustomField -> FieldInfo(name, 0, value.key, value.kind)
    else -> {
        val field = Templates.of(template)?.field(name)
        // One that this version does not know: nothing says that it can be seen.
        if (field == null) FieldInfo(name, index, name, ValueKind.Hidden) else FieldInfo(name, index, Templates.label(field), Templates.kindOf(field))
    }
}

internal val CustomField.kind get() = if (concealed) ValueKind.Hidden else if (multiline) ValueKind.Multiline else ValueKind.Text

/** Each value of the document with something in it, in the order of its template. */
internal fun ItemDocument.eachValue(): List<Pair<FieldInfo, String>> {
    val known = Templates.of(template)?.fields.orEmpty().map { it.id }
    val declared = (known + values.keys).distinct().flatMap { id ->
        values[id]?.texts.orEmpty().mapIndexedNotNull { index, text -> if (text.isEmpty()) null else infoOf(id, template, null, index) to text }
    }
    return declared + custom.filter { it.value.isNotEmpty() }.map { infoOf(CUSTOM + it.id, template, it) to it.value }
}

/** Null if there is nothing there. */
internal fun ItemDocument.value(name: String, index: Int): String? =
    if (name.startsWith(CUSTOM)) custom.firstOrNull { CUSTOM + it.id == name }?.value
    else values[name]?.texts?.getOrNull(index)
