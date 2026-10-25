package org.kryptopass.android.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.squareup.wire.Message
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.sync.storage.AndroidSyncLedgerStore
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.DecodedMessage
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.sync.Operation
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.SyncSession
import org.kryptopass.sync.TrustSource

/** Reconnect tests use synthetic identities and private SQLite namespaces, never the user vault. */
@RunWith(AndroidJUnit4::class)
class SyncSessionStorageTest {
    @Test
    fun droppedFragmentsAreDiscardedThenRetryAndOfflineConflictTombstonePersist() =
        withSandbox { context, leftNamespace, rightNamespace, worker ->
            val alice = LabIdentity.generate()
            val bob = LabIdentity.generate()
            val aliceSync = PairingSyncIdentity(alice)
            val bobSync = PairingSyncIdentity(bob)
            val trust = trustFor(aliceSync, bobSync)
            val vaultId = randomId()
            val recordId = randomId()
            var leftStore: AndroidSyncLedgerStore? = null
            var rightStore: AndroidSyncLedgerStore? = null
            var activePair: SessionPair? = null
            try {
                leftStore = worker.call { AndroidSyncLedgerStore.create(context, leftNamespace, vaultId) }
                rightStore = worker.call { AndroidSyncLedgerStore.create(context, rightNamespace, vaultId) }
                var leftLedger = worker.call { SyncLedger(checkNotNull(leftStore), trust) }
                var rightLedger = worker.call { SyncLedger(checkNotNull(rightStore), trust) }

                val syntheticCiphertext = ByteArray(192 * 1024) { index ->
                    ((index * 37 + 11) and 0xff).toByte()
                }
                val root = try {
                    worker.call {
                        leftLedger.appendLocal(
                            aliceSync,
                            recordId,
                            emptyList(),
                            Operation.WRITE,
                            syntheticCiphertext.toByteString(),
                        )
                    }
                } finally {
                    syntheticCiphertext.fill(0)
                }

                activePair = newPair(aliceSync, bobSync, leftLedger, rightLedger)
                val dropped = runRound(activePair, worker, stopAfterChunks = 2)
                assertEquals(2, dropped.chunkFrames)
                assertFalse(dropped.complete)
                assertEquals(SyncSession.State.RUNNING, dropped.leftState)
                assertEquals(SyncSession.State.RUNNING, dropped.rightState)
                assertEquals(1, worker.call { leftLedger.revisionCount() })
                assertEquals(
                    "partial chunks are not a committed revision",
                    0,
                    worker.call { rightLedger.revisionCount() },
                )

                closePair(activePair, worker)
                activePair = null
                worker.call { checkNotNull(leftStore).close() }
                leftStore = null
                worker.call { checkNotNull(rightStore).close() }
                rightStore = null

                // Reopen the same two isolated files after discarding both old engines/codecs.
                leftStore = worker.call {
                    AndroidSyncLedgerStore.openExisting(context, leftNamespace, vaultId)
                }
                rightStore = worker.call {
                    AndroidSyncLedgerStore.openExisting(context, rightNamespace, vaultId)
                }
                leftLedger = worker.call { SyncLedger(checkNotNull(leftStore), trust) }
                rightLedger = worker.call { SyncLedger(checkNotNull(rightStore), trust) }
                assertEquals(1, worker.call { leftLedger.revisionCount() })
                assertEquals(0, worker.call { rightLedger.revisionCount() })

                activePair = newPair(aliceSync, bobSync, leftLedger, rightLedger)
                val retry = runRound(activePair, worker)
                assertTrue(retry.complete)
                assertTrue(retry.chunkFrames >= 3)
                assertEquals(1, retry.leftProgress.receivedRevisionCount + retry.rightProgress.receivedRevisionCount)
                assertEquals(1, retry.leftProgress.acknowledgedRevisionCount + retry.rightProgress.acknowledgedRevisionCount)
                assertEquals(1, worker.call { leftLedger.revisionCount() })
                assertEquals(1, worker.call { rightLedger.revisionCount() })
                val replicatedRoot = worker.call { rightLedger.get(root.revisionId) }
                assertEquals(root.revisionId, replicatedRoot?.revisionId)
                assertEquals(root.contentHash, replicatedRoot?.contentHash)
                closePair(activePair, worker)
                activePair = null

                // A fresh round against equal manifests is a no-op and cannot duplicate a revision.
                activePair = newPair(aliceSync, bobSync, leftLedger, rightLedger)
                val idempotentRetry = runRound(activePair, worker)
                assertTrue(idempotentRetry.complete)
                assertEquals(0, idempotentRetry.chunkFrames)
                assertEquals(0, idempotentRetry.leftProgress.sentBatchCount)
                assertEquals(0, idempotentRetry.rightProgress.sentBatchCount)
                assertEquals(1, worker.call { leftLedger.revisionCount() })
                assertEquals(1, worker.call { rightLedger.revisionCount() })
                closePair(activePair, worker)
                activePair = null

                // Both devices edit their common root while offline; neither branch is discarded.
                val leftEdit = worker.call {
                    leftLedger.appendLocal(
                        aliceSync,
                        recordId,
                        listOf(root.revisionId),
                        Operation.WRITE,
                        ByteArray(64 * 1024) { 0x31 }.toByteString(),
                    )
                }
                val rightEdit = worker.call {
                    rightLedger.appendLocal(
                        bobSync,
                        recordId,
                        listOf(root.revisionId),
                        Operation.WRITE,
                        ByteArray(64 * 1024) { 0x62 }.toByteString(),
                    )
                }
                activePair = newPair(aliceSync, bobSync, leftLedger, rightLedger)
                val conflictSync = runRound(activePair, worker)
                assertTrue(conflictSync.complete)
                assertEquals(
                    4,
                    conflictSync.leftProgress.receivedRevisionCount +
                        conflictSync.rightProgress.receivedRevisionCount,
                )
                val conflictHeads = setOf(leftEdit.revisionId, rightEdit.revisionId)
                assertEquals(3, worker.call { leftLedger.revisionCount() })
                assertEquals(3, worker.call { rightLedger.revisionCount() })
                assertEquals(conflictHeads, worker.call { leftLedger.heads(recordId).map { it.revisionId }.toSet() })
                assertEquals(conflictHeads, worker.call { rightLedger.heads(recordId).map { it.revisionId }.toSet() })
                closePair(activePair, worker)
                activePair = null

                // A tombstone is an immutable child of both conflicting heads and syncs as history.
                val tombstone = worker.call {
                    leftLedger.appendLocal(
                        aliceSync,
                        recordId,
                        conflictHeads.toList(),
                        Operation.DELETE,
                        ByteString.EMPTY,
                    )
                }
                activePair = newPair(aliceSync, bobSync, leftLedger, rightLedger)
                val tombstoneSync = runRound(activePair, worker)
                assertTrue(tombstoneSync.complete)
                assertEquals(
                    4,
                    tombstoneSync.leftProgress.receivedRevisionCount +
                        tombstoneSync.rightProgress.receivedRevisionCount,
                )
                closePair(activePair, worker)
                activePair = null

                assertEquals(4, worker.call { leftLedger.revisionCount() })
                assertEquals(4, worker.call { rightLedger.revisionCount() })
                for (ledger in listOf(leftLedger, rightLedger)) {
                    assertEquals(listOf(tombstone.revisionId), worker.call { ledger.heads(recordId).map { it.revisionId } })
                    assertEquals(Operation.DELETE, worker.call { ledger.get(tombstone.revisionId)?.operation })
                }

                worker.call { checkNotNull(leftStore).close() }
                leftStore = null
                worker.call { checkNotNull(rightStore).close() }
                rightStore = null
                leftStore = worker.call {
                    AndroidSyncLedgerStore.openExisting(context, leftNamespace, vaultId)
                }
                rightStore = worker.call {
                    AndroidSyncLedgerStore.openExisting(context, rightNamespace, vaultId)
                }
                leftLedger = worker.call { SyncLedger(checkNotNull(leftStore), trust) }
                rightLedger = worker.call { SyncLedger(checkNotNull(rightStore), trust) }
                for (ledger in listOf(leftLedger, rightLedger)) {
                    assertEquals(4, worker.call { ledger.revisionCount() })
                    assertEquals(listOf(tombstone.revisionId), worker.call { ledger.heads(recordId).map { it.revisionId } })
                    assertEquals(Operation.DELETE, worker.call { ledger.get(tombstone.revisionId)?.operation })
                }
            } finally {
                activePair?.let { closePair(it, worker) }
                leftStore?.let { store -> worker.call { store.close() } }
                rightStore?.let { store -> worker.call { store.close() } }
                alice.close()
                bob.close()
            }
        }

