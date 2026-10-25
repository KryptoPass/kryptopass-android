package org.kryptopass.sync

import okio.ByteString
import java.util.Collections
import java.util.LinkedHashMap

/** Public causal metadata; it never contains revision ciphertext. */
class RevisionMetadata(
    val recordId: ByteString,
    val revisionId: ByteString,
    val revisionHash: ByteString,
    parentRevisionIds: List<ByteString>,
    val ciphertextLength: Int,
) {
    init {
        if (parentRevisionIds.size > SYNC_MAX_PARENTS) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
    }

    val parentRevisionIds: List<ByteString> =
        Collections.unmodifiableList(ArrayList(parentRevisionIds))

    override fun toString(): String = "RevisionMetadata([redacted])"
}

/** Operations available inside one atomic ledger transaction. */
interface LedgerTransaction {
    /** Returns only bounded causal metadata, never copying stored ciphertext. */
    fun index(): List<RevisionMetadata>

    /** Loads one revision. Implementations must bound every field before allocating it. */
    fun get(revisionId: ByteString): Revision?

    /** Inserts one immutable object; callers provide topological order. */
    fun insert(revision: Revision)
}

/** A single-vault transactional store for immutable encrypted revisions. */
interface LedgerStore : AutoCloseable {
    val vaultId: ByteString

    /** Cheap change hint only; it never replaces validation when loading or accepting objects. */
    fun changeCount(): Int = transaction { it.index().size }

    /**
     * Runs a synchronous transaction callback on the caller's thread. The transaction object is
     * valid only on that thread and only until the callback returns; it must not escape the block.
     */
    fun <T> transaction(block: (LedgerTransaction) -> T): T
}

/**
 * In-memory transactional store for isolated use and tests.
 *
 * Each transaction copies only the map of immutable revision references. If the callback throws,
 * the copy is discarded. Ciphertext and revision objects are never cloned for rollback.
 */
class MemoryLedgerStore(override val vaultId: ByteString) : LedgerStore {
    private val monitor = Any()
    private var revisions: Map<ByteString, StoredRevision> = emptyMap()
    private var closed = false
    private var transactionActive = false

    init {
        validateLedgerId(vaultId)
    }

    override fun changeCount(): Int = synchronized(monitor) {
        ensureOpen()
        if (transactionActive) throw SyncException(SyncError.STORAGE)
        revisions.size
    }

    override fun <T> transaction(block: (LedgerTransaction) -> T): T = synchronized(monitor) {
        ensureOpen()
        if (transactionActive) throw SyncException(SyncError.STORAGE)
        transactionActive = true
        var transaction: MemoryTransaction? = null
        try {
            transaction = MemoryTransaction(LinkedHashMap(revisions), Thread.currentThread())
            val result = block(transaction)
            ensureOpen()
            transaction.commit()
            result
        } finally {
            transaction?.finish()
            transactionActive = false
        }
    }

    override fun close() = synchronized(monitor) {
        closed = true
        revisions = emptyMap()
    }

    private fun ensureOpen() {
        if (closed) throw SyncException(SyncError.STORAGE)
    }

    private inner class MemoryTransaction(
        private val working: LinkedHashMap<ByteString, StoredRevision>,
        private val owner: Thread,
    ) : LedgerTransaction {
        private var active = true
        private var ciphertextBytes = working.values.sumOf { it.metadata.ciphertextLength.toLong() }

        override fun index(): List<RevisionMetadata> {
            ensureActive()
            val metadata = ArrayList<RevisionMetadata>(working.size)
            for (entry in working.values) metadata += entry.metadata
            return Collections.unmodifiableList(metadata)
        }

        override fun get(revisionId: ByteString): Revision? {
            ensureActive()
            return working[revisionId]?.revision
        }

        override fun insert(revision: Revision) {
            ensureActive()
            if (revision.vaultId != this@MemoryLedgerStore.vaultId) {
                throw SyncException(SyncError.VAULT_MISMATCH)
            }
            if (working.containsKey(revision.revisionId)) {
                throw SyncException(SyncError.REVISION_ID_COLLISION)
            }
            if (working.size >= SYNC_MAX_LEDGER_REVISIONS ||
                revision.ciphertext.size > SYNC_MAX_CIPHERTEXT_BYTES
            ) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val nextCiphertextBytes = ciphertextBytes + revision.ciphertext.size
            if (nextCiphertextBytes > SYNC_MAX_LEDGER_CIPHERTEXT_BYTES) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            if (revision.parentRevisionIds.size > SYNC_MAX_PARENTS) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            val metadata = RevisionMetadata(
                recordId = revision.recordId,
                revisionId = revision.revisionId,
                revisionHash = revision.objectHash(),
                parentRevisionIds = revision.parentRevisionIds,
                ciphertextLength = revision.ciphertext.size,
            )
            working[revision.revisionId] = StoredRevision(revision, metadata)
            ciphertextBytes = nextCiphertextBytes
        }

        fun commit() {
            ensureActive()
            revisions = Collections.unmodifiableMap(working)
        }

        fun finish() {
            active = false
        }

        private fun ensureActive() {
            if (Thread.currentThread() !== owner) throw SyncException(SyncError.STORAGE)
            ensureOpen()
            if (!active) throw SyncException(SyncError.STORAGE)
        }
    }

    private data class StoredRevision(
        val revision: Revision,
        val metadata: RevisionMetadata,
    )
}

internal fun validateLedgerId(id: ByteString) {
    if (id.size != 16 || id.toByteArray().all { it == 0.toByte() }) {
        throw SyncException(SyncError.INVALID_REVISION)
    }
}
