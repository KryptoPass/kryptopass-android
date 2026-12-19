package org.kryptopass.sync

import java.util.PriorityQueue
import java.util.TreeMap
import okio.ByteString

/** A stored version without its state or blobs. */
class VersionMeta(
    val recordKind: RecordKind,
    val recordId: ByteString,
    val versionId: ByteString,
    val hash: ByteString,
    val parents: List<ByteString>,
    val recipients: List<ByteString>,
    /** Content hash first, then attachments. */
    val blobs: List<ByteString>,
) {
    override fun toString(): String = "VersionMeta([redacted])"
}

/** A stored deletion mark. */
class DeletionMeta(
    val recordKind: RecordKind,
    val recordId: ByteString,
    val hash: ByteString,
    val recipients: List<ByteString>,
) {
    override fun toString(): String = "DeletionMeta([redacted])"
}

/** Everything a store holds, without payloads, as of one moment. */
class StoreIndex(val versions: List<VersionMeta>, val deletions: List<DeletionMeta>)

/** What applying a batch did. */
data class ApplyOutcome(val inserted: Int, val skipped: Int)

/** Storage for Sync. Every method sees one consistent state. */
interface SyncStore {
    /** Every stored version and deletion mark. */
    fun index(): StoreIndex

    /** How many versions and deletion marks are stored. */
    fun objectCount(): Int

    fun version(id: ByteString): Version?

    /** The deletion mark of a record, if it was deleted. */
    fun deletion(record: ByteString): Deletion?

    fun blob(hash: ByteString): ByteString?

    /** Records exchanged with [peer] before; they keep going to it whatever their recipients. */
    fun sharedRecords(peer: ByteString): Set<ByteString>

    /**
     * Applies a batch verified with [verifyBatch] in one transaction: runs [planApply] inside it,
     * deletes what each new mark deletes, stores new versions and the blobs they need, and records
     * the batch's records as shared with [peer]. Nothing persists on error.
     */
    fun apply(batch: Batch, peer: ByteString): ApplyOutcome

    /** Records that [records] were sent to [peer]. */
    fun markShared(peer: ByteString, records: List<ByteString>)
}

/** Reads [planApply] needs, made inside the store's write transaction. */
interface StoreView {
    /** The record and hash of a stored version. */
    fun versionMeta(id: ByteString): Pair<ByteString, ByteString>?

    /** The hash of a record's deletion mark, if it was deleted. */
    fun deletionHash(record: ByteString): ByteString?

    fun hasBlob(hash: ByteString): Boolean
}

/** What a batch adds to a store. */
class ApplyPlan(
    val deletions: List<Deletion>,
    val versions: List<Version>,
    val blobs: Map<ByteString, ByteString>,
    val skipped: Int,
)

/**
 * Checks a received batch without touching storage: fields, the signature of every object whose author
 * this device knows (trusted or forgotten), that no id repeats with different bytes, and that every blob
 * matches a named hash. An unknown author is not a reason to refuse: the batch comes from a trusted
 * device, and the content is protected by its encryption.
 */
fun verifyBatch(batch: Batch, trust: TrustSource) {
    val authors = HashMap<ByteString, SyncPublicIdentity?>()
    fun author(id: ByteString): SyncPublicIdentity? = if (id in authors) {
        authors[id]
    } else {
        val identity = try {
            trust.lookupHistory(id)
        } catch (error: SyncException) {
            throw error
        } catch (_: Exception) {
            throw SyncException(SyncError.STORAGE)
        }
        authors[id] = identity
        identity
    }
    val records = HashSet<ByteString>()
    for (deletion in batch.deletions) {
        deletion.verifyKnown(author(deletion.author))
        if (!records.add(deletion.recordId)) throw SyncException(SyncError.COLLISION)
    }
    val versions = HashSet<ByteString>()
    val named = HashSet<ByteString>()
    for (version in batch.versions) {
        version.verifyKnown(author(version.author))
        if (!versions.add(version.versionId) || version.recordId in records) {
            throw SyncException(SyncError.COLLISION)
        }
        named.addAll(version.blobs())
    }
    val seen = HashSet<ByteString>()
    for (blob in batch.blobs) {
        val hash = blobHash(blob)
        if (hash !in named || !seen.add(hash)) throw SyncException(SyncError.MISSING_BLOB)
    }
}

/**
 * Decides what a verified batch adds to the store [view] reads. A version of a deleted record is
 * skipped, never stored. Parents must be stored or come earlier in the batch, from the same record;
 * every blob a new version names must be stored or in the batch. An id stored with different signed
 * bytes rejects the batch.
 */
