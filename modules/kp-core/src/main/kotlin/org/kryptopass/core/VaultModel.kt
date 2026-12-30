package org.kryptopass.core

import java.util.UUID
import okio.ByteString
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.Statements
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncStore
import org.kryptopass.sync.Version

/** Why a vault operation was refused. [code] is stable and carries no value. */
class VaultException(val code: Code) : Exception("vault:${code.name}") {
    enum class Code { NOT_FOUND, STALE, CONFLICTED, NOT_READABLE, MISSING_CERTIFICATE, NO_RECIPIENTS, UNKNOWN_FOLDER, CONFLICT_UNSUPPORTED, CONFLICT_UNREADABLE }

    override fun toString(): String = "VaultException(${code.name})"
}

/** Encryption with this device's keys. Fingerprints are uppercase hex. */
interface VaultCipher {
    /** Encrypts for exactly [recipients]; refuses with MISSING_CERTIFICATE if one has no certificate here. */
    fun encrypt(plaintext: ByteArray, recipients: List<String>): ByteArray

    /** The plaintext, or null when no open key here is a recipient. */
    fun decrypt(ciphertext: ByteArray): ByteArray?
}

/** Storage the vault runs on: the Sync store plus the local writes it signs. */
interface VaultStore : SyncStore {
    /**
     * Stores a version this device wrote, with the blobs it adds, only if the record's heads are still
     * [expectedHeads]. Any other state writes nothing and throws STALE.
     */
    fun appendLocal(version: Version, blobs: List<ByteString>, expectedHeads: List<ByteString>)

    /** Replaces the record with its deletion mark, only if its heads are still [expectedHeads]. */
    fun removeLocal(deletion: Deletion, expectedHeads: List<ByteString>)

    /** Version ids without children of one record. */
    fun heads(record: ByteString): List<ByteString>

    /**
     * Stores a revocation already verified and, in the same transaction, signs again as [identity] what
     * this vault has from that device under that key, so the other devices keep accepting it.
     */
    fun revokeDevice(revocation: Revocation, identity: SyncIdentity, nowMillis: Long)

    /** How many objects [peer] brought that wait for proof or permission. */
    fun setAsideFrom(peer: ByteString): Int

    /** Items other devices deleted lately, newest first. */
    fun recoverable(): List<Recoverable>

    /** Drops one for good before its time. */
    fun forgetRecoverable(version: ByteString)

    /**
     * Adds versions that [planRestore] decided, parents first, with the blobs they name, and statements already
     * verified. Nothing is replaced nor deleted, and nothing persists on error.
     */
    fun join(versions: List<Version>, blobs: Map<ByteString, ByteString>, statements: Statements)
}

/** An item another device deleted, kept a while here only and still encrypted. */
class Recoverable(
    val version: Version,
    val deletedBy: ByteString,
    val deletedAtMillis: Long,
    val ciphertext: ByteString,
) {
    override fun toString(): String = "Recoverable(<redacted>)"
}

/** An item another device deleted that can still be restored here. */
class DeletedElsewhere(
    val version: ByteString,
    val title: String,
    /** The device that deleted it. */
    val deletedBy: ByteString,
    val deletedAtMillis: Long,
) {
    override fun toString(): String = "DeletedElsewhere(<redacted>)"
}

/** One readable item: its newest head, opened. */
class OpenedItem(
    val id: UUID,
    val heads: List<ByteString>,
    val head: ByteString,
    val state: ItemState,
    val document: ItemDocument,
    val recipients: List<String>,
    /** When [head] was written, by the clock of its author. */
    val moment: Long,
    /** With several heads, the state of each one that could be read, [head]'s first. Empty with one. */
    val parted: List<ItemState> = emptyList(),
) {
    val conflicted: Boolean get() = heads.size > 1

    override fun toString(): String = "OpenedItem(<redacted>)"
}

/** A record stored here that no open key reads; it is kept and keeps travelling. */
class OpaqueItem(val id: UUID, val heads: List<ByteString>, val recipients: List<String>, val moment: Long) {
    override fun toString(): String = "OpaqueItem(<redacted>)"
}

/** @param recipients the fingerprints of the keys that can read any of its [heads]. */
class OpenedFolder(val id: UUID, val heads: List<ByteString>, val state: FolderState, val recipients: List<String> = emptyList()) {
    override fun toString(): String = "OpenedFolder(<redacted>)"
}

/** One version of an item, without its content. */
class ItemRevision(val id: ByteString, val clock: Clock, val author: ByteString, val parents: List<ByteString>, val isHead: Boolean) {
    override fun toString(): String = "ItemRevision(<redacted>)"
}

/** Everything the vault holds, each item as [T]: what was taken from it when it was opened. */
class VaultSurvey<T>(
    val items: List<T>,
    val opaque: List<OpaqueItem>,
    val folders: List<OpenedFolder>,
    /** Records whose bytes this device holds but could not understand. */
    val unreadable: Int,
)

typealias VaultProjection = VaultSurvey<OpenedItem>

/** An edit of an item as opened at [expectedHeads]. Only what is set changes. */
class ItemEdit(
    val id: UUID,
    val expectedHeads: List<ByteString>,
    val title: String? = null,
    /** Moves the item when [moveFolder] is true; null is the root. */
    val folder: UUID? = null,
    val moveFolder: Boolean = false,
    val favorite: Boolean? = null,
    val trashed: Boolean? = null,
    /** Changes the icon when [changeIcon] is true; null is automatic. */
    val icon: ItemIcon? = null,
    val changeIcon: Boolean = false,
    val document: ItemDocument? = null,
    /** The result of a conflict: the new version joins every head of [expectedHeads]. */
    val joins: Boolean = false,
)
