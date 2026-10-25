package org.kryptopass.android.vault

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import java.io.StringReader
import java.io.StringWriter
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Collections
import java.util.UUID
import okio.ByteString

enum class LocalEntryKind { LOGIN, NOTE, CUSTOM, CARD, TOTP, IDENTITY, WIFI, LICENSE, SSH_KEY, UNSUPPORTED }

/**
 * Icon reference carried inside the encrypted object. `null` on an entry means automatic:
 * each app derives it from the content. The phone downloads site logos itself (setting "Mostrar logos de
 * los sitios", on by default) and never sends them through Sync.
 */
sealed interface VaultIcon {
    /** Built-in icon chosen by its freedesktop theme name, as Desktop stores it. */
    data class Theme(val name: String) : VaultIcon

    /** Image addressed by the SHA-256 of its normalized PNG, stored as a separate asset record. */
    data class Image(val sha256: String, val mediaType: String) : VaultIcon

    /** Reserved favicon snapshot; readers treat it as automatic. */
    data class Favicon(val host: String, val sha256: String?) : VaultIcon

    /** An icon this version cannot read; the entry stays read-only so it is never lost. */
    object Unsupported : VaultIcon {
        override fun toString() = "VaultIcon.Unsupported"
    }
}

/** Decrypted, short-lived projection. Never log it or save it in Android instance state. */
class LocalVaultEntry(
    val id: String,
    val revision: Long,
    val title: String,
    val kind: LocalEntryKind,
    val username: String = "",
    val password: String = "",
    val urls: List<String> = emptyList(),
    val value: String = "",
    val notes: String = "",
    val favorite: Boolean = false,
    val trashed: Boolean = false,
    expectedSyncHeads: List<ByteString> = emptyList(),
    val contentSupported: Boolean = true,
    val hasConflict: Boolean = false,
    val isTombstone: Boolean = false,
    /** Desktop folder names from the vault root; display-only, empty at the root. */
    val folder: List<String> = emptyList(),
    /** Icon reference; null is automatic. */
    val icon: VaultIcon? = null,
    /** Fingerprint recorded in the envelope: the key this entry is re-encrypted with on save. */
    val keyFingerprint: String? = null,
    /** Short reason when no held key can show this record; such an entry is read-only. */
    val unavailableReason: String? = null,
    /**
     * Full decoded content of a supported entry, lossless (login TOTP and Desktop-managed history
     * included). Null for entries created on this phone and for read-only placeholders.
     */
    val content: EntryContent? = null,
) {
    /** Snapshot token for compare-and-swap edits. Empty means the record had no heads. */
    val expectedSyncHeads: List<ByteString> =
        Collections.unmodifiableList(ArrayList(expectedSyncHeads))

    /** Sync conflicts, tombstones, and content Android cannot round-trip are always read-only. */
    val isEditable: Boolean
        get() = contentSupported && !hasConflict && !isTombstone && kind != LocalEntryKind.UNSUPPORTED &&
            icon !is VaultIcon.Unsupported

    fun withTrash(trashed: Boolean) = LocalVaultEntry(
        id, revision, title, kind, username, password, urls, value, notes, favorite, trashed,
        expectedSyncHeads, contentSupported, hasConflict, isTombstone, folder, icon,
        keyFingerprint, unavailableReason, content,
    )

    fun withFavorite(favorite: Boolean) = LocalVaultEntry(
        id, revision, title, kind, username, password, urls, value, notes, favorite, trashed,
        expectedSyncHeads, contentSupported, hasConflict, isTombstone, folder, icon,
        keyFingerprint, unavailableReason, content,
    )

    override fun toString(): String = "LocalVaultEntry(<redacted>)"
}

/**
 * Versioned encrypted local object. Its nested login/note content uses Desktop schema v4.
 * This is not a signed synchronization revision and JSON bytes are not a signature format.
 */
object LocalVaultEntryCodec {
    const val MAX_PLAINTEXT_BYTES = 1024 * 1024
    private const val FORMAT = "org.kryptopass.vault-object.v1"
    private const val MAX_FOLDER_DEPTH = 32
    private val REQUIRED_OBJECT_KEYS =
        setOf("format", "recordId", "keyFingerprint", "title", "favorite", "trashed", "content")
    private val OPTIONAL_OBJECT_KEYS = setOf("folder", "icon")
    private val THEME_NAME = Regex("[a-z0-9-]{1,128}")
    private val SHA256_HEX = Regex("[0-9a-f]{64}")
    private val FAVICON_HOST = Regex("[a-z0-9.-]{1,253}")
    const val ICON_MEDIA_TYPE_PNG = "image/png"

