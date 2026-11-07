package org.kryptopass.android.vault

import java.util.Collections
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
    /** A key of this item held here; an edit stays encrypted to all the item's recipients. */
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

    /** Sync conflicts and items no key here opens are read-only. */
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

/** Limits and formats of icon references. */
object LocalVaultEntryCodec {
    const val ICON_MEDIA_TYPE_PNG = "image/png"
    private val THEME_NAME = Regex("[a-z0-9-]{1,128}")
    private val SHA256_HEX = Regex("[0-9a-f]{64}")

    fun validThemeName(name: String) = THEME_NAME.matches(name)

    fun validSha256(value: String) = SHA256_HEX.matches(value)
}