    private fun newPair(
        leftIdentity: PairingSyncIdentity,
        rightIdentity: PairingSyncIdentity,
        leftLedger: SyncLedger,
        rightLedger: SyncLedger,
    ): SessionPair {
        val sessionId = freshSessionId()
        val trust = trustFor(leftIdentity, rightIdentity)
        val leftEngine = SyncSession(
            SyncSession.Binding(
                ledger = leftLedger,
                trust = trust,
                localDeviceId = leftIdentity.publicIdentity.deviceId,
                authenticatedPeerDeviceId = rightIdentity.publicIdentity.deviceId,
                expectedPeerIdentity = rightIdentity.publicIdentity,
                expectedOpenPgpFingerprint = OPENPGP_FINGERPRINT,
            ),
        )
        val rightEngine = SyncSession(
            SyncSession.Binding(
                ledger = rightLedger,
                trust = trust,
                localDeviceId = rightIdentity.publicIdentity.deviceId,
                authenticatedPeerDeviceId = leftIdentity.publicIdentity.deviceId,
                expectedPeerIdentity = leftIdentity.publicIdentity,
                expectedOpenPgpFingerprint = OPENPGP_FINGERPRINT,
            ),
        )
        return SessionPair(
            leftIdentity = leftIdentity,
            rightIdentity = rightIdentity,
            left = Endpoint(leftEngine, SessionCodec(sessionId)),
            right = Endpoint(rightEngine, SessionCodec(sessionId)),
        )
    }

