package org.kryptopass.sync

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerTransactionSafetyTest {
    @Test
    fun memoryStoreRejectsNestedEscapedAndCrossThreadTransactionHandles() {
        val signer = signerFromFixture(loadSyncFixture("sync_revision_v1.json")).identity
        val store = MemoryLedgerStore(ByteArray(16) { 0x2a }.toByteString())
        val trust = TrustSource { id -> if (id == signer.publicIdentity.deviceId) signer.publicIdentity else null }
        val first = revision(signer, store.vaultId, id(1), id(2), "first")
        val late = revision(signer, store.vaultId, id(3), id(4), "late")

        expectSyncError(SyncError.STORAGE) {
            store.transaction {
                store.transaction { nested -> nested.index() }
            }
        }
        assertEquals(0, SyncLedger(store, trust).revisionCount())

        var escaped: LedgerTransaction? = null
        store.transaction { transaction ->
            escaped = transaction
            transaction.insert(first)
        }
        expectSyncError(SyncError.STORAGE) { checkNotNull(escaped).index() }
        expectSyncError(SyncError.STORAGE) { checkNotNull(escaped).insert(late) }
        assertEquals(1, SyncLedger(store, trust).revisionCount())

        val callbackEntered = CountDownLatch(1)
        val callbackRelease = CountDownLatch(1)
        var activeTransaction: LedgerTransaction? = null
        val task = FutureTask {
            store.transaction { transaction ->
                activeTransaction = transaction
                callbackEntered.countDown()
                checkTrue(callbackRelease.await(10, TimeUnit.SECONDS))
                transaction.index()
            }
        }
        Thread(task, "memory-ledger-owner-test").apply { isDaemon = true }.start()
        assertTrue(callbackEntered.await(10, TimeUnit.SECONDS))
        try {
            expectSyncError(SyncError.STORAGE) { checkNotNull(activeTransaction).index() }
        } finally {
            callbackRelease.countDown()
        }
        task.get(10, TimeUnit.SECONDS)
        assertEquals(1, SyncLedger(store, trust).revisionCount())
    }

    private fun revision(
        identity: SyncIdentity,
        vault: ByteString,
        record: ByteString,
        revision: ByteString,
        content: String,
    ): Revision = Revision.sign(
        vaultId = vault,
        recordId = record,
        revisionId = revision,
        parents = emptyList(),
        operation = Operation.WRITE,
        ciphertext = content.encodeUtf8(),
        identity = identity,
    )

    private fun id(value: Int): ByteString = ByteArray(16).also { it[15] = value.toByte() }.toByteString()

    private fun checkTrue(value: Boolean) {
        if (!value) throw AssertionError("transaction owner callback timed out")
    }

    private fun expectSyncError(expected: SyncError, block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected SyncException($expected)")
        } catch (failure: SyncException) {
            assertEquals(expected, failure.code)
        }
    }
}
