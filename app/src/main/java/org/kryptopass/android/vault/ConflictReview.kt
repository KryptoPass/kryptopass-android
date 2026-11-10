package org.kryptopass.android.vault

import org.kryptopass.vault.CustomField
import org.kryptopass.vault.FieldValue
import org.kryptopass.vault.ItemConflict
import org.kryptopass.vault.ItemDocument
import org.kryptopass.vault.ItemIcon
import org.kryptopass.vault.ItemState

/** A difference holds only values already decrypted for this short-lived review. */
internal class ConflictRow(
    val key: String,
    val label: String,
    val first: String,
    val second: String,
    val concealed: Boolean,
    val suggested: Int?,
) {
    override fun toString() = "ConflictRow(<redacted>)"
}

internal class ConflictReview(val conflict: ItemConflict, folders: List<LocalFolder>) {
    private val first = conflict.first
    private val second = conflict.second
    private val base = conflict.base
    private val template = TemplateRules.library.template(first.document.template)
    val rows: List<ConflictRow>

    init {
        val result = ArrayList<ConflictRow>()
        fun <T> add(key: String, label: String, a: T?, b: T?, original: T?, concealed: Boolean = false, text: (T?) -> String) {
            if (a == b) return
            val suggested = when {
                base != null && original == a -> 1
                base != null && original == b -> 0
                concealed -> null
                else -> 0 // The first side has the newer logical clock.
            }
            result += ConflictRow(key, label, text(a), text(b), concealed, suggested)
        }
        fun folder(id: java.util.UUID?) = id?.let { wanted -> folders.firstOrNull { it.id == wanted.toString() }?.path?.joinToString(" / ") ?: "Carpeta no disponible" } ?: "Sin carpeta"
        fun icon(value: ItemIcon?) = when (value) {
            null -> "Automático"
            is ItemIcon.Theme -> value.name
            is ItemIcon.Favicon -> value.host
            is ItemIcon.Image -> "Imagen ${value.asset.toString().takeLast(8)}"
        }
        add("title", "Título", first.state.title, second.state.title, base?.state?.title) { it.orEmpty() }
        add("folder", "Carpeta", first.state.folder, second.state.folder, base?.state?.folder) { folder(it) }
        add("favorite", "Favorito", first.state.favorite, second.state.favorite, base?.state?.favorite) { if (it == true) "Sí" else "No" }
        add("trashed", "En papelera", first.state.trashed, second.state.trashed, base?.state?.trashed) { if (it == true) "Sí" else "No" }
        add("icon", "Icono", first.state.icon, second.state.icon, base?.state?.icon) { icon(it) }
        val ids = (template?.fields.orEmpty().map { it.id } + first.document.values.keys + second.document.values.keys).distinct()
        val sshChanged = first.document.values["private-key"] != second.document.values["private-key"] &&
            template?.field("private-key")?.type == "ssh-private-key"
        for (id in ids) {
            val field = template?.field(id)
            // The derived public key and fingerprint travel with the private key selected below.
            if (sshChanged && field?.derived == true) continue
            fun text(value: FieldValue?) = value?.texts?.joinToString("\n") { item ->
                if (field != null) TemplateRules.display(field, item) else item
            }.orEmpty()
            add("field:$id", field?.let(TemplateRules::label) ?: id, first.document.values[id], second.document.values[id],
                base?.document?.values?.get(id), field?.concealed == true, ::text)
        }
        val customIds = (first.document.custom.map { it.id } + second.document.custom.map { it.id }).distinct()
        for (id in customIds) {
            val a = first.document.custom.firstOrNull { it.id == id }
            val b = second.document.custom.firstOrNull { it.id == id }
            val original = base?.document?.custom?.firstOrNull { it.id == id }
            fun text(value: CustomField?) = value?.let { "${it.key}: ${it.value}\nSección: ${it.section} · ${if (it.concealed) "oculto" else "visible"} · ${if (it.multiline) "varias líneas" else "una línea"}" }.orEmpty()
            add("custom:$id", "Campo añadido", a, b, original, a?.concealed == true || b?.concealed == true, ::text)
        }
        rows = result
    }

    /** The choices apply to complete field values, including list shape and custom-field metadata. */
    fun combine(choices: Map<String, Int>): Pair<ItemState, ItemDocument> {
        fun side(key: String): Int {
            val selected = choices[key] ?: rows.firstOrNull { it.key == key }?.suggested
                ?: throw IllegalArgumentException("conflict_unresolved")
            require(selected == 0 || selected == 1) { "conflict_side" }
            return selected
        }
        var state = first.state
        for (row in rows) {
            if (side(row.key) != 1) continue
            state = when (row.key) {
                "title" -> state.copy(title = second.state.title)
                "folder" -> state.copy(folder = second.state.folder)
                "favorite" -> state.copy(favorite = second.state.favorite)
                "trashed" -> state.copy(trashed = second.state.trashed)
                "icon" -> state.copy(icon = second.state.icon)
                else -> state
            }
        }
        val values = first.document.values.toMutableMap()
        val custom = first.document.custom.associateBy { it.id }.toMutableMap()
        for (row in rows) {
            if (side(row.key) != 1) continue
            when {
                row.key.startsWith("field:") -> {
                    val id = row.key.removePrefix("field:")
                    second.document.values[id]?.let { values[id] = it } ?: values.remove(id)
                }
                row.key.startsWith("custom:") -> {
                    val id = java.util.UUID.fromString(row.key.removePrefix("custom:"))
                    second.document.custom.firstOrNull { it.id == id }?.let { custom[id] = it } ?: custom.remove(id)
                }
            }
        }
        if (template?.field("private-key")?.type == "ssh-private-key" && first.document.values["private-key"] != second.document.values["private-key"]) {
            val chosen = if (side("field:private-key") == 0) first.document else second.document
            template.fields.filter { it.derived }.forEach { field ->
                chosen.values[field.id]?.let { values[field.id] = it } ?: values.remove(field.id)
            }
        }
        return state to ItemDocument(first.document.template, first.document.templateVersion, values, custom.values.toList())
    }

    override fun toString() = "ConflictReview(<redacted>)"
}
