package org.kryptopass.android.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.sync.storage.AndroidSyncLedgerStore
import org.kryptopass.android.vault.SyntheticSyncFixture
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.UnlockedOpenPgpKey
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.sync.Operation
import org.kryptopass.sync.ReconcileOutcome
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.TrustSource
import org.kryptopass.sync.reconcile

/** Two isolated SQLite nodes exercise signed Sync reconciliation with real PGPainless ciphertext. */
@RunWith(AndroidJUnit4::class)
class SyncTwoNodeIntegrationTest {
    private val activeWorkers = Collections.synchronizedSet(mutableSetOf<Thread>())

    @Test
    fun twoOfflineNodesConvergeResolveTombstoneRetryAndReopenWithPgpCiphertext() =
        withTwoNodeSandbox { context, leftNamespace, rightNamespace ->
            val alice = LabIdentity.generate()
            val bob = LabIdentity.generate()
            val aliceSync = PairingSyncIdentity(alice)
            val bobSync = PairingSyncIdentity(bob)
            val trust = trustFor(aliceSync, bobSync)
            val vaultId = randomId()
            val recordId = randomId()
            val pgp = OpenPgpEngine()
            val fixture = SyntheticSyncFixture.load(context)
            val protectedKey = fixture.secretKey
            val fingerprint = fixture.fingerprint
            val passphrase = fixture.passphrase
            val wipe = mutableListOf<ByteArray>()
            var unlockedKey: UnlockedOpenPgpKey? = null
            var leftStore: AndroidSyncLedgerStore? = null
            var rightStore: AndroidSyncLedgerStore? = null
            try {
                assertEquals(fixture.size, protectedKey.size)
                assertEquals(fingerprint, pgp.inspectPrivateKey(protectedKey).fingerprint)
                val publicCertificate = pgp.derivePublicCertificate(protectedKey).also(wipe::add)
                unlockedKey = pgp.unlockPrivateKey(protectedKey, passphrase, fingerprint)

                val rootPlaintext = "synthetic encrypted root".toByteArray(Charsets.UTF_8)
                val alicePlaintext = "synthetic concurrent edit from node alpha".toByteArray(Charsets.UTF_8)
                val bobPlaintext = "synthetic concurrent edit from node beta".toByteArray(Charsets.UTF_8)
                val mergePlaintext = "synthetic explicit conflict resolution".toByteArray(Charsets.UTF_8)
                val offlinePlaintext = "synthetic edit made while delete was offline".toByteArray(Charsets.UTF_8)
                listOf(rootPlaintext, alicePlaintext, bobPlaintext, mergePlaintext, offlinePlaintext).forEach(wipe::add)
                val rootCiphertext = pgp.encrypt(
                    rootPlaintext,
                    publicCertificate,
                    fingerprint,
                ).also(wipe::add)
                val aliceCiphertext = pgp.encrypt(
                    alicePlaintext,
                    publicCertificate,
                    fingerprint,
                ).also(wipe::add)
                val bobCiphertext = pgp.encrypt(
                    bobPlaintext,
                    publicCertificate,
                    fingerprint,
                ).also(wipe::add)
                val mergeCiphertext = pgp.encrypt(
                    mergePlaintext,
                    publicCertificate,
                    fingerprint,
                ).also(wipe::add)
                val offlineCiphertext = pgp.encrypt(
                    offlinePlaintext,
                    publicCertificate,
                    fingerprint,
                ).also(wipe::add)

                leftStore = onWorker { AndroidSyncLedgerStore.create(context, leftNamespace, vaultId) }
                rightStore = onWorker { AndroidSyncLedgerStore.create(context, rightNamespace, vaultId) }
                var leftLedger = onWorker { SyncLedger(checkNotNull(leftStore), trust) }
                var rightLedger = onWorker { SyncLedger(checkNotNull(rightStore), trust) }

                val root = onWorker {
                    leftLedger.appendLocal(
                        aliceSync,
                        recordId,
                        emptyList(),
                        Operation.WRITE,
                        rootCiphertext.toByteString(),
                    )
                }
                val rootTransfer = onWorker { reconcile(leftLedger, rightLedger) }
                assertEquals(1, rootTransfer.revisionsSent)
                assertEquals(1, rootTransfer.acknowledged)
                assertEquals(1, onWorker { rightLedger.revisionCount() })

                // Both nodes append against the same root while disconnected.
                val aliceEdit = onWorker {
                    leftLedger.appendLocal(
                        aliceSync,
                        recordId,
                        listOf(root.revisionId),
                        Operation.WRITE,
                        aliceCiphertext.toByteString(),
                    )
                }
                val bobEdit = onWorker {
                    rightLedger.appendLocal(
                        bobSync,
                        recordId,
                        listOf(root.revisionId),
                        Operation.WRITE,
                        bobCiphertext.toByteString(),
                    )
                }

                val confirmedTransfer = onWorker { reconcile(leftLedger, rightLedger) }
                assertEquals(1, confirmedTransfer.revisionsSent)
                assertEquals(1, confirmedTransfer.acknowledged)
                // A retry after that committed transfer is idempotent and sends nothing twice.
                assertEquals(ReconcileOutcome(), onWorker { reconcile(leftLedger, rightLedger) })
                assertEquals(1, onWorker { reconcile(rightLedger, leftLedger) }.acknowledged)

                val conflictHeads = setOf(aliceEdit.revisionId, bobEdit.revisionId)
                assertEquals(conflictHeads, onWorker { leftLedger.heads(recordId).map { it.revisionId }.toSet() })
                assertEquals(conflictHeads, onWorker { rightLedger.heads(recordId).map { it.revisionId }.toSet() })
                assertTrue(onWorker {
                    leftLedger.heads(recordId).all { head ->
                        checkNotNull(leftLedger.get(head.revisionId)).operation == Operation.WRITE
                    }
                })
                expectSyncError(SyncError.HEAD_CONFLICT) {
                    onWorker {
                        leftLedger.appendLocal(
                            aliceSync,
                            recordId,
                            listOf(root.revisionId),
                            Operation.WRITE,
                            aliceCiphertext.toByteString(),
                        )
                    }
                }

                val merged = onWorker {
                    leftLedger.appendLocal(
                        aliceSync,
                        recordId,
                        conflictHeads.toList(),
                        Operation.WRITE,
                        mergeCiphertext.toByteString(),
                    )
                }
                assertEquals(1, onWorker { reconcile(leftLedger, rightLedger) }.acknowledged)
                assertEquals(listOf(merged.revisionId), onWorker { leftLedger.heads(recordId).map { it.revisionId } })
                assertEquals(listOf(merged.revisionId), onWorker { rightLedger.heads(recordId).map { it.revisionId } })

                // A delete and a write made offline remain visible as a conflict until explicitly resolved.
                val tombstone = onWorker {
                    leftLedger.appendLocal(
                        aliceSync,
                        recordId,
                        listOf(merged.revisionId),
                        Operation.DELETE,
                        ByteString.EMPTY,
                    )
                }
                val offlineEdit = onWorker {
                    rightLedger.appendLocal(
                        bobSync,
                        recordId,
                        listOf(merged.revisionId),
                        Operation.WRITE,
                        offlineCiphertext.toByteString(),
                    )
                }
                assertEquals(1, onWorker { reconcile(leftLedger, rightLedger) }.acknowledged)
                assertEquals(1, onWorker { reconcile(rightLedger, leftLedger) }.acknowledged)
                val deleteConflict = setOf(tombstone.revisionId, offlineEdit.revisionId)
                assertEquals(deleteConflict, onWorker { leftLedger.heads(recordId).map { it.revisionId }.toSet() })
                assertEquals(deleteConflict, onWorker { rightLedger.heads(recordId).map { it.revisionId }.toSet() })
                assertEquals(
                    setOf(Operation.DELETE, Operation.WRITE),
                    onWorker {
                        rightLedger.heads(recordId).map { head ->
                            checkNotNull(rightLedger.get(head.revisionId)).operation
                        }.toSet()
                    },
                )

                val resolvedDelete = onWorker {
                    rightLedger.appendLocal(
                        bobSync,
                        recordId,
                        deleteConflict.toList(),
                        Operation.DELETE,
                        ByteString.EMPTY,
                    )
                }
                assertEquals(1, onWorker { reconcile(rightLedger, leftLedger) }.acknowledged)

                // Replaying signed ancestors and the losing write cannot make them current again.
                val staleHistory = listOf(root, aliceEdit, bobEdit, merged, tombstone, offlineEdit)
                for (ledger in listOf(leftLedger, rightLedger)) {
                    val replay = onWorker { ledger.insertBatch(staleHistory) }
                    assertEquals(0, replay.inserted)
                    assertEquals(staleHistory.size, replay.duplicates)
                    assertEquals(
                        listOf(resolvedDelete.revisionId),
                        onWorker { ledger.heads(recordId).map { it.revisionId } },
                    )
                    assertEquals(
                        Operation.DELETE,
                        checkNotNull(onWorker { ledger.get(resolvedDelete.revisionId) }).operation,
                    )
                }

                assertPgpPayload(
                    rootPlaintext,
                    checkNotNull(onWorker { rightLedger.get(root.revisionId) }).ciphertext.toByteArray(),
                    pgp,
                    checkNotNull(unlockedKey),
                )
                assertPgpPayload(
                    alicePlaintext,
                    checkNotNull(onWorker { rightLedger.get(aliceEdit.revisionId) }).ciphertext.toByteArray(),
                    pgp,
                    checkNotNull(unlockedKey),
                )
                assertPgpPayload(
                    bobPlaintext,
                    checkNotNull(onWorker { leftLedger.get(bobEdit.revisionId) }).ciphertext.toByteArray(),
                    pgp,
                    checkNotNull(unlockedKey),
                )
                assertPgpPayload(
                    mergePlaintext,
                    checkNotNull(onWorker { rightLedger.get(merged.revisionId) }).ciphertext.toByteArray(),
                    pgp,
                    checkNotNull(unlockedKey),
                )
                assertPgpPayload(
                    offlinePlaintext,
                    checkNotNull(onWorker { leftLedger.get(offlineEdit.revisionId) }).ciphertext.toByteArray(),
                    pgp,
                    checkNotNull(unlockedKey),
                )

                onWorker { checkNotNull(leftStore).close() }
                leftStore = null
                onWorker { checkNotNull(rightStore).close() }
                rightStore = null

                leftStore = onWorker { AndroidSyncLedgerStore.openExisting(context, leftNamespace, vaultId) }
                rightStore = onWorker { AndroidSyncLedgerStore.openExisting(context, rightNamespace, vaultId) }
                leftLedger = onWorker { SyncLedger(checkNotNull(leftStore), trust) }
                rightLedger = onWorker { SyncLedger(checkNotNull(rightStore), trust) }
                for (ledger in listOf(leftLedger, rightLedger)) {
                    assertEquals(7, onWorker { ledger.revisionCount() })
                    assertEquals(
                        listOf(resolvedDelete.revisionId),
                        onWorker { ledger.heads(recordId).map { it.revisionId } },
                    )
                    assertEquals(
                        Operation.DELETE,
                        checkNotNull(onWorker { ledger.get(resolvedDelete.revisionId) }).operation,
                    )
                    assertEquals(0, onWorker { ledger.insertBatch(staleHistory) }.inserted)
                }
                assertEquals(ReconcileOutcome(), onWorker { reconcile(leftLedger, rightLedger) })
                assertEquals(ReconcileOutcome(), onWorker { reconcile(rightLedger, leftLedger) })
                assertEquals(
                    listOf(resolvedDelete.revisionId),
                    onWorker { leftLedger.heads(recordId).map { it.revisionId } },
                )
                assertEquals(
                    listOf(resolvedDelete.revisionId),
                    onWorker { rightLedger.heads(recordId).map { it.revisionId } },
                )
            } finally {
                unlockedKey?.close()
                leftStore?.let { store -> onWorker { store.close() } }
                rightStore?.let { store -> onWorker { store.close() } }
                alice.close()
                bob.close()
                fixture.clear()
                wipe.forEach { it.fill(0) }
            }
        }