    fun validThemeName(name: String) = THEME_NAME.matches(name)

    fun validSha256(value: String) = SHA256_HEX.matches(value)

    /**
     * Reads the `icon` object. It must be well-formed JSON, but an unknown kind, unknown keys or
     * values outside the v1 rules only mark the icon unsupported; the rest of the object stays strict.
     */
    private fun readIcon(input: JsonReader): VaultIcon {
        require(input.peek() == JsonToken.BEGIN_OBJECT)
        val values = HashMap<String, String>()
        var unsupported = false
        input.beginObject()
        while (input.hasNext()) {
            val name = input.nextName()
            if (input.peek() == JsonToken.STRING && name !in values && values.size < 3) {
                values[name] = input.nextString()
            } else {
                unsupported = true
                input.skipValue()
            }
        }
        input.endObject()
        if (unsupported) return VaultIcon.Unsupported
        val keys = values.keys
        return when (values["kind"]) {
            "theme" -> {
                val name = values["name"]
                if (keys == setOf("kind", "name") && name != null && validThemeName(name)) {
                    VaultIcon.Theme(name)
                } else VaultIcon.Unsupported
            }
            "image" -> {
                val sha = values["sha256"]
                val media = values["mediaType"]
                if (keys == setOf("kind", "sha256", "mediaType") && sha != null && validSha256(sha) &&
                    media == ICON_MEDIA_TYPE_PNG
                ) VaultIcon.Image(sha, media) else VaultIcon.Unsupported
            }
            "favicon" -> {
                val host = values["host"]
                val sha = values["sha256"]
                if (host != null && FAVICON_HOST.matches(host) && host.contains('.') &&
                    setOf("kind", "host", "sha256").containsAll(keys) && (sha == null || validSha256(sha))
                ) VaultIcon.Favicon(host, sha) else VaultIcon.Unsupported
            }
            else -> VaultIcon.Unsupported
        }
    }

    private fun writeIcon(out: JsonWriter, icon: VaultIcon) {
        out.name("icon").beginObject()
        when (icon) {
            is VaultIcon.Theme -> {
                require(validThemeName(icon.name))
                out.name("kind").value("theme")
                out.name("name").value(icon.name)
            }
            is VaultIcon.Image -> {
                require(validSha256(icon.sha256) && icon.mediaType == ICON_MEDIA_TYPE_PNG)
                out.name("kind").value("image")
                out.name("sha256").value(icon.sha256)
                out.name("mediaType").value(icon.mediaType)
            }
            is VaultIcon.Favicon -> {
                out.name("kind").value("favicon")
                out.name("host").value(icon.host)
                icon.sha256?.let { out.name("sha256").value(it) }
            }
            VaultIcon.Unsupported -> throw IllegalArgumentException("vault_icon_unsupported")
        }
        out.endObject()
    }

    private fun readFolder(input: JsonReader): List<String> {
        val names = mutableListOf<String>()
        input.beginArray()
        while (input.hasNext()) {
            require(names.size < MAX_FOLDER_DEPTH)
            names.add(readText(input))
        }
        input.endArray()
        return names
    }

    fun encode(entry: LocalVaultEntry, fingerprint: String): ByteArray {
        validate(entry)
        require(entry.contentSupported && !entry.isTombstone && entry.kind != LocalEntryKind.UNSUPPORTED)
        require(entry.icon !is VaultIcon.Unsupported)
        require(fingerprint.matches(Regex("(?:[0-9A-F]{40}|[0-9A-F]{64})")))
        val text = StringWriter()
        JsonWriter(text).use { out ->
            out.beginObject()
            out.name("format").value(FORMAT)
            out.name("recordId").value(entry.id)
            out.name("keyFingerprint").value(fingerprint)
            out.name("title").value(entry.title)
            out.name("favorite").value(entry.favorite)
            out.name("trashed").value(entry.trashed)
            // Omitted at the root so root objects keep their original bytes.
            if (entry.folder.isNotEmpty()) {
                out.name("folder").beginArray()
                entry.folder.forEach { out.value(it) }
                out.endArray()
            }
            // Omitted when automatic so objects without an icon keep their original bytes.
            entry.icon?.let { writeIcon(out, it) }
            out.name("content")
            writeJson(out, EntryContentCodec.encode(contentFor(entry)))
            out.endObject()
        }
        val encoded = text.toString().toByteArray(Charsets.UTF_8)
        if (encoded.size > MAX_PLAINTEXT_BYTES) {
            encoded.fill(0)
            throw IllegalArgumentException("vault_object_size")
        }
        return encoded
    }

