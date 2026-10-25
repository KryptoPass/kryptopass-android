package org.kryptopass.sync

import okio.ByteString
import java.util.PriorityQueue

/** Receipt for one directed source-to-destination reconciliation call. */
data class ReconcileOutcome(
    val batchesSent: Int = 0,
    val revisionsSent: Int = 0,
    val duplicates: Int = 0,
    val acknowledged: Int = 0,
)

/**
 * Copies missing source revisions and their ancestors to [destination] in bounded codec-routed
 * batches. Counts are advanced only after `insertBatch` returns from a committed destination
 * transaction. Call this in the opposite direction to exchange destination-only branches.
 */
fun reconcile(source: SyncLedger, destination: SyncLedger): ReconcileOutcome {
    if (source.vaultId != destination.vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
    val vaultId = source.vaultId
    val sourceIndex = source.metadataIndex()
    val destinationIndex = destination.metadataIndex()
    val destinationHashes = HashMap<ByteString, ByteString>(destinationIndex.size)
    for (metadata in destinationIndex) {
        destinationHashes[metadata.revisionId] = metadata.revisionHash
    }

    val missing = HashSet<ByteString>()
    for (metadata in sourceIndex) {
        val destinationHash = destinationHashes[metadata.revisionId]
        if (destinationHash == null) {
            missing += metadata.revisionId
        } else if (destinationHash != metadata.revisionHash) {
            throw SyncException(SyncError.REVISION_ID_COLLISION)
        }
    }
    if (missing.isEmpty()) return ReconcileOutcome()

    val order = topologicalMetadataOrder(sourceIndex)
    val pending = ArrayList<Revision>(SYNC_MAX_REVISIONS_PER_BATCH)
    var estimatedEncodedBytes = 0
    var batchesSent = 0
    var revisionsSent = 0
    var duplicates = 0
    var acknowledged = 0

    fun commitPending() {
        if (pending.isEmpty()) return
        val encoded = RevisionCodec.encodeBatch(vaultId, pending)
        if (encoded.size > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val decoded = RevisionCodec.decodeBatch(encoded)
        if (decoded.vaultId != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
        val applied = destination.insertBatch(decoded.revisions)

        // insertBatch returns only after the destination transaction commits.
        batchesSent = checkedAdd(batchesSent, 1)
        revisionsSent = checkedAdd(revisionsSent, decoded.revisions.size)
        duplicates = checkedAdd(duplicates, applied.duplicates)
        acknowledged = checkedAdd(acknowledged, decoded.revisions.size)
        pending.clear()
        estimatedEncodedBytes = 0
    }

    for (revisionId in order) {
        if (revisionId !in missing) continue
        val revision = source.get(revisionId) ?: throw SyncException(SyncError.INVALID_LEDGER)
        val singleSize = RevisionCodec.encodeBatch(vaultId, listOf(revision)).size
        if (singleSize > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val wouldExceed = pending.isNotEmpty() &&
            (pending.size >= SYNC_MAX_REVISIONS_PER_BATCH ||
                estimatedEncodedBytes > SYNC_MAX_BATCH_BYTES - singleSize)
        if (wouldExceed) commitPending()
        estimatedEncodedBytes = checkedAdd(estimatedEncodedBytes, singleSize)
        pending += revision
    }
    commitPending()

    return ReconcileOutcome(
        batchesSent = batchesSent,
        revisionsSent = revisionsSent,
        duplicates = duplicates,
        acknowledged = acknowledged,
    )
}

private fun topologicalMetadataOrder(index: List<RevisionMetadata>): List<ByteString> {
    val byId = HashMap<ByteString, RevisionMetadata>(index.size)
    for (metadata in index) {
        if (byId.put(metadata.revisionId, metadata) != null) {
            throw SyncException(SyncError.REVISION_ID_COLLISION)
        }
    }
    val indegree = HashMap<ByteString, Int>(index.size)
    val children = HashMap<ByteString, MutableList<ByteString>>()
    for (metadata in index) {
        var degree = 0
        for (parentId in metadata.parentRevisionIds) {
            if (parentId in byId) {
                degree++
                children.getOrPut(parentId) { ArrayList() }.add(metadata.revisionId)
            }
        }
        indegree[metadata.revisionId] = degree
    }
    val ready = PriorityQueue(BYTE_STRING_COMPARATOR)
    for ((revisionId, degree) in indegree) if (degree == 0) ready.add(revisionId)
    val order = ArrayList<ByteString>(index.size)
    while (ready.isNotEmpty()) {
        val revisionId = ready.remove()
        order += revisionId
        for (childId in children[revisionId].orEmpty()) {
            val next = (indegree[childId] ?: throw SyncException(SyncError.INVALID_LEDGER)) - 1
            indegree[childId] = next
            if (next == 0) ready.add(childId)
        }
    }
    if (order.size != index.size) throw SyncException(SyncError.CYCLE)
    return order
}

private val BYTE_STRING_COMPARATOR = Comparator<ByteString> { left, right ->
    val count = minOf(left.size, right.size)
    for (index in 0 until count) {
        val a = left[index].toInt() and 0xff
        val b = right[index].toInt() and 0xff
        if (a != b) return@Comparator a - b
    }
    left.size - right.size
}

private fun checkedAdd(left: Int, right: Int): Int =
    try {
        Math.addExact(left, right)
    } catch (_: ArithmeticException) {
        throw SyncException(SyncError.LIMIT_EXCEEDED)
    }
