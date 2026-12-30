package org.kryptopass.template

/** Catalog group a message belongs to; the names match Desktop's `MessageScope`. */
enum class MessageScope(val group: String) {
    TEMPLATE("templates"),
    SECTION("sections"),
    LABEL("labels"),
    OPTION("options"),
    HINT("hints"),
}

/** Text to show: a key into the catalogs (built-in templates) or literals per language (user ones). */
sealed interface Text {
    data class Key(val scope: MessageScope, val id: String) : Text
    data class Literal(val byLanguage: Map<String, String>) : Text
}

/** One template, as Desktop's `kp-template` reads the same XML. */
data class Template(
    val id: String,
    val version: Int,
    val builtin: Boolean,
    val name: Text,
    val icon: String,
    val sections: List<Section>,
    /** Rules across fields, such as `wifi-password` over `security` and `password`. */
    val checks: List<CrossCheck> = emptyList(),
    /** The field that tells one of its items from another; null where the title is all there is. */
    val summary: String? = null,
) {
    val fields: List<Field> get() = sections.flatMap { it.fields }
    fun field(id: String): Field? = fields.firstOrNull { it.id == id }
    fun section(id: String): Section? = sections.firstOrNull { it.id == id }
}

/** A `<kp:check ref="…" fields="…"/>`: a built-in rule and the fields it reads, in order. */
data class CrossCheck(val ref: String, val fields: List<String>)

data class Section(
    val id: String,
    val title: Text,
    val fields: List<Field>,
    /** How many fields the person may add here; null when not allowed. */
    val customFields: Int?,
)

data class Field(
    val id: String,
    /** Field type as written in the XML (`text`, `secret`, `url`, `totp`…). */
    val type: String,
    val label: Text,
    val required: Boolean,
    val copy: Boolean,
    val conceal: Boolean,
    val history: Boolean,
    /** Most values when the field is a list; null for a single value. */
    val multipleMax: Int?,
    val maxBytes: Int?,
    val autocomplete: String?,
    val format: String?,
    val precision: String?,
    val generator: String?,
    val choices: List<String>,
    val digitsMin: Int?,
    val digitsMax: Int?,
    /** Per-field length override on the generator reference. */
    val generatorLength: Int? = null,
    /** The browser finds the item by it, and its icon is that of the first one. */
    val browserMatch: Boolean = false,
) {
    /** Hidden until revealed: the type says so, or the template asks for it. Desktop's rule. */
    val concealed: Boolean get() = type in CONCEALED_TYPES || conceal
    /** Values keep line breaks. */
    val multiline: Boolean get() = type in MULTILINE_TYPES
    /** Computed by the app from another field; the person never types it. */
    val derived: Boolean get() = type in DERIVED_TYPES
    val multiple: Boolean get() = multipleMax != null

    private companion object {
        val CONCEALED_TYPES = setOf("secret", "secret-multiline", "totp", "card-number", "ssh-private-key")
        val MULTILINE_TYPES = setOf("multiline", "secret-multiline", "ssh-private-key")
        val DERIVED_TYPES = setOf("ssh-public-key", "ssh-fingerprint")
    }
}

/** A named generator from `generators.xml`. */
data class Generator(
    val id: String,
    val length: Int,
    val minLength: Int,
    val maxLength: Int,
    val classes: Map<String, Boolean>,
)

/** A template file that does not follow the format. Carries no value from the file's payload. */
class TemplateFormatException(message: String) : Exception(message)