    /** Content to write: the phone's editable login/note fields, or the preserved decoded content. */
    private fun contentFor(entry: LocalVaultEntry): EntryContent = when (entry.kind) {
        LocalEntryKind.LOGIN -> {
            val base = entry.content as? EntryContent.Login
            EntryContent.Login(
                entry.username, entry.password, entry.notes, entry.urls,
                base?.totp, base?.history ?: JsonObject(linkedMapOf(
                    "events" to JsonArray(emptyList()), "versions" to JsonArray(emptyList()),
                )),
            )
        }
        LocalEntryKind.NOTE -> EntryContent.Note(entry.value, entry.notes)
        LocalEntryKind.UNSUPPORTED -> throw IllegalArgumentException("vault_content_kind")
        else -> requireNotNull(entry.content) { "vault_content_missing" }.also {
            require(it.kindName == entry.kind.wireName())
        }
    }

    private fun LocalEntryKind.wireName() = when (this) {
        LocalEntryKind.SSH_KEY -> "ssh-key"
        else -> name.lowercase()
    }

    private const val MAX_JSON_DEPTH = 32

    private fun writeJson(out: JsonWriter, value: JsonValue) {
        when (value) {
            JsonNull -> out.nullValue()
            is JsonBool -> out.value(value.value)
            is JsonNumber -> out.value(java.math.BigDecimal(value.raw))
            is JsonString -> out.value(value.value)
            is JsonArray -> { out.beginArray(); value.items.forEach { writeJson(out, it) }; out.endArray() }
            is JsonObject -> {
                out.beginObject()
                value.fields.forEach { (k, v) -> out.name(k); writeJson(out, v) }
                out.endObject()
            }
        }
    }

    /** Reads any JSON value, rejecting duplicate keys and excessive depth. */
    private fun readJson(input: JsonReader, depth: Int = 0): JsonValue {
        require(depth <= MAX_JSON_DEPTH)
        return when (input.peek()) {
            JsonToken.NULL -> { input.nextNull(); JsonNull }
            JsonToken.BOOLEAN -> JsonBool(input.nextBoolean())
            JsonToken.NUMBER -> JsonNumber(input.nextString())
            JsonToken.STRING -> JsonString(input.nextString())
            JsonToken.BEGIN_ARRAY -> {
                val items = ArrayList<JsonValue>()
                input.beginArray()
                while (input.hasNext()) items += readJson(input, depth + 1)
                input.endArray()
                JsonArray(items)
            }
            JsonToken.BEGIN_OBJECT -> {
                val fields = LinkedHashMap<String, JsonValue>()
                input.beginObject()
                while (input.hasNext()) {
                    val name = input.nextName()
                    require(name !in fields)
                    fields[name] = readJson(input, depth + 1)
                }
                input.endObject()
                JsonObject(fields)
            }
            else -> throw IllegalArgumentException()
        }
    }

    fun decode(
        bytes: ByteArray,
        recordId: String,
        revision: Long,
        fingerprint: String,
        expectedSyncHeads: List<ByteString> = emptyList(),
    ): LocalVaultEntry {
        return try {
            decodeObject(bytes, recordId, revision, setOf(fingerprint), expectedSyncHeads)
        } catch (_: Exception) {
            throw IllegalArgumentException("invalid_vault_object")
        }
    }

    /** Sync projection keeps an otherwise valid wrapper visible when its content cannot round-trip. */
    fun decodeForSync(
        bytes: ByteArray,
        recordId: String,
        revision: Long,
        fingerprint: String,
        expectedSyncHeads: List<ByteString> = emptyList(),
    ): LocalVaultEntry = decodeForSync(bytes, recordId, revision, setOf(fingerprint), expectedSyncHeads)