    /** Simulates the already authenticated bilateral SessionHello before Sync v1 starts. */
    private fun startAfterSessionHello(pair: SessionPair, worker: DbWorker) {
        val leftHello = SessionHello(
            session_version = 1,
            device_id = pair.leftIdentity.publicIdentity.deviceId,
            sync_version = SYNC_VERSION,
        )
        val rightHello = SessionHello(
            session_version = 1,
            device_id = pair.rightIdentity.publicIdentity.deviceId,
            sync_version = SYNC_VERSION,
        )
        val decodedRightHello = route(pair.left, pair.right, MessageType.MESSAGE_TYPE_SESSION_HELLO, leftHello)
        val decodedLeftHello = route(pair.right, pair.left, MessageType.MESSAGE_TYPE_SESSION_HELLO, rightHello)
        val rightSessionHello = decodedRightHello.payload as SessionHello
        val leftSessionHello = decodedLeftHello.payload as SessionHello
        assertEquals(pair.leftIdentity.publicIdentity.deviceId, rightSessionHello.device_id)
        assertEquals(pair.rightIdentity.publicIdentity.deviceId, leftSessionHello.device_id)
        assertEquals(SYNC_VERSION, leftSessionHello.sync_version)
        assertEquals(SYNC_VERSION, rightSessionHello.sync_version)
        assertEquals(
            SyncSession.State.RUNNING,
            worker.call { pair.left.engine.start(SYNC_VERSION, leftSessionHello.sync_version) },
        )
        assertEquals(
            SyncSession.State.RUNNING,
            worker.call { pair.right.engine.start(SYNC_VERSION, rightSessionHello.sync_version) },
        )
    }

    private fun runRound(
        pair: SessionPair,
        worker: DbWorker,
        stopAfterChunks: Int? = null,
    ): RoundResult {
        startAfterSessionHello(pair, worker)
        var chunkFrames = 0
        for (step in 0 until MAX_ROUND_FRAMES) {
            if (pair.left.engine.state == SyncSession.State.COMPLETE &&
                pair.right.engine.state == SyncSession.State.COMPLETE
            ) {
                return roundResult(pair, chunkFrames)
            }

            var advanced = false
            val leftOutput = worker.call { pair.left.engine.poll() }
            if (leftOutput != null) {
                route(pair.left, pair.right, leftOutput.type, leftOutput.payload).also {
                    worker.call { pair.right.engine.onMessage(it.messageType, it.payload) }
                }
                advanced = true
                if (leftOutput.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK && ++chunkFrames == stopAfterChunks) {
                    return roundResult(pair, chunkFrames)
                }
            }

            val rightOutput = worker.call { pair.right.engine.poll() }
            if (rightOutput != null) {
                route(pair.right, pair.left, rightOutput.type, rightOutput.payload).also {
                    worker.call { pair.left.engine.onMessage(it.messageType, it.payload) }
                }
                advanced = true
                if (rightOutput.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK && ++chunkFrames == stopAfterChunks) {
                    return roundResult(pair, chunkFrames)
                }
            }

            assertTrue("Sync round must continue producing frames until both ledgers converge", advanced)
            assertFalse(pair.left.engine.state == SyncSession.State.FAILED)
            assertFalse(pair.right.engine.state == SyncSession.State.FAILED)
        }
        throw AssertionError("bounded Sync round did not complete")
    }

