package org.kryptopass.vault

import java.util.UUID

/** The icon of an item, as the state of a version names it. */
sealed class ItemIcon {
    data class Theme(val name: String) : ItemIcon()

    /** A picture Desktop stores locally. Pictures do not travel yet, so here it stays as it came. */
    data class Image(val asset: UUID) : ItemIcon()

    data class Favicon(val host: String) : ItemIcon()
}

/**
 * The state of an item version, encrypted to its recipients (contract §2.1): everything a list shows,
 * so renaming or moving never touches the content. Recipients travel in the signed header instead.
 */
data class ItemState(
    val title: String,
    val folder: UUID?,
    val favorite: Boolean,
    val trashed: Boolean,
    val template: String,
    val icon: ItemIcon?,
) {
    fun encode(): ByteArray = JsonTree.write(
        JsonObject(
            linkedMapOf(
                "schemaVersion" to JsonNumber(STATE_SCHEMA.toString()),
                "title" to JsonString(title),
                "folder" to (folder?.let { JsonString(it.toString()) } ?: JsonNull),
                "favorite" to JsonBool(favorite),
                "trashed" to JsonBool(trashed),
                "template" to JsonString(template),
                "icon" to when (icon) {
                    null -> JsonNull
                    is ItemIcon.Theme -> JsonObject(linkedMapOf("theme" to JsonString(icon.name)))
                    is ItemIcon.Image -> JsonObject(linkedMapOf("image" to JsonString(icon.asset.toString())))
                    is ItemIcon.Favicon -> JsonObject(linkedMapOf("favicon" to JsonString(icon.host)))
                },
            ),
        ),
    ).toByteArray(Charsets.UTF_8)

    override fun toString(): String = "ItemState(<redacted>)"

    companion object {
        fun decode(bytes: ByteArray): ItemState {
            if (bytes.size > MAX_STATE_BYTES) throw VaultFormatException("too_large")
            val root = Json.parseObject(bytes)
            Json.onlyKeys(root, setOf("schemaVersion", "title", "folder", "favorite", "trashed", "template", "icon"))
            if (Json.long(root, "schemaVersion") != STATE_SCHEMA) throw VaultFormatException("schema")
            val icon = when (val raw = root.fields.getValue("icon")) {
                JsonNull -> null
                is JsonObject -> {
                    val (kind, value) = raw.fields.entries.singleOrNull() ?: throw VaultFormatException("icon")
                    val text = (value as? JsonString)?.value ?: throw VaultFormatException("icon")
                    when (kind) {
                        "theme" -> ItemIcon.Theme(text)
                        "favicon" -> ItemIcon.Favicon(text)
                        "image" -> ItemIcon.Image(
                            try {
                                UUID.fromString(text)
                            } catch (_: IllegalArgumentException) {
                                throw VaultFormatException("icon")
                            },
                        )
                        else -> throw VaultFormatException("icon")
                    }
                }
                else -> throw VaultFormatException("icon")
            }
            return ItemState(
                Json.string(root, "title"),
                Json.optionalUuid(root, "folder"),
                Json.bool(root, "favorite"),
                Json.bool(root, "trashed"),
                Json.string(root, "template"),
                icon,
            )
        }
    }
}

/** The state of a folder version. Sibling order is not part of it: each device keeps its own. */
data class FolderState(
    val name: String,
    val parent: UUID?,
    val icon: String,
    val color: String,
    val defaultRecipients: List<String>,
) {
    fun encode(): ByteArray = JsonTree.write(
        JsonObject(
            linkedMapOf(
                "schemaVersion" to JsonNumber(STATE_SCHEMA.toString()),
                "name" to JsonString(name),
                "parent" to (parent?.let { JsonString(it.toString()) } ?: JsonNull),
                "icon" to JsonString(icon),
                "color" to JsonString(color),
                "defaultRecipients" to JsonArray(defaultRecipients.map(::JsonString)),
            ),
        ),
    ).toByteArray(Charsets.UTF_8)

    override fun toString(): String = "FolderState(<redacted>)"

    companion object {
        const val DEFAULT_ICON = "folder"
        const val DEFAULT_COLOR = "transparent"

        fun decode(bytes: ByteArray): FolderState {
            if (bytes.size > MAX_STATE_BYTES) throw VaultFormatException("too_large")
            val root = Json.parseObject(bytes)
            Json.onlyKeys(root, setOf("schemaVersion", "name", "parent", "icon", "color", "defaultRecipients"))
            if (Json.long(root, "schemaVersion") != STATE_SCHEMA) throw VaultFormatException("schema")
            return FolderState(
                Json.string(root, "name"),
                Json.optionalUuid(root, "parent"),
                Json.string(root, "icon"),
                Json.string(root, "color"),
                Json.array(root, "defaultRecipients").map {
                    (it as? JsonString)?.value ?: throw VaultFormatException("defaultRecipients")
                },
            )
        }
    }
}

private const val STATE_SCHEMA = 1L
private const val MAX_STATE_BYTES = 64 * 1024