    /** Same, accepting an envelope whose `keyFingerprint` is any of [fingerprints] (held identities). */
    fun decodeForSync(
        bytes: ByteArray,
        recordId: String,
        revision: Long,
        fingerprints: Set<String>,
        expectedSyncHeads: List<ByteString> = emptyList(),
    ): LocalVaultEntry {
        return try {
            decodeObject(bytes, recordId, revision, fingerprints, expectedSyncHeads)
        } catch (_: Exception) {
            decodeUnsupportedWrapper(bytes, recordId, revision, fingerprints, expectedSyncHeads)
        }
    }

    /** Keeps a valid v1 wrapper visible when its content cannot be safely round-tripped. */
    private fun decodeUnsupportedWrapper(
        bytes: ByteArray,
        recordId: String,
        revision: Long,
        fingerprints: Set<String>,
        expectedSyncHeads: List<ByteString>,
    ): LocalVaultEntry {
        try {
            require(bytes.size in 1..MAX_PLAINTEXT_BYTES)
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            JsonReader(StringReader(text)).use { input ->
                input.isLenient = false
                var format: String? = null
                var id: String? = null
                var key: String? = null
                var title: String? = null
                var favorite: Boolean? = null
                var trashed: Boolean? = null
                var folder: List<String> = emptyList()
                var icon: VaultIcon? = null
                val seen = mutableSetOf<String>()
                input.beginObject()
                while (input.hasNext()) {
                    require(seen.size < 9)
                    val name = input.nextName()
                    require(seen.add(name))
                    when (name) {
                        "format" -> format = readText(input)
                        "recordId" -> id = readText(input)
                        "keyFingerprint" -> key = readText(input)
                        "title" -> title = readText(input)
                        "favorite" -> {
                            require(input.peek() == JsonToken.BOOLEAN)
                            favorite = input.nextBoolean()
                        }
                        "trashed" -> {
                            require(input.peek() == JsonToken.BOOLEAN)
                            trashed = input.nextBoolean()
                        }
                        "content" -> {
                            require(input.peek() == JsonToken.BEGIN_OBJECT)
                            input.skipValue()
                        }
                        "folder" -> folder = readFolder(input)
                        "icon" -> icon = readIcon(input)
                        else -> throw IllegalArgumentException("invalid_vault_object")
                    }
                }
                input.endObject()
                require(input.peek() == JsonToken.END_DOCUMENT)
                require(seen - OPTIONAL_OBJECT_KEYS == REQUIRED_OBJECT_KEYS)
                require(format == FORMAT && id == recordId && key in fingerprints)
                require(key!!.matches(Regex("(?:[0-9A-F]{40}|[0-9A-F]{64})")))
                require(UUID.fromString(recordId).toString() == recordId && recordId != "00000000-0000-0000-0000-000000000000")
                val validTitle = requireNotNull(title)
                require(validTitle.isNotBlank() && validTitle.toByteArray(Charsets.UTF_8).size <= 512)
                return LocalVaultEntry(
                    id = recordId,
                    revision = revision,
                    title = validTitle,
                    kind = LocalEntryKind.UNSUPPORTED,
                    favorite = requireNotNull(favorite),
                    trashed = requireNotNull(trashed),
                    expectedSyncHeads = expectedSyncHeads,
                    contentSupported = false,
                    hasConflict = expectedSyncHeads.size > 1,
                    folder = folder,
                    icon = icon,
                    keyFingerprint = key,
                ).also(::validate)
            }
        } catch (_: Exception) {
            throw IllegalArgumentException("invalid_vault_object")
        }
    }

