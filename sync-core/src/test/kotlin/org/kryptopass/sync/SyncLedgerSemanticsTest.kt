package org.kryptopass.sync

import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val TEST_VAULT = ByteArray(16) { 0x19 }.toByteString()

class SyncLedgerSemanticsTest {
    @Test
    fun twoOfflineLedgersKeepParallelEditsUntilExplicitMergeAndRejectStaleCas() {
        val alice = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val bob = signerFromFixture(loadSyncFixture("sync_revision_unsigned_parent_order_v1.json")).identity
        val trust = trustFor(alice.publicIdentity, bob.publicIdentity)
        val left = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val right = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val record = testId(3)

        val root = left.appendLocal(alice, record, emptyList(), Operation.WRITE, bytes("root"))
        assertEquals(1, right.insertBatch(listOf(root)).inserted)
        val aliceEdit = left.appendLocal(alice, record, listOf(root.revisionId), Operation.WRITE, bytes("alice"))
        val bobEdit = right.appendLocal(bob, record, listOf(root.revisionId), Operation.WRITE, bytes("bob"))
        left.insertBatch(listOf(bobEdit))
        right.insertBatch(listOf(aliceEdit))

        val expectedHeads = setOf(aliceEdit.revisionId, bobEdit.revisionId)
        assertEquals(expectedHeads, left.heads(record).map { it.revisionId }.toSet())
        assertEquals(expectedHeads, right.heads(record).map { it.revisionId }.toSet())
        expectSyncError(SyncError.HEAD_CONFLICT) {
            left.appendLocal(alice, record, listOf(root.revisionId), Operation.WRITE, bytes("stale"))
        }

        val merge = left.appendLocal(
            alice,
            record,
            expectedHeads.sortedBy { it.toByteArray().toHex() },
            Operation.WRITE,
            bytes("merged"),
        )
        right.insertBatch(listOf(merge))
        assertEquals(listOf(merge.revisionId), left.heads(record).map { it.revisionId })
        assertEquals(listOf(merge.revisionId), right.heads(record).map { it.revisionId })
        assertEquals(4, left.revisionCount())
        assertEquals(4, right.revisionCount())
    }

    @Test
    fun deleteVersusEditRemainsAConflictAndReplayingAncestorsDoesNotResurrect() {
        val alice = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val bob = signerFromFixture(loadSyncFixture("sync_revision_unsigned_parent_order_v1.json")).identity
        val trust = trustFor(alice.publicIdentity, bob.publicIdentity)
        val left = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val right = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val record = testId(5)

        val root = left.appendLocal(alice, record, emptyList(), Operation.WRITE, bytes("root"))
        right.insertBatch(listOf(root))
        val tombstone = left.appendLocal(alice, record, listOf(root.revisionId), Operation.DELETE, ByteString.EMPTY)
        val offlineEdit = right.appendLocal(
            bob,
            record,
            listOf(root.revisionId),
            Operation.WRITE,
            bytes("offline edit"),
        )
        left.insertBatch(listOf(offlineEdit))
        right.insertBatch(listOf(tombstone))

        val conflictHeads = setOf(tombstone.revisionId, offlineEdit.revisionId)
        assertEquals(conflictHeads, left.heads(record).map { it.revisionId }.toSet())
        assertEquals(Operation.DELETE, assertNotNullRevision(left, tombstone.revisionId).operation)
        assertEquals(0, left.insertBatch(listOf(root)).inserted)
        assertEquals(1, left.insertBatch(listOf(root)).duplicates)
        assertEquals(conflictHeads, left.heads(record).map { it.revisionId }.toSet())
        assertNotNull(left.get(tombstone.revisionId))

        val intentionalRestore = right.appendLocal(
            bob,
            record,
            conflictHeads.sortedBy { it.toByteArray().toHex() },
            Operation.WRITE,
            bytes("intentional restore"),
        )
        left.insertBatch(listOf(intentionalRestore))
        assertEquals(listOf(intentionalRestore.revisionId), left.heads(record).map { it.revisionId })
        assertEquals(listOf(intentionalRestore.revisionId), right.heads(record).map { it.revisionId })
    }

