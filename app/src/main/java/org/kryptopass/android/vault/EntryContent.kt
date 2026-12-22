package org.kryptopass.android.vault

import org.kryptopass.vault.JsonArray

/** One TOTP configuration, as Desktop stores it. Unknown shapes make the whole entry read-only. */
data class TotpConfig(
    val secret: String,
    val algorithm: String,
    val digits: Long,
    val period: Long,
    val issuer: String?,
    val account: String?,
    val originalLabel: String?,
    /** Kept as an opaque JSON subtree: Android never interprets or edits it. */
    val extensions: JsonArray,
) {
    override fun toString() = "TotpConfig(<redacted>)"
}

data class CustomRecord(val id: String, val key: String, val value: String, val multiline: Boolean, val concealed: Boolean) {
    override fun toString() = "CustomRecord(<redacted>)"
}

/** Content of every kind the phone edits, mapped to template fields by [ItemMapping]. Never log it. */
sealed class EntryContent {
    abstract val notes: String

    /** A note is its body; it has no separate notes. */
    data class Note(val value: String) : EntryContent() {
        override val notes: String get() = ""
    }

    /**
     * An item edited through the form built from its template: values by the template's field
     * ids, then the fields the person added. The template, not this class, says what each field is.
     */
    data class Templated(
        val template: String,
        val values: Map<String, List<String>>,
        val custom: List<CustomRecord>,
        override val notes: String,
    ) : EntryContent() {
        fun text(field: String): String = values[field]?.firstOrNull().orEmpty()
        fun list(field: String): List<String> = values[field].orEmpty()
        fun with(field: String, texts: List<String>): Templated = copy(values = values + (field to texts))
    }

    final override fun toString(): String = "EntryContent(<redacted>)"
}

/** A labelled value for read-only display; [secret] values stay hidden until revealed. */
class DisplayRow(val label: String, val value: String, val secret: Boolean = false, val multiline: Boolean = false)

val EntryContent.kindName: String
    get() = when (this) {
        is EntryContent.Note -> "note"
        is EntryContent.Templated -> template
    }

/** Fields to show in the detail screen, in contract order. Notes are shown by the screen itself. */
fun EntryContent.displayRows(): List<DisplayRow> = when (this) {
    is EntryContent.Note -> emptyList()
    // Rows from the template: its label, concealment and order; only fields with a value.
    is EntryContent.Templated -> {
        val template = TemplateRules.library.template(this.template)
        val declared = template?.fields.orEmpty().filter { it.id != "notes" }.flatMap { field ->
            list(field.id).filter { it.isNotEmpty() }.map { value ->
                DisplayRow(TemplateRules.label(field), TemplateRules.display(field, value), secret = field.concealed, multiline = field.multiline)
            }
        }
        val unknown = values.filterKeys { id -> id != "notes" && template?.field(id) == null }.flatMap { (id, texts) ->
            texts.filter { it.isNotEmpty() }.map { DisplayRow(id, it, secret = false, multiline = false) }
        }
        declared + unknown + custom.filter { it.value.isNotEmpty() }
            .map { DisplayRow(it.key, it.value, secret = it.concealed, multiline = it.multiline) }
    }
}
