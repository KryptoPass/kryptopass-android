package org.kryptopass.vault

import java.nio.ByteBuffer
import java.util.UUID
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncStore
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.freshId

/** Why a vault operation was refused. [code] is stable and carries no value. */
class VaultException(val code: Code) : Exception("vault:${code.name}") {
    enum class Code { NOT_FOUND, STALE, CONFLICTED, NOT_READABLE, MISSING_CERTIFICATE, NO_RECIPIENTS, UNKNOWN_FOLDER, CONFLICT_UNSUPPORTED }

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
    val conflicted: Boolean,
) {
    override fun toString(): String = "OpenedItem(<redacted>)"
}

/** A record stored here that no open key reads; it is kept and keeps travelling. */
class OpaqueItem(val id: UUID, val heads: List<ByteString>, val recipients: List<String>) {
    override fun toString(): String = "OpaqueItem(<redacted>)"
}

class OpenedFolder(val id: UUID, val heads: List<ByteString>, val state: FolderState) {
    override fun toString(): String = "OpenedFolder(<redacted>)"
}

/** History metadata contains no decrypted content. */
class ItemRevision(val id: ByteString, val clock: Clock, val isHead: Boolean)

class ItemConflict(val first: OpenedItem, val second: OpenedItem, val base: OpenedItem?) {
    override fun toString() = "ItemConflict(<redacted>)"
}

class VaultProjection(
    val items: List<OpenedItem>,
    val opaque: List<OpaqueItem>,
    val folders: List<OpenedFolder>,
    /** Records whose bytes this device holds but could not understand. */
    val unreadable: Int,
)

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
    /** The other heads this edit merges, as a conflict's result. */
    val mergeWith: List<ByteString> = emptyList(),
)

/**
 * The vault's use cases, over a store and a cipher: Desktop's `Vault`. A version is signed by this
 * device; content is a blob named by hash, so changing only the state does not resend it. All calls
 * block; callers run them off the main thread.
 */
