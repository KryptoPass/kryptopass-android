package org.kryptopass.sync

import okio.ByteString
import java.util.Collections
import java.util.PriorityQueue

/** Result of applying one atomic batch. */
data class InsertOutcome(val inserted: Int = 0, val duplicates: Int = 0)

/** Validated, bounded single-vault revision ledger. */
class SyncLedger(
    private val store: LedgerStore,
    private val trust: TrustSource,
) {
    val vaultId: ByteString = store.vaultId

    init {
        validateLedgerId(vaultId)
        store.transaction { transaction ->
            val index = transaction.index()
            validateHistoryGraph(vaultId, index)
            for (metadata in index) {
                val revision = transaction.get(metadata.revisionId)
                    ?: throw SyncException(SyncError.INVALID_LEDGER)
                validateRevision(revision, metadata)
                authorize(revision, trust)
            }
        }
    }

    /** Returns the deterministic, bounded list of current record heads. */
    fun manifest(): List<RevisionHead> {
        val index = metadataIndex()
        val heads = calculateHeads(index)
        return Collections.unmodifiableList(heads.sortedWith(HEAD_COMPARATOR))
    }

    /** Returns every current head for [recordId], including parallel conflict heads. */
    fun heads(recordId: ByteString): List<RevisionHead> {
        validateLedgerId(recordId)
        val result = calculateHeads(metadataIndex()).filter { it.recordId == recordId }
        if (result.size > SYNC_MAX_HEADS) throw SyncException(SyncError.LIMIT_EXCEEDED)
        return Collections.unmodifiableList(result.sortedWith(HEAD_COMPARATOR))
    }

    /** Loads one validated immutable object, or null if its identifier is absent. */
    fun get(revisionId: ByteString): Revision? {
        validateLedgerId(revisionId)
        return store.transaction { transaction ->
            val revision = transaction.get(revisionId) ?: return@transaction null
            if (revision.revisionId != revisionId || revision.vaultId != vaultId) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            validateRevisionShape(revision)
            authorize(revision, trust)
            revision
        }
    }

    fun revisionCount(): Int = metadataIndex().size

    /** Scheduling hint for an immutable ledger; snapshots and received objects are still verified. */
    internal fun changeCount(): Int = store.changeCount().also {
        if (it !in 0..SYNC_MAX_LEDGER_REVISIONS) throw SyncException(SyncError.LIMIT_EXCEEDED)
    }

    /**
     * Validates and commits a bounded remote batch. Exact replays are idempotent; every invalid
     * author, object or graph edge rejects the complete transaction.
     */
    fun insertBatch(revisions: List<Revision>): InsertOutcome = insertBatchInternal(revisions, requireEmpty = false)

    /** Imports the first local batch only while the ledger is still empty at commit time. */
    fun insertInitialBatch(revisions: List<Revision>): InsertOutcome =
        insertBatchInternal(revisions, requireEmpty = true)

    private fun insertBatchInternal(revisions: List<Revision>, requireEmpty: Boolean): InsertOutcome {
        if (revisions.isEmpty() && !requireEmpty) return InsertOutcome()
        if (revisions.isEmpty()) {
            return store.transaction { transaction ->
                val index = transaction.index()
                validateHistoryGraph(vaultId, index)
                if (index.isNotEmpty()) throw SyncException(SyncError.HEAD_CONFLICT)
                InsertOutcome()
            }
        }
        if (revisions.size > SYNC_MAX_REVISIONS_PER_BATCH) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        val ciphertextBytes = revisions.sumOf { it.ciphertext.size.toLong() }
        // Every protobuf object carries its ciphertext verbatim, so this is a safe pre-allocation
        // bound before asking the codec to assemble the encoded batch.
        if (ciphertextBytes > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)

        val encoded = RevisionCodec.encodeBatch(vaultId, revisions)
        if (encoded.size > SYNC_MAX_BATCH_BYTES) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val incoming = LinkedHashMap<ByteString, Revision>()
        for (revision in revisions) {
            validateRevisionShape(revision)
            authorize(revision, trust)
            val previous = incoming.putIfAbsent(revision.revisionId, revision)
            if (previous != null && !sameRevision(previous, revision)) {
                throw SyncException(SyncError.REVISION_ID_COLLISION)
            }
        }

        return store.transaction { transaction ->
            val index = transaction.index()
            validateHistoryGraph(vaultId, index)
            if (requireEmpty && index.isNotEmpty()) throw SyncException(SyncError.HEAD_CONFLICT)
            val existing = index.associateBy { it.revisionId }
            if (existing.size != index.size) throw SyncException(SyncError.REVISION_ID_COLLISION)
            val newRevisions = LinkedHashMap<ByteString, Revision>()

            for ((revisionId, revision) in incoming) {
                val oldMetadata = existing[revisionId]
                if (oldMetadata == null) {
                    newRevisions[revisionId] = revision
                    continue
                }
                val stored = transaction.get(revisionId)
                    ?: throw SyncException(SyncError.INVALID_LEDGER)
                validateRevision(stored, oldMetadata)
                if (!sameRevision(stored, revision)) {
                    throw SyncException(SyncError.REVISION_ID_COLLISION)
                }
            }

            val incomingRecords = incoming.mapValues { it.value.recordId }
            val recordById = HashMap<ByteString, ByteString>(existing.size + incoming.size)
            for (metadata in index) recordById[metadata.revisionId] = metadata.recordId
            for ((revisionId, recordId) in incomingRecords) recordById[revisionId] = recordId
            for (revision in incoming.values) {
                for (parentId in revision.parentRevisionIds) {
                    val parentRecordId = recordById[parentId]
                        ?: throw SyncException(SyncError.MISSING_PARENT)
                    if (parentRecordId != revision.recordId) {
                        throw SyncException(SyncError.CROSS_RECORD_PARENT)
                    }
                }
            }

            val order = topologicalOrder(newRevisions)
            val projected = ArrayList<RevisionMetadata>(index.size + newRevisions.size)
            projected.addAll(index)
            for (revision in newRevisions.values) projected += metadataFor(revision)
            validateHistoryGraph(vaultId, projected)

            for (revisionId in order) transaction.insert(newRevisions.getValue(revisionId))
            InsertOutcome(
                inserted = newRevisions.size,
                duplicates = revisions.size - newRevisions.size,
            )
        }
    }

    /** Signs and commits a local revision only if the exact current heads still match. */
    fun appendLocal(
        identity: SyncIdentity,
        recordId: ByteString,
        expectedHeads: List<ByteString>,
        operation: Operation,
        ciphertext: ByteString,
    ): Revision {
        validateLedgerId(recordId)
        if (expectedHeads.size > SYNC_MAX_HEADS) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val expected = expectedHeads.sortedWith(BYTE_STRING_COMPARATOR)
        for (index in expected.indices) {
            validateLedgerId(expected[index])
            if (index > 0 && expected[index - 1] == expected[index]) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
        }
        validateOperationCiphertext(operation, ciphertext)

        val publicIdentity = identity.publicIdentity
        authorizeIdentity(publicIdentity, trust)
        return store.transaction { transaction ->
            val index = transaction.index()
            validateHistoryGraph(vaultId, index)
            val current = calculateHeads(index)
                .asSequence()
                .filter { it.recordId == recordId }
                .map { it.revisionId }
                .sortedWith(BYTE_STRING_COMPARATOR)
                .toList()
            if (current != expected) throw SyncException(SyncError.HEAD_CONFLICT)

            val ids = index.asSequence().map { it.revisionId }.toHashSet()
            var revisionId: ByteString? = null
            repeat(4) {
                if (revisionId == null) {
                    val candidate = freshId()
                    if (candidate !in ids) revisionId = candidate
                }
            }
            val freshRevisionId = revisionId ?: throw SyncException(SyncError.RANDOMNESS)
            val revision = Revision.sign(
                vaultId = vaultId,
                recordId = recordId,
                revisionId = freshRevisionId,
                parents = expected,
                operation = operation,
                ciphertext = ciphertext,
                identity = identity,
            )
            validateRevisionShape(revision)
            authorize(revision, trust)
            val projected = ArrayList<RevisionMetadata>(index.size + 1)
            projected.addAll(index)
            projected += metadataFor(revision)
            validateHistoryGraph(vaultId, projected)
            transaction.insert(revision)
            revision
        }
    }

    internal fun metadataIndex(): List<RevisionMetadata> = store.transaction { transaction ->
        val index = transaction.index()
        validateHistoryGraph(vaultId, index)
        index
    }

    private fun validateRevision(revision: Revision, metadata: RevisionMetadata) {
        validateRevisionShape(revision)
        if (revision.revisionId != metadata.revisionId ||
            revision.recordId != metadata.recordId ||
            revision.parentRevisionIds != metadata.parentRevisionIds ||
            revision.ciphertext.size != metadata.ciphertextLength ||
            revision.objectHash() != metadata.revisionHash
        ) {
            throw SyncException(SyncError.INVALID_LEDGER)
        }
    }

    private fun validateRevisionShape(revision: Revision) {
        if (revision.vaultId != vaultId) throw SyncException(SyncError.VAULT_MISMATCH)
        validateLedgerId(revision.recordId)
        validateLedgerId(revision.revisionId)
        if (revision.authorDeviceId.size != 32 ||
            revision.authorDeviceId.toByteArray().all { it == 0.toByte() }
        ) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
        if (revision.parentRevisionIds.size > SYNC_MAX_PARENTS) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        var previous: ByteString? = null
        for (parent in revision.parentRevisionIds) {
            validateLedgerId(parent)
            if (parent == revision.revisionId) throw SyncException(SyncError.SELF_PARENT)
            if (previous != null && BYTE_STRING_COMPARATOR.compare(previous, parent) >= 0) {
                throw SyncException(SyncError.INVALID_REVISION)
            }
            previous = parent
        }
        validateOperationCiphertext(revision.operation, revision.ciphertext)
        if (revision.contentHash.size != 32 || revision.signature.size != 64) {
            throw SyncException(SyncError.INVALID_REVISION)
        }
        // The revision implementation checks the content hash and canonical field widths here.
        revision.canonicalBytes()
        revision.objectHash()
    }

    private fun authorize(revision: Revision, source: TrustSource) {
        val identity = source.lookup(revision.authorDeviceId)
            ?: throw SyncException(SyncError.UNKNOWN_AUTHOR)
        if (identity.deviceId != revision.authorDeviceId) {
            throw SyncException(SyncError.INVALID_SIGNATURE)
        }
        revision.verify(identity)
    }

    private fun metadataFor(revision: Revision): RevisionMetadata = RevisionMetadata(
        recordId = revision.recordId,
        revisionId = revision.revisionId,
        revisionHash = revision.objectHash(),
        parentRevisionIds = revision.parentRevisionIds,
        ciphertextLength = revision.ciphertext.size,
    )

    private fun sameRevision(left: Revision, right: Revision): Boolean =
        left.objectHash() == right.objectHash() &&
            left.signature == right.signature &&
            left.canonicalBytes().contentEquals(right.canonicalBytes())

    private fun topologicalOrder(revisions: Map<ByteString, Revision>): List<ByteString> {
        if (revisions.isEmpty()) return emptyList()
        val indegree = HashMap<ByteString, Int>(revisions.size)
        val children = HashMap<ByteString, MutableList<ByteString>>()
        for ((revisionId, revision) in revisions) {
            var degree = 0
            for (parentId in revision.parentRevisionIds) {
                if (parentId in revisions) {
                    degree++
                    children.getOrPut(parentId) { ArrayList() }.add(revisionId)
                }
            }
            indegree[revisionId] = degree
        }
        val ready = PriorityQueue(BYTE_STRING_COMPARATOR)
        for ((revisionId, degree) in indegree) if (degree == 0) ready.add(revisionId)
        val order = ArrayList<ByteString>(revisions.size)
        while (ready.isNotEmpty()) {
            val revisionId = ready.remove()
            order += revisionId
            for (childId in children[revisionId].orEmpty()) {
                val degree = indegree[childId] ?: throw SyncException(SyncError.INVALID_LEDGER)
                val next = degree - 1
                indegree[childId] = next
                if (next == 0) ready.add(childId)
            }
        }
        if (order.size != revisions.size) throw SyncException(SyncError.CYCLE)
        return order
    }

    private fun calculateHeads(index: List<RevisionMetadata>): List<RevisionHead> {
        val referenced = HashSet<ByteString>()
        for (metadata in index) referenced.addAll(metadata.parentRevisionIds)
        val byRecord = HashMap<ByteString, Int>()
        val heads = ArrayList<RevisionHead>()
        for (metadata in index) {
            if (metadata.revisionId in referenced) continue
            val count = (byRecord[metadata.recordId] ?: 0) + 1
            if (count > SYNC_MAX_HEADS) throw SyncException(SyncError.LIMIT_EXCEEDED)
            byRecord[metadata.recordId] = count
            heads += RevisionHead(metadata.recordId, metadata.revisionId, metadata.revisionHash)
        }
        return heads
    }

    private fun validateHistoryGraph(vaultId: ByteString, index: List<RevisionMetadata>) {
        if (vaultId.size != 16 || index.size > SYNC_MAX_LEDGER_REVISIONS) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        val byId = HashMap<ByteString, RevisionMetadata>(index.size)
        var totalCiphertext = 0L
        for (metadata in index) {
            validateLedgerId(metadata.recordId)
            validateLedgerId(metadata.revisionId)
            if (metadata.revisionHash.size != 32 ||
                metadata.ciphertextLength !in 0..SYNC_MAX_CIPHERTEXT_BYTES
            ) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            totalCiphertext += metadata.ciphertextLength.toLong()
            if (totalCiphertext > SYNC_MAX_LEDGER_CIPHERTEXT_BYTES) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            if (byId.put(metadata.revisionId, metadata) != null) {
                throw SyncException(SyncError.REVISION_ID_COLLISION)
            }
        }

        val normalizedIndex = ArrayList<RevisionMetadata>(index.size)
        for (metadata in index) {
            if (metadata.parentRevisionIds.size > SYNC_MAX_PARENTS) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            var previous: ByteString? = null
            for (parentId in metadata.parentRevisionIds) {
                validateLedgerId(parentId)
                if (parentId == metadata.revisionId) throw SyncException(SyncError.SELF_PARENT)
                if (previous != null && BYTE_STRING_COMPARATOR.compare(previous, parentId) >= 0) {
                    throw SyncException(SyncError.INVALID_LEDGER)
                }
                val parent = byId[parentId] ?: throw SyncException(SyncError.MISSING_PARENT)
                if (parent.recordId != metadata.recordId) {
                    throw SyncException(SyncError.CROSS_RECORD_PARENT)
                }
                previous = parentId
            }
            normalizedIndex += metadata
        }
        topologicalOrderForMetadata(normalizedIndex)
        calculateHeadsUnchecked(normalizedIndex)
    }

    private fun topologicalOrderForMetadata(index: List<RevisionMetadata>) {
        val indegree = HashMap<ByteString, Int>(index.size)
        val children = HashMap<ByteString, MutableList<ByteString>>()
        for (metadata in index) {
            indegree[metadata.revisionId] = metadata.parentRevisionIds.size
            for (parentId in metadata.parentRevisionIds) {
                children.getOrPut(parentId) { ArrayList() }.add(metadata.revisionId)
            }
        }
        val ready = PriorityQueue(BYTE_STRING_COMPARATOR)
        for ((revisionId, degree) in indegree) if (degree == 0) ready.add(revisionId)
        var visited = 0
        while (ready.isNotEmpty()) {
            val revisionId = ready.remove()
            visited++
            for (childId in children[revisionId].orEmpty()) {
                val next = (indegree[childId] ?: throw SyncException(SyncError.INVALID_LEDGER)) - 1
                indegree[childId] = next
                if (next == 0) ready.add(childId)
            }
        }
        if (visited != index.size) throw SyncException(SyncError.CYCLE)
    }

    private fun calculateHeadsUnchecked(index: List<RevisionMetadata>) {
        val referenced = HashSet<ByteString>()
        for (metadata in index) referenced.addAll(metadata.parentRevisionIds)
        val byRecord = HashMap<ByteString, Int>()
        for (metadata in index) {
            if (metadata.revisionId in referenced) continue
            val count = (byRecord[metadata.recordId] ?: 0) + 1
            if (count > SYNC_MAX_HEADS) throw SyncException(SyncError.LIMIT_EXCEEDED)
            byRecord[metadata.recordId] = count
        }
    }

    private fun validateOperationCiphertext(operation: Operation, ciphertext: ByteString) {
        if (ciphertext.size > SYNC_MAX_CIPHERTEXT_BYTES) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        when (operation) {
            Operation.WRITE -> if (ciphertext.size == 0) throw SyncException(SyncError.INVALID_REVISION)
            Operation.DELETE -> if (ciphertext.size != 0) throw SyncException(SyncError.INVALID_REVISION)
        }
    }

    private fun authorizeIdentity(identity: SyncPublicIdentity, source: TrustSource) {
        val trusted = source.lookup(identity.deviceId)
            ?: throw SyncException(SyncError.UNKNOWN_AUTHOR)
        if (trusted != identity) throw SyncException(SyncError.INVALID_SIGNATURE)
    }

    private companion object {
        val BYTE_STRING_COMPARATOR = Comparator<ByteString> { left, right ->
            val count = minOf(left.size, right.size)
            for (index in 0 until count) {
                val a = left[index].toInt() and 0xff
                val b = right[index].toInt() and 0xff
                if (a != b) return@Comparator a - b
            }
            left.size - right.size
        }

        val HEAD_COMPARATOR = Comparator<RevisionHead> { left, right ->
            val record = BYTE_STRING_COMPARATOR.compare(left.recordId, right.recordId)
            if (record != 0) record else BYTE_STRING_COMPARATOR.compare(left.revisionId, right.revisionId)
        }
    }
}
