package org.kryptopass.vault

import java.util.UUID

/** Why stored content or state could not be read. Carries no value. */
class VaultFormatException(reason: String) : Exception("vault_format:$reason") {
    override fun toString(): String = "VaultFormatException([redacted])"
}

/** The value of one template field: one text or an ordered list. */
sealed class FieldValue {
    abstract val texts: List<String>

    data class One(val text: String) : FieldValue() {
        override val texts: List<String> get() = listOf(text)
    }

    data class Many(override val texts: List<String>) : FieldValue()

    final override fun toString(): String = "FieldValue(<redacted>)"
}

/** A field the person added, kept in a section whose template allows it. */
data class CustomField(
    val id: UUID,
    val section: String,
    val key: String,
    val value: String,
    val multiline: Boolean,
    val concealed: Boolean,
) {
    override fun toString(): String = "CustomField(<redacted>)"
}

/**
 * Plaintext of one item, byte-compatible with Desktop's `decode_item`: the template that shapes it,
 * the values keyed by field id and the fields the person added. Field ids this version does not
 * know are kept, so an edit never loses what another device wrote.
 */
class ItemDocument(
    val template: String,
    val templateVersion: Long,
    values: Map<String, FieldValue>,
    custom: List<CustomField>,
) {
    val values: Map<String, FieldValue> = LinkedHashMap(values)
    val custom: List<CustomField> = ArrayList(custom)

    fun text(field: String): String = values[field]?.texts?.firstOrNull().orEmpty()

    fun list(field: String): List<String> = values[field]?.texts.orEmpty()

    /** A copy with [field] set to one text, or without it when empty. */
    fun withText(field: String, text: String): ItemDocument = copyValues {
        if (text.isEmpty()) remove(field) else put(field, FieldValue.One(text))
    }

    /** A copy with [field] set to a list, or without it when empty. */
    fun withList(field: String, texts: List<String>): ItemDocument = copyValues {
        val kept = texts.filter { it.isNotEmpty() }
        if (kept.isEmpty()) remove(field) else put(field, FieldValue.Many(kept))
    }

    fun withCustom(fields: List<CustomField>): ItemDocument = ItemDocument(template, templateVersion, values, fields)

    private fun copyValues(change: LinkedHashMap<String, FieldValue>.() -> Unit): ItemDocument {
        val copy = LinkedHashMap(values)
        copy.change()
        return ItemDocument(template, templateVersion, copy, custom)
    }

    fun encode(): ByteArray {
        val root = JsonObject(
            linkedMapOf(
                "schemaVersion" to JsonNumber(SCHEMA_VERSION.toString()),
                "template" to JsonString(template),
                "templateVersion" to JsonNumber(templateVersion.toString()),
                "values" to JsonArray(
                    values.map { (id, value) ->
                        JsonObject(
                            linkedMapOf(
                                "id" to JsonString(id),
                                "value" to when (value) {
                                    is FieldValue.One -> JsonString(value.text)
                                    is FieldValue.Many -> JsonArray(value.texts.map(::JsonString))
                                },
                            ),
                        )
                    },
                ),
                "custom" to JsonArray(
                    custom.map {
                        JsonObject(
                            linkedMapOf(
                                "id" to JsonString(it.id.toString()),
                                "section" to JsonString(it.section),
                                "key" to JsonString(it.key),
                                "value" to JsonString(it.value),
                                "multiline" to JsonBool(it.multiline),
                                "concealed" to JsonBool(it.concealed),
                            ),
                        )
                    },
                ),
            ),
        )
        return JsonTree.write(root).toByteArray(Charsets.UTF_8)
    }

    override fun toString(): String = "ItemDocument(<redacted>)"

    companion object {
        const val SCHEMA_VERSION = 1L
        const val MAX_BYTES = 2 * 1024 * 1024

        fun empty(template: String, version: Long = 1): ItemDocument =
            ItemDocument(template, version, emptyMap(), emptyList())

        fun decode(bytes: ByteArray): ItemDocument {
            if (bytes.size > MAX_BYTES) throw VaultFormatException("too_large")
            val root = Json.parseObject(bytes)
            Json.onlyKeys(root, setOf("schemaVersion", "template", "templateVersion", "values"), setOf("custom"))
            if (Json.long(root, "schemaVersion") != SCHEMA_VERSION) throw VaultFormatException("schema")
            val values = LinkedHashMap<String, FieldValue>()
            for (item in Json.array(root, "values")) {
                val value = item as? JsonObject ?: throw VaultFormatException("value")
                Json.onlyKeys(value, setOf("id", "value"))
                val id = Json.string(value, "id")
                values[id] = when (val raw = value.fields.getValue("value")) {
                    is JsonString -> FieldValue.One(raw.value)
                    is JsonArray -> FieldValue.Many(
                        raw.items.map { (it as? JsonString)?.value ?: throw VaultFormatException("value") },
                    )
                    else -> throw VaultFormatException("value")
                }
            }
            val custom = (root.fields["custom"] as? JsonArray)?.items.orEmpty().map { item ->
                val field = item as? JsonObject ?: throw VaultFormatException("custom")
                Json.onlyKeys(field, setOf("id", "section", "key", "value", "multiline", "concealed"))
                CustomField(
                    Json.uuid(field, "id"),
                    Json.string(field, "section"),
                    Json.string(field, "key"),
                    Json.string(field, "value"),
                    Json.bool(field, "multiline"),
                    Json.bool(field, "concealed"),
                )
            }
            return ItemDocument(Json.string(root, "template"), Json.long(root, "templateVersion"), values, custom)
        }
    }
}

/** Strict readers over [JsonTree]: unknown keys and wrong types are refused, as Desktop does. */
internal object Json {
    fun parseObject(bytes: ByteArray): JsonObject = try {
        JsonTree.parse(String(bytes, Charsets.UTF_8)) as? JsonObject ?: throw VaultFormatException("shape")
    } catch (error: VaultFormatException) {
        throw error
    } catch (_: Exception) {
        throw VaultFormatException("syntax")
    }

    fun onlyKeys(value: JsonObject, required: Set<String>, optional: Set<String> = emptySet()) {
        if (!value.fields.keys.containsAll(required) || !(required + optional).containsAll(value.fields.keys)) {
            throw VaultFormatException("keys")
        }
    }

    fun string(value: JsonObject, key: String): String =
        (value.fields[key] as? JsonString)?.value ?: throw VaultFormatException(key)

    fun bool(value: JsonObject, key: String): Boolean =
        (value.fields[key] as? JsonBool)?.value ?: throw VaultFormatException(key)

    fun long(value: JsonObject, key: String): Long =
        (value.fields[key] as? JsonNumber)?.raw?.toLongOrNull() ?: throw VaultFormatException(key)

    fun array(value: JsonObject, key: String): List<JsonValue> =
        (value.fields[key] as? JsonArray)?.items ?: throw VaultFormatException(key)

    fun uuid(value: JsonObject, key: String): UUID = try {
        UUID.fromString(string(value, key))
    } catch (_: IllegalArgumentException) {
        throw VaultFormatException(key)
    }

    fun optionalUuid(value: JsonObject, key: String): UUID? = when (value.fields[key]) {
        JsonNull -> null
        else -> uuid(value, key)
    }
}
