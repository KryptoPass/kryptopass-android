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
) {
    val fields: List<Field> get() = sections.flatMap { it.fields }
    fun field(id: String): Field? = fields.firstOrNull { it.id == id }
}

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
)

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