fun planApply(view: StoreView, batch: Batch): ApplyPlan {
    var skipped = 0
    val deletions = ArrayList<Deletion>()
    val deleted = HashSet<ByteString>()
    for (deletion in batch.deletions) {
        // Two devices deleting a record sign different marks; it is deleted either way.
        if (view.deletionHash(deletion.recordId) != null) {
            skipped++
        } else {
            deleted += deletion.recordId
            deletions += deletion
        }
    }
    val offered = HashMap<ByteString, ByteString>()
    batch.blobs.forEach { offered[blobHash(it)] = it }
    val planned = HashMap<ByteString, ByteString>()
    val versions = ArrayList<Version>()
    val blobs = LinkedHashMap<ByteString, ByteString>()
    for (version in batch.versions) {
        if (version.recordId in deleted || view.deletionHash(version.recordId) != null) {
            skipped++
            continue
        }
        val stored = view.versionMeta(version.versionId)
        if (stored != null) {
            if (stored.first != version.recordId || stored.second != version.hash()) {
                throw SyncException(SyncError.COLLISION)
            }
            skipped++
            continue
        }
        for (parent in version.parents) {
            val record = planned[parent] ?: view.versionMeta(parent)?.first
                ?: throw SyncException(SyncError.MISSING_PARENT)
            if (record != version.recordId) throw SyncException(SyncError.CROSS_RECORD_PARENT)
        }
        for (hash in version.blobs()) {
            if (hash in blobs || view.hasBlob(hash)) continue
            blobs[hash] = offered.remove(hash) ?: throw SyncException(SyncError.MISSING_BLOB)
        }
        planned[version.versionId] = version.recordId
        versions += version
    }
    return ApplyPlan(deletions, versions, blobs, skipped)
}

/** What one peer may receive from an index. */
class Routed(
    val heads: List<Head>,
    val versions: Map<ByteString, VersionMeta>,
    /** Version ids with parents first. */
    val order: List<ByteString>,
)

/**
 * Records whose head is encrypted to one of [keys], or that were shared with the peer before, with
 * all their versions; and deletion marks routed the same way.
 */
fun route(index: StoreIndex, keys: List<ByteString>, shared: Set<ByteString>): Routed {
    fun toPeer(recipients: List<ByteString>, record: ByteString) =
        record in shared || recipients.any { it in keys }
    val parents = index.versions.flatMapTo(HashSet()) { it.parents }
    val routedRecords = index.versions
        .filter { it.versionId !in parents && toPeer(it.recipients, it.recordId) }
        .mapTo(HashSet()) { it.recordId }
    val heads = ArrayList<Head>()
    for (deletion in index.deletions) {
        if (toPeer(deletion.recipients, deletion.recordId)) {
            heads += Head(deletion.recordKind, deletion.recordId, null, deletion.hash)
        }
    }
    val versions = TreeMap<ByteString, VersionMeta>(UNSIGNED_BYTES)
    for (meta in index.versions) {
        if (meta.recordId !in routedRecords) continue
        if (meta.versionId !in parents) {
            heads += Head(meta.recordKind, meta.recordId, meta.versionId, meta.hash)
        }
        if (versions.put(meta.versionId, meta) != null) throw SyncException(SyncError.INVALID_STORE)
    }
    heads.sortWith(HEAD_ORDER)
    return Routed(heads, versions, topologicalOrder(versions))
}

/** Order of the manifest: by record, a deletion mark (no version) before any version. */
val HEAD_ORDER: Comparator<Head> = Comparator { left, right ->
    val record = UNSIGNED_BYTES.compare(left.recordId, right.recordId)
    if (record != 0) return@Comparator record
    val a = left.versionId
    val b = right.versionId
    when {
        a == null && b == null -> 0
        a == null -> -1
        b == null -> 1
        else -> UNSIGNED_BYTES.compare(a, b)
    }
}

/** Version ids with every parent before its children. */
fun topologicalOrder(versions: Map<ByteString, VersionMeta>): List<ByteString> {
    val pending = HashMap<ByteString, Int>(versions.size)
    val children = HashMap<ByteString, MutableList<ByteString>>()
    for ((id, meta) in versions) {
        for (parent in meta.parents) {
            val parentMeta = versions[parent] ?: throw SyncException(SyncError.INVALID_STORE)
            if (parentMeta.recordId != meta.recordId) throw SyncException(SyncError.INVALID_STORE)
            children.getOrPut(parent) { ArrayList() }.add(id)
        }
        pending[id] = meta.parents.size
    }
    val ready = PriorityQueue(UNSIGNED_BYTES)
    pending.forEach { (id, count) -> if (count == 0) ready.add(id) }
    val order = ArrayList<ByteString>(versions.size)
    while (ready.isNotEmpty()) {
        val id = ready.remove()
        order += id
        for (child in children[id].orEmpty()) {
            val left = (pending[child] ?: throw SyncException(SyncError.INVALID_STORE)) - 1
            pending[child] = left
            if (left == 0) ready.add(child)
        }
    }
    if (order.size != versions.size) throw SyncException(SyncError.CYCLE)
    return order
}