    private fun assertPgpPayload(
        expected: ByteArray,
        ciphertext: ByteArray,
        engine: OpenPgpEngine,
        key: UnlockedOpenPgpKey,
    ) {
        try {
            val recovered = engine.decrypt(ciphertext, key)
            try {
                assertTrue(
                    "opaque PGP ciphertext decrypts to its original synthetic payload",
                    MessageDigest.isEqual(expected, recovered),
                )
            } finally {
                recovered.fill(0)
            }
        } finally {
            ciphertext.fill(0)
        }
    }

    private fun withTwoNodeSandbox(block: (Context, String, String) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val namespace = "sync_${UUID.randomUUID().toString().replace("-", "")}"
        val leftNamespace = "${namespace}_left"
        val rightNamespace = "${namespace}_right"
        try {
            block(context, leftNamespace, rightNamespace)
        } finally {
            // If the test was interrupted, leave its isolated files in place rather than risk
            // deleting SQLite files while a worker or open store is still active.
            val wasInterrupted = Thread.interrupted()
            try {
                val workersStopped = awaitActiveWorkers()
                if (workersStopped && !Thread.currentThread().isInterrupted) {
                    val directory = File(context.noBackupFilesDir, "kryptopass-sync-ledgers-v1")
                    for (nodeNamespace in listOf(leftNamespace, rightNamespace)) {
                        val prefix = "kryptopass-sync-ledger-v1-$nodeNamespace"
                        directory.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
                    }
                }
            } finally {
                if (wasInterrupted || Thread.interrupted()) Thread.currentThread().interrupt()
            }
        }
    }

