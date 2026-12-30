package org.kryptopass.sync

import java.util.PriorityQueue
import java.util.TreeMap
import okio.ByteString

/** A stored version without its state or blobs. */
class VersionMeta(
    val recordKind: RecordKind,
    val recordId: ByteString,
    val versionId: ByteString,
    val author: ByteString,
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
    val author: ByteString,
    val hash: ByteString,
    val recipients: List<ByteString>,
) {
    override fun toString(): String = "DeletionMeta([redacted])"
}

/** Everything a store holds, without payloads, as of one moment. */
class StoreIndex(val versions: List<VersionMeta>, val deletions: List<DeletionMeta>)

/** What applying a batch did. */
data class ApplyOutcome(
    val inserted: Int,
    val skipped: Int,
    /** Objects kept out of the graph for lack of proof or permission. */
    val setAside: Int = 0,
    /** How many of [inserted] are deletion marks. */
    val deletions: Int = 0,
    /** Versions the deletion marks took out. */
    val removed: Int = 0,
)

/** Storage for Sync. Every method sees one consistent state. */
interface SyncStore {
    /** Every stored version and deletion mark. */
    fun index(): StoreIndex

    /** How many versions and deletion marks are stored. */
    fun objectCount(): Int

    /** How many of them are deletion marks. */
    fun deletionCount(): Int

    fun version(id: ByteString): Version?

    /** The deletion mark of a record, if it was deleted. */
    fun deletion(record: ByteString): Deletion?

    fun blob(hash: ByteString): ByteString?

    /** Records exchanged with [peer] before; they keep going to it whatever their recipients. */
    fun sharedRecords(peer: ByteString): Set<ByteString>

    /** Every certificate and revocation stored, all verified. */
    fun statements(): Statements

    /**
     * Stores statements already verified. A certificate or revocation of the same device and key that is
     * stored stays as it is.
     */
    fun addStatements(news: Statements)

    /** Whether the object with this hash was set aside. */
    fun isSetAside(hash: ByteString): Boolean

    /**
     * Applies a batch verified with [verifyBatch] in one transaction: runs [planApply] inside it with
     * what waits for the same records, deletes what each new mark deletes, stores new versions and the
     * blobs they need, keeps the rest aside, and records what the plan says was exchanged as shared with
     * [peer]. Nothing persists on error.
     */
    fun apply(batch: Batch, peer: ByteString, authority: Authority): ApplyOutcome

    /** Decides again everything set aside, after new statements or keys, and prunes what expired. */
    fun reconsider(authority: Authority): ApplyOutcome

    /** Records that [records] were sent to [peer]. */
    fun markShared(peer: ByteString, records: List<ByteString>)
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

/**
 * What this device may offer: without what a revoked device wrote and nobody else built on. Sending that
 * would only be set aside by the receiver.
 */
fun vouched(index: StoreIndex, authority: Authority): StoreIndex {
    val versions = index.versions.associateBy { it.versionId }
    val kept = HashSet<ByteString>()
    for (id in topologicalOrder(versions).asReversed()) {
        val meta = versions.getValue(id)
        if (id in kept || !authority.isRevoked(meta.author)) {
            kept += id
            kept += meta.parents
        }
    }
    return StoreIndex(
        index.versions.filter { it.versionId in kept },
        index.deletions.filter { !authority.isRevoked(it.author) },
    )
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
