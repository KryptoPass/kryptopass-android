package org.kryptopass.core

import java.nio.ByteBuffer
import java.util.PriorityQueue
import java.util.UUID
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.UNSIGNED_BYTES
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.freshId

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

    /** All revisions of an item, the newest first and each one before its parents. Their content is opened on demand. */
    fun history(id: UUID): List<ItemRevision> {
        val versions = recordVersions(bytes(id))
        val heads = versions.keys - versions.values.flatMapTo(HashSet()) { version -> version.parents.map { it.versionId } }
        // The clock is only what each author said: the graph has the last word.
        val waiting = HashMap<ByteString, Int>()
        versions.values.forEach { version -> version.parents.forEach { waiting.merge(it.versionId, 1, Int::plus) } }
        val ready = PriorityQueue(NEWEST)
        heads.forEach { ready += versions.getValue(it) }
        val order = ArrayList<ItemRevision>(versions.size)
        while (ready.isNotEmpty()) {
            val next = ready.remove()
            val parents = next.parents.map { it.versionId }
            order += ItemRevision(next.versionId, next.clock, next.author, parents, next.versionId in heads)
            for (parent in parents) if (waiting.merge(parent, -1, Int::plus) == 0) ready += versions.getValue(parent)
        }
        return order
    }

    /** Opens exactly one revision of this item; another item's revision can never be substituted. */
    fun openRevision(id: UUID, versionId: ByteString): OpenedItem {
        val version = store.version(versionId) ?: throw VaultException(VaultException.Code.NOT_FOUND)
        if (version.recordKind != RecordKind.ITEM || version.recordId != bytes(id)) throw VaultException(VaultException.Code.NOT_FOUND)
        return openItem(id, version, store.heads(bytes(id))) ?: throw VaultException(VaultException.Code.NOT_READABLE)
    }

    /** Writes a revision equal to an old one on top of the current one, out of the trash and for the current recipients. */
    fun restoreRevision(id: UUID, expectedHeads: List<ByteString>, versionId: ByteString) {
        if (expectedHeads.size != 1) throw VaultException(VaultException.Code.CONFLICTED)
        val previous = openRevision(id, versionId)
        update(ItemEdit(id = id, expectedHeads = expectedHeads, title = previous.state.title,
            folder = previous.state.folder, moveFolder = true, favorite = previous.state.favorite,
            trashed = false, icon = previous.state.icon, changeIcon = true, document = previous.document))
    }

    /**
     * Opens every head of a conflict and what they have in common.
     *
     * Refuses one whose heads differ in what cannot be joined datum by datum: the template or the recipients.
     */
    fun openConflict(id: UUID, expectedHeads: List<ByteString>): ItemConflict {
        val record = bytes(id)
        val current = store.heads(record).sortedWith(UNSIGNED_BYTES)
        if (current != expectedHeads.sortedWith(UNSIGNED_BYTES) || current.size < 2) throw VaultException(VaultException.Code.STALE)
        val versions = recordVersions(record)
        val heads = current.map(versions::getValue).sortedWith(NEWEST)
        if (heads.any { it.recipients != heads[0].recipients }) throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        val opened = heads.map { openItem(id, it, current) ?: throw VaultException(VaultException.Code.CONFLICT_UNREADABLE) }
        if (opened.any { !it.sameShapeAs(opened[0]) }) throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        fun old(version: ByteString): OpenedItem? = try {
            openItem(id, versions.getValue(version), current)?.takeIf { it.sameShapeAs(opened[0]) }
        } catch (_: VaultFormatException) {
            null
        }
        return ItemConflict.of(opened, versions.mapValues { (_, version) -> version.parents.map { it.versionId } }, ::old)
    }

    /** Joins exactly the reviewed heads in a single new signed revision. */
    fun resolveConflict(id: UUID, expectedHeads: List<ByteString>, state: ItemState, document: ItemDocument) {
        if (expectedHeads.size < 2 || state.template != document.template) throw VaultException(VaultException.Code.CONFLICT_UNSUPPORTED)
        update(ItemEdit(id = id, expectedHeads = expectedHeads, title = state.title, folder = state.folder,
            moveFolder = true, favorite = state.favorite, trashed = state.trashed,
            icon = state.icon, changeIcon = true, document = document, joins = true))
    }

    /**
     * Writes on top of [base] although it is no longer the current version: the item is left with one more head, for
     * the person to join. So nothing is lost of what was written here while a change came from another device.
     */
    fun branch(id: UUID, base: ByteString, state: ItemState, document: ItemDocument) {
        val record = bytes(id)
        val current = store.heads(record)
        val parent = store.version(base)?.takeIf { it.recordId == record && it.recordKind == RecordKind.ITEM }
            ?: throw VaultException(VaultException.Code.NOT_FOUND)
        val before = readState(parent) ?: throw VaultException(VaultException.Code.NOT_READABLE)
        if (state.template != before.template || document.template != before.template) throw VaultFormatException("template_changed")
        val recipients = fingerprints(parent.recipients)
        val content = encrypted(document, recipients)
        store.appendLocal(sign(RecordKind.ITEM, record, listOf(parent), recipients, state.encode(), blobHash(content)), listOf(content), current)
    }

    /** Decrypts every record this device can read. [previous] avoids reopening unchanged heads. */
    fun open(previous: VaultProjection? = null, ensureActive: () -> Unit = {}): VaultProjection {
        val known = previous?.items.orEmpty().associateBy { it.id }
        return survey({ id, heads -> known[id]?.takeIf { it.heads == heads } }, { it }, ensureActive)
    }

    /**
     * Opens the items one by one and keeps only what [describe] takes of each, so that the secrets of the whole vault
     * are never in memory together.
     *
     * @param known what was taken before of an item that still has these heads, not to open it again.
     */
    fun <T : Any> survey(
        known: (UUID, List<ByteString>) -> T?, describe: (OpenedItem) -> T, ensureActive: () -> Unit = {},
    ): VaultSurvey<T> {
        val index = store.index()
        val parents = index.versions.flatMapTo(HashSet()) { it.parents }
        val items = ArrayList<T>()
        val opaque = ArrayList<OpaqueItem>()
        val folders = ArrayList<OpenedFolder>()
        var unreadable = 0
        val headsByRecord = index.versions.filter { it.versionId !in parents }.groupBy { it.recordId }
        for ((record, heads) in headsByRecord) {
            ensureActive()
            val ids = heads.map { it.versionId }.sortedWith(UNSIGNED_BYTES)
            val id = uuid(record)
            val folder = heads.first().recordKind == RecordKind.FOLDER
            val before = if (folder) null else known(id, ids)
            if (before != null) {
                items += before
                continue
            }
            val versions = heads.mapNotNull { store.version(it.versionId) }.sortedWith(NEWEST)
            // Sync deleted it since the index was read: it is gone, and nothing is wrong.
            if (versions.size < heads.size) continue
            if (folder) {
                val opened = versions.firstNotNullOfOrNull(::openFolderState)
                if (opened != null) folders += OpenedFolder(id, ids, opened, versions.flatMap { fingerprints(it.recipients) }.distinct())
                continue
            }
            try {
                val opened = versions.firstNotNullOfOrNull { version -> openItem(id, version, ids, versions) }
                if (opened != null) items += describe(opened)
                else opaque += OpaqueItem(id, ids, fingerprints(versions.first().recipients), versions.first().clock.millis)
            } catch (_: VaultFormatException) {
                if (store.deletion(record) != null) continue
                unreadable++
                opaque += OpaqueItem(id, ids, fingerprints(versions.first().recipients), versions.first().clock.millis)
            }
        }
        return VaultSurvey(items, opaque, folders, unreadable)
    }

    /** The current version of one item. */
    fun openCurrent(id: UUID): OpenedItem {
        val heads = store.heads(bytes(id)).sortedWith(UNSIGNED_BYTES)
        val versions = heads.map { store.version(it) ?: throw VaultException(VaultException.Code.NOT_FOUND) }.sortedWith(NEWEST)
        if (versions.isEmpty() || versions[0].recordKind != RecordKind.ITEM) throw VaultException(VaultException.Code.NOT_FOUND)
        return versions.firstNotNullOfOrNull { openItem(id, it, heads, versions) } ?: throw VaultException(VaultException.Code.NOT_READABLE)
    }

    fun create(state: ItemState, document: ItemDocument, recipients: List<String>): UUID {
        if (recipients.isEmpty()) throw VaultException(VaultException.Code.NO_RECIPIENTS)
        val id = UUID.randomUUID()
        val content = encrypted(document, recipients)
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
        if (current.size > 1 && !edit.joins) throw VaultException(VaultException.Code.CONFLICTED)
        val versions = current.map { store.version(it) ?: throw VaultException(VaultException.Code.NOT_FOUND) }
        val newest = versions.sortedWith(NEWEST).firstOrNull() ?: throw VaultException(VaultException.Code.NOT_FOUND)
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

    /** Every stored version of an item, by id. */
    private fun recordVersions(record: ByteString): Map<ByteString, Version> = store.index().versions
        .filter { it.recordKind == RecordKind.ITEM && it.recordId == record }
        .associate { it.versionId to (store.version(it.versionId) ?: throw VaultException(VaultException.Code.NOT_FOUND)) }

    private fun encrypted(document: ItemDocument, recipients: List<String>): ByteString {
        val plain = document.encode()
        return try {
            cipher.encrypt(plain, recipients).toByteString()
        } finally {
            plain.fill(0)
        }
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

    /** @param parted every head, to tell also the state of each one if there are several. */
    private fun openItem(id: UUID, version: Version, heads: List<ByteString>, parted: List<Version> = emptyList()): OpenedItem? {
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
        val states = if (parted.size < 2) emptyList() else listOf(state) + parted.filter { it !== version }.mapNotNull(::readState)
        return OpenedItem(id, heads, version.versionId, state, document, fingerprints(version.recipients), version.clock.millis, states)
    }

    private fun fingerprints(recipients: List<ByteString>) = recipients.map { it.hex().uppercase() }

    companion object {
        /** The newest first. Which is newer is only a hint: it never decides what is kept. */
        private val NEWEST: Comparator<Version> = compareByDescending<Version> { it.clock }.thenByDescending(UNSIGNED_BYTES) { it.versionId }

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