    private fun <T> onWorker(block: () -> T): T {
        val task = FutureTask(Callable(block))
        val worker = Thread({
            try {
                task.run()
            } finally {
                activeWorkers.remove(Thread.currentThread())
            }
        }, "sync-two-node-integration-test").apply { isDaemon = true }
        activeWorkers.add(worker)
        try {
            worker.start()
        } catch (failure: Throwable) {
            activeWorkers.remove(worker)
            throw failure
        }
        return try {
            task.get(30, TimeUnit.SECONDS)
        } catch (failure: TimeoutException) {
            task.cancel(true)
            worker.interrupt()
            val stopped = awaitWorkerTermination(worker, WORKER_TERMINATION_WAIT_MILLIS)
            throw AssertionError(
                if (stopped) "sync integration worker timed out"
                else "sync integration worker remained active; isolated SQLite files will be preserved",
                failure,
            )
        } catch (failure: InterruptedException) {
            task.cancel(true)
            worker.interrupt()
            val stopped = awaitWorkerTermination(worker, WORKER_TERMINATION_WAIT_MILLIS)
            Thread.currentThread().interrupt()
            if (!stopped) {
                throw AssertionError(
                    "sync integration worker remained active after interruption; isolated SQLite files will be preserved",
                    failure,
                )
            }
            throw failure
        } catch (failure: ExecutionException) {
            when (val cause = failure.cause ?: failure) {
                is RuntimeException -> throw cause
                is Error -> throw cause
                else -> throw AssertionError("sync integration worker failed", cause)
            }
        }
    }