    private fun roundResult(pair: SessionPair, chunkFrames: Int): RoundResult =
        RoundResult(
            complete = pair.left.engine.state == SyncSession.State.COMPLETE &&
                pair.right.engine.state == SyncSession.State.COMPLETE,
            leftState = pair.left.engine.state,
            rightState = pair.right.engine.state,
            chunkFrames = chunkFrames,
            leftProgress = pair.left.engine.progress(),
            rightProgress = pair.right.engine.progress(),
        )

    private fun route(
        from: Endpoint,
        to: Endpoint,
        type: MessageType,
        payload: Message<*, *>,
    ): DecodedMessage {
        val frame = from.codec.encode(type, payload)
        return try {
            to.codec.decode(frame, SessionCodec.channelForType(type)).also {
                assertEquals(type, it.messageType)
                assertEquals(SessionCodec.channelForType(type), it.channel)
            }
        } finally {
            frame.fill(0)
        }
    }

    private fun closePair(pair: SessionPair, worker: DbWorker) {
        worker.call { pair.left.engine.close() }
        worker.call { pair.right.engine.close() }
    }

    private fun withSandbox(block: (Context, String, String, DbWorker) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val root = "ss_${UUID.randomUUID().toString().replace("-", "")}" // room for child namespaces
        val leftNamespace = "${root}_left"
        val rightNamespace = "${root}_right"
        val worker = DbWorker()
        try {
            block(context, leftNamespace, rightNamespace, worker)
        } finally {
            val stopped = worker.shutdownAndAwait()
            if (stopped) {
                val directory = File(context.noBackupFilesDir, LEDGER_DIRECTORY)
                val prefix = "kryptopass-sync-ledger-v1-$root"
                directory.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
            }
        }
    }

    private fun trustFor(vararg identities: SyncIdentity): TrustSource {
        val trusted = identities.associate { it.publicIdentity.deviceId to it.publicIdentity }
        return TrustSource { deviceId -> trusted[deviceId] }
    }

    private fun randomId(): ByteString = ByteArray(16).also(java.security.SecureRandom()::nextBytes).toByteString()

    private fun freshSessionId(): ByteArray {
        while (true) {
            val id = ByteArray(16).also(java.security.SecureRandom()::nextBytes)
            if (id.any { it != 0.toByte() }) return id
            id.fill(0)
        }
    }

    private class Endpoint(val engine: SyncSession, val codec: SessionCodec)

    private data class SessionPair(
        val leftIdentity: PairingSyncIdentity,
        val rightIdentity: PairingSyncIdentity,
        val left: Endpoint,
        val right: Endpoint,
    )

    private data class RoundResult(
        val complete: Boolean,
        val leftState: SyncSession.State,
        val rightState: SyncSession.State,
        val chunkFrames: Int,
        val leftProgress: SyncSession.Progress,
        val rightProgress: SyncSession.Progress,
    )

    private class DbWorker : AutoCloseable {
        private val executor = Executors.newSingleThreadExecutor { task ->
            Thread(task, "sync-session-storage-instrumentation").apply { isDaemon = true }
        }

        fun <T> call(block: () -> T): T {
            val future = executor.submit(Callable(block))
            return try {
                future.get(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (failure: TimeoutException) {
                future.cancel(true)
                throw AssertionError("Sync storage worker timed out", failure)
            } catch (failure: InterruptedException) {
                future.cancel(true)
                Thread.currentThread().interrupt()
                throw AssertionError("Sync storage worker was interrupted", failure)
            } catch (failure: ExecutionException) {
                when (val cause = failure.cause ?: failure) {
                    is RuntimeException -> throw cause
                    is Error -> throw cause
                    else -> throw AssertionError("Sync storage worker failed", cause)
                }
            }
        }

        override fun close() {
            shutdownAndAwait()
        }

        fun shutdownAndAwait(): Boolean {
            executor.shutdown()
            if (executor.awaitTermination(WORKER_SHUTDOWN_SECONDS, TimeUnit.SECONDS)) return true
            executor.shutdownNow()
            return executor.awaitTermination(WORKER_SHUTDOWN_SECONDS, TimeUnit.SECONDS)
        }
    }

    private companion object {
        val OPENPGP_FINGERPRINT: ByteString = ByteArray(20) { 0x42 }.toByteString()
        const val SYNC_VERSION = 1
        const val MAX_ROUND_FRAMES = 20_000
        const val WORKER_TIMEOUT_SECONDS = 30L
        const val WORKER_SHUTDOWN_SECONDS = 5L
        const val LEDGER_DIRECTORY = "kryptopass-sync-ledgers-v1"
    }
}