    private fun decodeObject(
        bytes: ByteArray,
        recordId: String,
        revision: Long,
        fingerprints: Set<String>,
        expectedSyncHeads: List<ByteString>,
    ): LocalVaultEntry {
        require(bytes.size in 1..MAX_PLAINTEXT_BYTES)
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
        JsonReader(StringReader(text)).use { input ->
            input.isLenient = false
            var format = ""
            var id = ""
            var key = ""
            var title = ""
            var favorite = false
            var trashed = false
            var content: EntryContent? = null
            var contentReadable = false
            var folder: List<String> = emptyList()
            var icon: VaultIcon? = null
            val seen = readObject(input, REQUIRED_OBJECT_KEYS + OPTIONAL_OBJECT_KEYS, requireAll = false) { name ->
                when (name) {
                    "format" -> format = readText(input)
                    "recordId" -> id = readText(input)
                    "keyFingerprint" -> key = readText(input)
                    "title" -> title = readText(input)
                    "favorite" -> favorite = input.nextBoolean()
                    "trashed" -> trashed = input.nextBoolean()
                    "folder" -> folder = readFolder(input)
                    "icon" -> icon = readIcon(input)
                    "content" -> {
                        content = EntryContentCodec.decode(readJson(input))
                        contentReadable = true
                    }
                }
            }
            require(input.peek() == JsonToken.END_DOCUMENT)
            require(seen.containsAll(REQUIRED_OBJECT_KEYS))
            require(format == FORMAT && id == recordId && key in fingerprints)
            require(contentReadable)
            val decoded = content
            val login = decoded as? EntryContent.Login
            val note = decoded as? EntryContent.Note
            return LocalVaultEntry(
                id, revision, title, kindOf(decoded), login?.username.orEmpty(), login?.password.orEmpty(),
                login?.urls.orEmpty(), note?.value.orEmpty(), decoded?.notes.orEmpty(), favorite, trashed,
                expectedSyncHeads = expectedSyncHeads,
                contentSupported = decoded != null,
                hasConflict = expectedSyncHeads.size > 1,
                folder = folder,
                icon = icon,
                keyFingerprint = key,
                content = decoded,
            ).also(::validate)
        }
    }

    private fun kindOf(content: EntryContent?): LocalEntryKind = when (content) {
        null -> LocalEntryKind.UNSUPPORTED
        is EntryContent.Login -> LocalEntryKind.LOGIN
        is EntryContent.Note -> LocalEntryKind.NOTE
        is EntryContent.Custom -> LocalEntryKind.CUSTOM
        is EntryContent.Card -> LocalEntryKind.CARD
        is EntryContent.Totp -> LocalEntryKind.TOTP
        is EntryContent.Identity -> LocalEntryKind.IDENTITY
        is EntryContent.Wifi -> LocalEntryKind.WIFI
        is EntryContent.License -> LocalEntryKind.LICENSE
        is EntryContent.SshKey -> LocalEntryKind.SSH_KEY
    }

    private inline fun readObject(
        input: JsonReader,
        expected: Set<String>?,
        requireAll: Boolean = true,
        field: (String) -> Unit,
    ): Set<String> {
        val seen = mutableSetOf<String>()
        input.beginObject()
        while (input.hasNext()) {
            require(seen.size < 16)
            val name = input.nextName()
            require(seen.add(name) && (expected == null || name in expected))
            field(name)
        }
        input.endObject()
        require(expected == null || !requireAll || seen == expected)
        return seen
    }

    private fun readText(input: JsonReader): String {
        require(input.peek() == JsonToken.STRING)
        return input.nextString()
    }

    private fun readInteger(input: JsonReader): Long {
        require(input.peek() == JsonToken.NUMBER)
        val value = input.nextString()
        require(value.matches(Regex("(?:0|[1-9][0-9]{0,18})")))
        return value.toLong()
    }

    private fun validate(entry: LocalVaultEntry) {
        require(UUID.fromString(entry.id).toString() == entry.id && entry.id != "00000000-0000-0000-0000-000000000000")
        require(entry.revision >= 0 && entry.title.isNotBlank() && entry.title.toByteArray().size <= 512)
        require(entry.folder.size <= MAX_FOLDER_DEPTH &&
            entry.folder.all { it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size <= 512 })
        require(entry.urls.size <= 100 && entry.urls.all { it.toByteArray().size <= 8192 })
        require(entry.username.toByteArray().size <= 65536 && entry.password.toByteArray().size <= 65536)
        require(entry.value.toByteArray().size <= 512 * 1024 && entry.notes.toByteArray().size <= 256 * 1024)
        if (entry.kind != LocalEntryKind.UNSUPPORTED) {
            require(entry.kind == LocalEntryKind.LOGIN ||
                (entry.username.isEmpty() && entry.password.isEmpty() && entry.urls.isEmpty()))
            require(entry.kind != LocalEntryKind.LOGIN || entry.value.isEmpty())
        }
    }
}