    private fun awaitActiveWorkers(): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(WORKER_TERMINATION_WAIT_MILLIS)
        val workers = synchronized(activeWorkers) { activeWorkers.toList() }
        var allStopped = true
        for (worker in workers) {
            if (!awaitWorkerTerminationUntil(worker, deadline)) allStopped = false
        }
        return allStopped && synchronized(activeWorkers) { activeWorkers.none { it.isAlive } }
    }

    private fun awaitWorkerTermination(worker: Thread, timeoutMillis: Long): Boolean =
        awaitWorkerTerminationUntil(
            worker,
            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis),
        )

    private fun awaitWorkerTerminationUntil(worker: Thread, deadlineNanos: Long): Boolean {
        var interrupted = false
        try {
            while (worker.isAlive) {
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) return false
                val millis = TimeUnit.NANOSECONDS.toMillis(remainingNanos)
                val nanos = (remainingNanos - TimeUnit.MILLISECONDS.toNanos(millis)).toInt()
                try {
                    worker.join(millis, nanos)
                } catch (_: InterruptedException) {
                    interrupted = true
                }
            }
            return true
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun randomId(): ByteString = UUID.randomUUID().let { uuid ->
        ByteArray(16).also { bytes ->
            for (index in 0 until 8) {
                bytes[index] = (uuid.mostSignificantBits ushr (56 - index * 8)).toByte()
                bytes[index + 8] = (uuid.leastSignificantBits ushr (56 - index * 8)).toByte()
            }
        }.toByteString()
    }

    private fun trustFor(vararg identities: SyncIdentity): TrustSource {
        val trusted = identities.associate { it.publicIdentity.deviceId to it.publicIdentity }
        return TrustSource { deviceId -> trusted[deviceId] }
    }

    private fun expectSyncError(expected: SyncError, block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected SyncException($expected)")
        } catch (failure: SyncException) {
            assertEquals(expected, failure.code)
        }
    }

    private companion object {
        const val WORKER_TERMINATION_WAIT_MILLIS = 5_000L
    }
}