    @Test
    fun batchAcceptsOutOfOrderAncestorsAndRejectsInvalidGraphsAtomically() {
        val identity = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val trust = trustFor(identity.publicIdentity)
        val ledger = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val record = testId(6)
        val root = revision(identity, record, testId(10), emptyList(), "root")
        val child = revision(identity, record, testId(11), listOf(root.revisionId), "child")

        ledger.insertBatch(listOf(child, root))
        assertEquals(listOf(child.revisionId), ledger.heads(record).map { it.revisionId })

        val before = ledger.revisionCount()
        val missingParent = revision(identity, testId(12), testId(12), listOf(testId(99)), "missing")
        expectSyncError(SyncError.MISSING_PARENT) { ledger.insertBatch(listOf(missingParent)) }

        val crossRecordParent = revision(identity, testId(13), testId(13), listOf(root.revisionId), "cross-record")
        expectSyncError(SyncError.CROSS_RECORD_PARENT) { ledger.insertBatch(listOf(crossRecordParent)) }

        val selfParent = revision(identity, testId(14), testId(14), listOf(testId(14)), "self")
        expectSyncError(SyncError.SELF_PARENT) { ledger.insertBatch(listOf(selfParent)) }

        val cycleLeft = revision(identity, testId(15), testId(15), listOf(testId(16)), "cycle-left")
        val cycleRight = revision(identity, testId(15), testId(16), listOf(testId(15)), "cycle-right")
        expectSyncError(SyncError.CYCLE) { ledger.insertBatch(listOf(cycleLeft, cycleRight)) }

        assertEquals(before, ledger.revisionCount())
        assertNull(ledger.get(missingParent.revisionId))
        assertNull(ledger.get(crossRecordParent.revisionId))
        assertNull(ledger.get(selfParent.revisionId))
        assertNull(ledger.get(cycleLeft.revisionId))
    }

    @Test
    fun unknownAuthorsTrustSubstitutionAndIdCollisionsRejectWholeBatches() {
        val trusted = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val unknown = signerFromFixture(loadSyncFixture("sync_revision_unsigned_parent_order_v1.json")).identity
        val trust = trustFor(trusted.publicIdentity)
        val ledger = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val allowed = revision(trusted, testId(21), testId(22), emptyList(), "allowed")
        val rejected = revision(unknown, testId(23), testId(24), emptyList(), "unknown")

        expectSyncError(SyncError.UNKNOWN_AUTHOR) { ledger.insertBatch(listOf(allowed, rejected)) }
        assertEquals(0, ledger.revisionCount())

        val substitutionTrust = TrustSource { requested ->
            if (requested == allowed.authorDeviceId) unknown.publicIdentity else null
        }
        val substitutedLedger = SyncLedger(MemoryLedgerStore(TEST_VAULT), substitutionTrust)
        expectSyncError(SyncError.INVALID_SIGNATURE) { substitutedLedger.insertBatch(listOf(allowed)) }
        assertEquals(0, substitutedLedger.revisionCount())

        val originalLedger = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val original = revision(trusted, testId(25), testId(26), emptyList(), "original")
        originalLedger.insertBatch(listOf(original))
        assertEquals(0, originalLedger.insertBatch(listOf(original)).inserted)
        assertEquals(1, originalLedger.insertBatch(listOf(original)).duplicates)

        val unrelated = revision(trusted, testId(27), testId(28), emptyList(), "rollback")
        val collision = revision(trusted, testId(25), testId(26), emptyList(), "same ID, different bytes")
        expectSyncError(SyncError.REVISION_ID_COLLISION) {
            originalLedger.insertBatch(listOf(unrelated, collision))
        }
        assertEquals(1, originalLedger.revisionCount())
        assertNull(originalLedger.get(unrelated.revisionId))
        assertNotNull(originalLedger.get(original.revisionId))
    }