class Vault(
    private val store: VaultStore,
    private val cipher: VaultCipher,
    private val identity: SyncIdentity,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** A change hint: grows with every stored object. */
    fun changeCount(): Int = store.objectCount()

    /** All revisions of an item, newest first. The encrypted payload is opened on demand. */
    fun history(id: UUID): List<ItemRevision> {
        val record = bytes(id)
        val heads = store.heads(record).toSet()
        return store.index().versions.asSequence()
            .filter { it.recordKind == RecordKind.ITEM && it.recordId == record }
            .map { meta -> store.version(meta.versionId) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
            .sortedWith(compareByDescending<Version> { it.clock }.thenByDescending(UNSIGNED_BYTES) { it.versionId })
            .map { ItemRevision(it.versionId, it.clock, it.versionId in heads) }.toList()
    }

    /** Opens exactly one revision of this item; another item's revision can never be substituted. */
    fun openRevision(id: UUID, versionId: ByteString): OpenedItem {
        val version = store.version(versionId) ?: throw VaultException(VaultException.Code.NOT_FOUND)
        if (version.recordKind != RecordKind.ITEM || version.recordId != bytes(id)) throw VaultException(VaultException.Code.NOT_FOUND)
        return openItem(id, version, store.heads(bytes(id))) ?: throw VaultException(VaultException.Code.NOT_READABLE)
    }

    /** Restores old state and content as a new revision, retaining the current recipients. */
    fun restoreRevision(id: UUID, expectedHeads: List<ByteString>, versionId: ByteString) {
        if (expectedHeads.size != 1) throw VaultException(VaultException.Code.CONFLICTED)
        val previous = openRevision(id, versionId)
        update(ItemEdit(id = id, expectedHeads = expectedHeads, title = previous.state.title,
            folder = previous.state.folder, moveFolder = true, favorite = previous.state.favorite,
            trashed = previous.state.trashed, icon = previous.state.icon, changeIcon = true,
            document = previous.document))
    }

    /** Opens both heads and their newest common ancestor. Refuses unsupported recipient changes. */
    fun openConflict(id: UUID, expectedHeads: List<ByteString>): ItemConflict {
        val record = bytes(id)
        val current = store.heads(record).sortedWith(UNSIGNED_BYTES)
        if (current != expectedHeads.sortedWith(UNSIGNED_BYTES)) throw VaultException(VaultException.Code.STALE)
        if (current.size != 2) throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        val heads = current.map { store.version(it) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
            .sortedWith(compareByDescending<Version> { it.clock }.thenByDescending(UNSIGNED_BYTES) { it.versionId })
        if (heads.any { it.recordId != record || it.recordKind != RecordKind.ITEM } || heads[0].recipients != heads[1].recipients) {
            throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        }
        val first = openItem(id, heads[0], current) ?: throw VaultException(VaultException.Code.NOT_READABLE)
        val second = openItem(id, heads[1], current) ?: throw VaultException(VaultException.Code.NOT_READABLE)
        if (first.document.template != second.document.template || first.document.templateVersion != second.document.templateVersion) {
            throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        }
        val graph = store.index().versions.filter { it.recordId == record }.associateBy { it.versionId }
        fun ancestors(start: ByteString): Set<ByteString> {
            val seen = HashSet<ByteString>()
            val pending = ArrayDeque<ByteString>()
            pending.add(start)
            while (pending.isNotEmpty()) {
                val next = pending.removeFirst()
                if (seen.add(next)) graph[next]?.parents?.forEach(pending::addLast)
            }
            return seen
        }
        val common = ancestors(heads[0].versionId).intersect(ancestors(heads[1].versionId))
        val baseVersion = common.mapNotNull(store::version)
            .maxWithOrNull(compareBy<Version> { it.clock }.thenBy(UNSIGNED_BYTES) { it.versionId })
        val base = baseVersion?.let { openItem(id, it, current) }
            ?.takeIf { it.document.template == first.document.template && it.document.templateVersion == first.document.templateVersion }
        return ItemConflict(first, second, base)
    }

    /** Joins exactly the reviewed heads in a single new signed revision. */
    fun resolveConflict(id: UUID, expectedHeads: List<ByteString>, state: ItemState, document: ItemDocument) {
        if (expectedHeads.size != 2 || state.template != document.template) throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        update(ItemEdit(id = id, expectedHeads = expectedHeads, title = state.title, folder = state.folder,
            moveFolder = true, favorite = state.favorite, trashed = state.trashed,
            icon = state.icon, changeIcon = true, document = document, mergeWith = expectedHeads))
    }

    /** Decrypts every record this device can read. [previous] avoids reopening unchanged heads. */
    fun open(previous: VaultProjection? = null, ensureActive: () -> Unit = {}): VaultProjection {
        val index = store.index()
        val known = previous?.items.orEmpty().filter { !it.conflicted }.associateBy { it.head }
        val parents = index.versions.flatMapTo(HashSet()) { it.parents }
        val items = ArrayList<OpenedItem>()
        val opaque = ArrayList<OpaqueItem>()
        val folders = ArrayList<OpenedFolder>()
        var unreadable = 0
        val headsByRecord = index.versions.filter { it.versionId !in parents }.groupBy { it.recordId }
        for ((record, heads) in headsByRecord) {
            ensureActive()
            val ids = heads.map { it.versionId }.sortedWith(UNSIGNED_BYTES)
            val id = uuid(record)
            val versions = heads.map { store.version(it.versionId) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
                .sortedWith(compareByDescending<Version> { it.clock }.thenByDescending(UNSIGNED_BYTES) { it.versionId })
            if (heads.first().recordKind == RecordKind.FOLDER) {
                val opened = versions.firstNotNullOfOrNull { version -> openFolderState(version) }
                if (opened != null) folders += OpenedFolder(id, ids, opened)
                continue
            }
            val single = ids.singleOrNull()?.let { known[it] }
            if (single != null && single.id == id) {
                items += single
                continue
            }
            try {
                val opened = versions.firstNotNullOfOrNull { version -> openItem(id, version, ids) }
                if (opened != null) items += opened
                else opaque += OpaqueItem(id, ids, fingerprints(versions.first().recipients))
            } catch (_: VaultFormatException) {
                unreadable++
                opaque += OpaqueItem(id, ids, fingerprints(versions.first().recipients))
            }
        }
        return VaultProjection(items, opaque, folders, unreadable)
    }

    fun create(state: ItemState, document: ItemDocument, recipients: List<String>): UUID {
        if (recipients.isEmpty()) throw VaultException(VaultException.Code.NO_RECIPIENTS)
        val id = UUID.randomUUID()
        val content = cipher.encrypt(document.encode(), recipients).toByteString()
        val hash = blobHash(content)
        val version = sign(RecordKind.ITEM, bytes(id), emptyList(), recipients, state.encode(), hash)
        store.appendLocal(version, listOf(content), emptyList())
        return id
    }

    /** Applies [edit] on the newest head. Without new content the content blob is reused. */
    fun update(edit: ItemEdit) {
        val record = bytes(edit.id)
        val current = store.heads(record).sortedWith(UNSIGNED_BYTES)
        if (current != edit.expectedHeads.sortedWith(UNSIGNED_BYTES)) throw VaultException(VaultException.Code.STALE)
        // With several heads only a merge that names all the others may write on top of them.
        if (current.size > 1 && !edit.mergeWith.containsAll(current.drop(1)) && !edit.mergeWith.containsAll(current.dropLast(1))) {
            throw VaultException(VaultException.Code.CONFLICTED)
        }
        val versions = current.map { store.version(it) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
        val newest = versions.maxWithOrNull(compareBy<Version> { it.clock }.thenBy(UNSIGNED_BYTES) { it.versionId })
            ?: throw VaultException(VaultException.Code.NOT_FOUND)
        val base = readState(newest) ?: throw VaultException(VaultException.Code.NOT_READABLE)
        val state = base.copy(
            title = edit.title ?: base.title,
            folder = if (edit.moveFolder) edit.folder else base.folder,
            favorite = edit.favorite ?: base.favorite,
            trashed = edit.trashed ?: base.trashed,
            icon = if (edit.changeIcon) edit.icon else base.icon,
        )
        val recipients = fingerprints(newest.recipients)
        var contentHash = newest.contentHash ?: throw VaultException(VaultException.Code.NOT_FOUND)
        val blobs = ArrayList<ByteString>()
        val document = edit.document
        if (document != null) {
            if (document.template != base.template) throw VaultFormatException("template_changed")
            val stored = store.blob(contentHash)?.let { cipher.decrypt(it.toByteArray()) }
            val encoded = document.encode()
            if (stored == null || !stored.contentEquals(encoded)) {
                val content = cipher.encrypt(encoded, recipients).toByteString()
                contentHash = blobHash(content)
                blobs += content
            }
            stored?.fill(0)
            encoded.fill(0)
        }
        val version = sign(RecordKind.ITEM, record, versions, recipients, state.encode(), contentHash)
        store.appendLocal(version, blobs, current)
    }

    /** Deletes an item for good, leaving only a signed mark that stops it coming back. */
    fun remove(id: UUID, expectedHeads: List<ByteString>) {
        val record = bytes(id)
        val current = store.heads(record).sortedWith(UNSIGNED_BYTES)
        if (current.isEmpty()) throw VaultException(VaultException.Code.NOT_FOUND)
        if (current != expectedHeads.sortedWith(UNSIGNED_BYTES)) throw VaultException(VaultException.Code.STALE)
        val versions = current.map { store.version(it) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
        val deletion = Deletion.sign(
            versions.first().recordKind,
            record,
            Clock.next(now(), versions.map { it.clock }),
            versions.flatMap { it.recipients }.distinct(),
            identity,
        )
        store.removeLocal(deletion, current)
    }

    /** What other devices deleted lately and this device can open. */
    fun deletedElsewhere(): List<DeletedElsewhere> = store.recoverable().mapNotNull { kept ->
        readState(kept.version)?.let {
            DeletedElsewhere(kept.version.versionId, it.title, kept.deletedBy, kept.deletedAtMillis)
        }
    }

    /** Creates a new item with what [version] held. The deleted one stays deleted on every device. */
    fun restoreDeleted(version: ByteString): UUID {
        val kept = store.recoverable().firstOrNull { it.version.versionId == version }
            ?: throw VaultException(VaultException.Code.NOT_FOUND)
        val state = readState(kept.version) ?: throw VaultException(VaultException.Code.NOT_READABLE)
        val plain = cipher.decrypt(kept.ciphertext.toByteArray())
            ?: throw VaultException(VaultException.Code.NOT_READABLE)
        val document = try {
            ItemDocument.decode(plain)
        } finally {
            plain.fill(0)
        }
        if (document.template != state.template) throw VaultFormatException("template")
        val folder = state.folder?.takeIf { folder ->
            store.heads(bytes(folder)).any { store.version(it)?.recordKind == RecordKind.FOLDER }
        }
        val id = create(
            ItemState(state.title, folder, favorite = false, trashed = false, state.template, icon = null),
            document, fingerprints(kept.version.recipients),
        )
        store.forgetRecoverable(version)
        return id
    }

    /** Drops one for good before its time. */
    fun forgetDeleted(version: ByteString) = store.forgetRecoverable(version)

    fun createFolder(state: FolderState, recipients: List<String>): UUID {
        if (recipients.isEmpty()) throw VaultException(VaultException.Code.NO_RECIPIENTS)
        val id = UUID.randomUUID()
        val version = sign(RecordKind.FOLDER, bytes(id), emptyList(), recipients, state.encode(), null)
        store.appendLocal(version, emptyList(), emptyList())
        return id
    }

    /** A folder edit joins all its heads: folders have no conflicts to review. */
    fun updateFolder(id: UUID, expectedHeads: List<ByteString>, state: FolderState, recipients: List<String>) {
        val record = bytes(id)
        val current = store.heads(record).sortedWith(UNSIGNED_BYTES)
        if (current != expectedHeads.sortedWith(UNSIGNED_BYTES)) throw VaultException(VaultException.Code.STALE)
        val versions = current.map { store.version(it) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
        store.appendLocal(sign(RecordKind.FOLDER, record, versions, recipients, state.encode(), null), emptyList(), current)
    }

    private fun sign(
        kind: RecordKind,
        record: ByteString,
        parents: List<Version>,
        recipients: List<String>,
        statePlain: ByteArray,
        contentHash: ByteString?,
    ): Version {
        val state = try {
            cipher.encrypt(statePlain, recipients).toByteString()
        } finally {
            statePlain.fill(0)
        }
        return Version.sign(
            recordKind = kind,
            recordId = record,
            versionId = freshId(),
            parents = parents.map { it.asParent() },
            clock = Clock.next(now(), parents.map { it.clock }),
            recipients = recipients.map(::fingerprintBytes),
            state = state,
            contentHash = contentHash,
            attachments = emptyList(),
            identity = identity,
        )
    }

    private fun readState(version: Version): ItemState? {
        val plain = cipher.decrypt(version.state.toByteArray()) ?: return null
        return try {
            ItemState.decode(plain)
        } finally {
            plain.fill(0)
        }
    }

    private fun openFolderState(version: Version): FolderState? {
        val plain = cipher.decrypt(version.state.toByteArray()) ?: return null
        return try {
            FolderState.decode(plain)
        } catch (_: VaultFormatException) {
            null
        } finally {
            plain.fill(0)
        }
    }

    private fun openItem(id: UUID, version: Version, heads: List<ByteString>): OpenedItem? {
        val state = readState(version) ?: return null
        val hash = version.contentHash ?: throw VaultFormatException("content")
        val blob = store.blob(hash) ?: throw VaultFormatException("content")
        val plain = cipher.decrypt(blob.toByteArray()) ?: return null
        val document = try {
            ItemDocument.decode(plain)
        } finally {
            plain.fill(0)
        }
        if (document.template != state.template) throw VaultFormatException("template")
        return OpenedItem(id, heads, version.versionId, state, document, fingerprints(version.recipients), heads.size > 1)
    }

    private fun fingerprints(recipients: List<ByteString>) = recipients.map { it.hex().uppercase() }

    companion object {
        fun bytes(id: UUID): ByteString = ByteBuffer.allocate(16)
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .array()
            .toByteString()

        fun uuid(bytes: ByteString): UUID {
            val buffer = ByteBuffer.wrap(bytes.toByteArray())
            return UUID(buffer.long, buffer.long)
        }

        fun fingerprintBytes(hex: String): ByteString =
            ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }.toByteString()
    }
}