    @Test
    fun reconciliationCommitsInBoundedBatchesAndResumesAfterInterruptedBatch() {
        val identity = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val trust = trustFor(identity.publicIdentity)
        val source = SyncLedger(MemoryLedgerStore(TEST_VAULT), trust)
        val faultStore = FailingInsertLedgerStore(MemoryLedgerStore(TEST_VAULT))
        val destination = SyncLedger(faultStore, trust)
        val record = testId(30)
        var parent: ByteString? = null
        repeat(SYNC_MAX_REVISIONS_PER_BATCH + 8) { index ->
            val revision = source.appendLocal(
                identity,
                record,
                parent?.let(::listOf) ?: emptyList(),
                Operation.WRITE,
                "opaque-${index + 1}".encodeUtf8(),
            )
            parent = revision.revisionId
        }

        faultStore.allowSuccessfulInsertsBeforeFailure = SYNC_MAX_REVISIONS_PER_BATCH
        expectSyncError(SyncError.STORAGE) { reconcile(source, destination) }
        assertEquals(SYNC_MAX_REVISIONS_PER_BATCH, destination.revisionCount())
        assertEquals(1, destination.manifest().size)

        val resumed = reconcile(source, destination)
        assertEquals(1, resumed.batchesSent)
        assertEquals(8, resumed.revisionsSent)
        assertEquals(8, resumed.acknowledged)
        assertEquals(0, resumed.duplicates)
        assertEquals(SYNC_MAX_REVISIONS_PER_BATCH + 8, destination.revisionCount())
        assertEquals(1, destination.manifest().size)

        val replay = reconcile(source, destination)
        assertEquals(0, replay.batchesSent)
        assertEquals(0, replay.revisionsSent)
        assertEquals(0, replay.acknowledged)
        assertEquals(source.manifest(), destination.manifest())
    }

    @Test
    fun maximumCiphertextBoundaryIsAcceptedByTheInMemoryLedger() {
        val identity = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val ledger = SyncLedger(MemoryLedgerStore(TEST_VAULT), trustFor(identity.publicIdentity))
        val ciphertext = ByteArray(SYNC_MAX_CIPHERTEXT_BYTES) { (it and 0xff).toByte() }.toByteString()
        val revision = ledger.appendLocal(identity, testId(80), emptyList(), Operation.WRITE, ciphertext)

        assertEquals(SYNC_MAX_CIPHERTEXT_BYTES, assertNotNullRevision(ledger, revision.revisionId).ciphertext.size)
        expectSyncError(SyncError.LIMIT_EXCEEDED) {
            ledger.appendLocal(
                identity,
                testId(81),
                emptyList(),
                Operation.WRITE,
                ByteArray(SYNC_MAX_CIPHERTEXT_BYTES + 1).toByteString(),
            )
        }
        assertEquals(1, ledger.revisionCount())
    }
}

private fun bytes(value: String): ByteString = value.encodeUtf8()

private fun testId(value: Int): ByteString = ByteArray(16).also { id ->
    id[12] = (value ushr 24).toByte()
    id[13] = (value ushr 16).toByte()
    id[14] = (value ushr 8).toByte()
    id[15] = value.toByte()
}.toByteString()

private fun revision(
    identity: SyncIdentity,
    recordId: ByteString,
    revisionId: ByteString,
    parents: List<ByteString>,
    ciphertext: String,
): Revision = Revision.sign(
    vaultId = TEST_VAULT,
    recordId = recordId,
    revisionId = revisionId,
    parents = parents,
    operation = Operation.WRITE,
    ciphertext = ciphertext.encodeUtf8(),
    identity = identity,
)

private fun trustFor(vararg identities: SyncPublicIdentity): TrustSource {
    val byId = identities.associateBy { it.deviceId }
    return TrustSource { deviceId -> byId[deviceId] }
}

private fun assertNotNullRevision(ledger: SyncLedger, revisionId: ByteString): Revision =
    ledger.get(revisionId) ?: throw AssertionError("expected revision $revisionId")

/** Fails one insert after the configured number of committed inserts, then permits recovery. */
private class FailingInsertLedgerStore(private val delegate: LedgerStore) : LedgerStore {
    override val vaultId: ByteString get() = delegate.vaultId
    var allowSuccessfulInsertsBeforeFailure: Int? = null

    override fun <T> transaction(block: (LedgerTransaction) -> T): T = delegate.transaction { inner ->
        block(
            object : LedgerTransaction {
                override fun index(): List<RevisionMetadata> = inner.index()

                override fun get(revisionId: ByteString): Revision? = inner.get(revisionId)

                override fun insert(revision: Revision) {
                    val remaining = allowSuccessfulInsertsBeforeFailure
                    if (remaining != null) {
                        if (remaining == 0) {
                            allowSuccessfulInsertsBeforeFailure = null
                            throw SyncException(SyncError.STORAGE)
                        }
                        allowSuccessfulInsertsBeforeFailure = remaining - 1
                    }
                    inner.insert(revision)
                }
            },
        )
    }

    override fun close() = delegate.close()
}
