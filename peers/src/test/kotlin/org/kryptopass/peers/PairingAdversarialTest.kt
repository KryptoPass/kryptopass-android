package org.kryptopass.peers

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode

class PairingAdversarialTest {
    @Test
    fun remoteConfirmationCannotReplaceLocalApprovalAndTrustWaitsForBothReadinessMessages() {
        val clientIdentity = DeviceIdentity.generate()
        val responderIdentity = DeviceIdentity.generate()
        val invitation = freshInvitation()
        val sessionId = freshSessionId()
        val link = PeerMemoryLink.pair()
        val clientTrust = MemoryTrustRepository(clientIdentity)
        val localDecision = CompletableFuture<LocalDecision>()
        val approvalCalled = CountDownLatch(1)
        val capturedLocalSas = AtomicReference<List<org.kryptopass.core.protocol.SasEmoji>?>()
        val holdResponderComplete = CountDownLatch(1)
        val responder = PairingTestResponder(
            identity = responderIdentity,
            invitation = invitation,
            sessionId = sessionId,
            transport = link.right,
            holdBeforeComplete = holdResponderComplete,
        )
        val executor = Executors.newFixedThreadPool(2)
        try {
            executor.execute(responder)
            val clientFuture = startPair(
                executor,
                clientIdentity,
                invitation,
                sessionId,
                link.left,
                clientTrust,
                LocalApproval { sas ->
                    capturedLocalSas.set(sas)
                    approvalCalled.countDown()
                    localDecision
                },
            )

            assertTrue(approvalCalled.await(WAIT_SECONDS, TimeUnit.SECONDS))
            assertTrue(responder.remoteConfirmationSent.await(WAIT_SECONDS, TimeUnit.SECONDS))
            assertEquals(7, capturedLocalSas.get()?.size)
            assertFalse(clientFuture.isDone)
            assertTrue(clientTrust.allPeers().isEmpty())

            localDecision.complete(LocalDecision.ACCEPT)
            assertTrue(responder.clientConfirmationSeen.await(WAIT_SECONDS, TimeUnit.SECONDS))
            assertTrue(responder.firstCompleteSeen.await(WAIT_SECONDS, TimeUnit.SECONDS))
            assertFalse(clientFuture.isDone)
            assertTrue(clientTrust.allPeers().isEmpty())

            holdResponderComplete.countDown()
            val session = clientFuture.get(WAIT_SECONDS, TimeUnit.SECONDS)
            val peerResult = responder.finished.get(WAIT_SECONDS, TimeUnit.SECONDS)
            assertTrue(peerResult.completed)
            assertEquals(capturedLocalSas.get(), session.sas)
            assertEquals(peerResult.sas, session.sas)
            assertEquals(listOf(responderIdentity.publicIdentity()), clientTrust.allPeers())
            session.close()
        } finally {
            holdResponderComplete.countDown()
            link.left.close()
            invitation.close()
            clientIdentity.close()
            responderIdentity.close()
            executor.shutdownNow()
        }
    }

    @Test
    fun localRejectAndLocalCancellationDoNotPersistTrust() {
        run {
            val fixture = PairingFixture()
            val rejection = CompletableFuture<LocalDecision>()
            try {
                fixture.start(
                    approval = LocalApproval { rejection },
                )
                assertTrue(fixture.responder.remoteConfirmationSent.await(WAIT_SECONDS, TimeUnit.SECONDS))
                rejection.complete(LocalDecision.REJECT)
                expectCode(fixture.clientFuture, PairingErrorCode.REJECTED)
                assertTrue(fixture.clientTrust.allPeers().isEmpty())
                assertTrue(fixture.responder.clientConfirmationSeen.await(WAIT_SECONDS, TimeUnit.SECONDS))
            } finally {
                fixture.close()
            }
        }

        run {
            val fixture = PairingFixture()
            val approval = CompletableFuture<LocalDecision>()
            val approvalCalled = CountDownLatch(1)
            try {
                fixture.start(
                    approval = LocalApproval {
                        approvalCalled.countDown()
                        approval
                    },
                )
                assertTrue(approvalCalled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                fixture.responder.remoteConfirmationSent.await(WAIT_SECONDS, TimeUnit.SECONDS)
                fixture.cancellation.cancel()
                expectCode(fixture.clientFuture, PairingErrorCode.CANCELLED)
                assertTrue(fixture.clientTrust.allPeers().isEmpty())
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun authenticatedRemoteCancelCannotCreateTrust() {
        val fixture = PairingFixture(remoteAbortBeforeConfirmation = true)
        val approval = CompletableFuture<LocalDecision>()
        val approvalCalled = CountDownLatch(1)
        try {
            fixture.start(
                approval = LocalApproval {
                    approvalCalled.countDown()
                    approval
                },
            )
            assertTrue(approvalCalled.await(WAIT_SECONDS, TimeUnit.SECONDS))
            expectCode(fixture.clientFuture, PairingErrorCode.CANCELLED)
            assertFalse(approval.isDone)
            assertTrue(fixture.clientTrust.allPeers().isEmpty())
        } finally {
            fixture.close()
        }
    }

    @Test
    fun noiseTamperingProofFailureAndSigningKeySubstitutionAreRejected() {
        val cases = listOf(
            PeerFault.CORRUPT_NOISE_MESSAGE_2 to PairingErrorCode.CRYPTO,
            PeerFault.CORRUPT_IDENTITY_CIPHERTEXT to PairingErrorCode.CRYPTO,
            PeerFault.INVALID_IDENTITY_PROOF to PairingErrorCode.CRYPTO,
            PeerFault.SUBSTITUTE_NOISE_SIGNING_KEY to PairingErrorCode.IDENTITY_MISMATCH,
        )
        cases.forEach { (fault, expected) ->
            val fixture = PairingFixture(fault = fault)
            try {
                fixture.start(approval = LocalApproval { CompletableFuture.completedFuture(LocalDecision.ACCEPT) })
                expectCode(fixture.clientFuture, expected)
                assertTrue(fixture.clientTrust.allPeers().isEmpty())
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun expiredInvitationIsRejectedBeforeSendingAnyFrame() {
        val clientIdentity = DeviceIdentity.generate()
        val expired = PairingInvitation.create(
            inviteId = ByteArray(16) { (it + 1).toByte() },
            singleUseToken = ByteArray(32) { (it + 33).toByte() },
            expiresAtUnixMs = (System.currentTimeMillis() - 1_000).toULong(),
        )
        val sessionId = freshSessionId()
        val link = PeerMemoryLink.pair()
        val observed = SendCountingTransport(link.left)
        try {
            val thrown: PairingException = try {
                PairingClient(clientIdentity).pair(
                    invitation = expired,
                    sessionId = sessionId,
                    transport = observed,
                    trust = MemoryTrustRepository(clientIdentity),
                    approval = LocalApproval { CompletableFuture.completedFuture(LocalDecision.ACCEPT) },
                    cancellation = PairingCancellation(),
                    timeoutMillis = 500,
                )
                fail("expired invitation was accepted")
                throw AssertionError("JUnit fail unexpectedly returned")
            } catch (error: PairingException) {
                error
            }
            assertEquals(PairingErrorCode.EXPIRED, thrown.code)
            assertEquals(0, observed.sendCount.get())
        } finally {
            link.left.close()
            expired.close()
            clientIdentity.close()
        }
    }

    @Test
    fun failedTrustCommitNeverReturnsSuccessOrLeavesAPin() {
        val fixture = PairingFixture(failCommit = true)
        try {
            fixture.start(approval = LocalApproval { CompletableFuture.completedFuture(LocalDecision.ACCEPT) })
            expectCode(fixture.clientFuture, PairingErrorCode.TRUST_FAILURE)
            assertEquals(1, fixture.clientTrust.commitCount())
            assertTrue(fixture.clientTrust.allPeers().isEmpty())
            assertTrue(fixture.responder.finished.get(WAIT_SECONDS, TimeUnit.SECONDS).completed)
        } finally {
            fixture.close()
        }
    }

    @Test
    fun reconnectRequiresExactExistingPinAndNeverRepairsOrReplacesIt() {
        val client = DeviceIdentity.generate()
        val pinned = DeviceIdentity.generate()
        val substituted = DeviceIdentity.generate()
        val trust = MemoryTrustRepository(client).also { it.seed(pinned.publicIdentity()) }
        val originalPin = pinned.publicIdentity()
        val sessionId = freshSessionId()
        val link = PeerMemoryLink.pair()
        val responder = PairingTestResponder(
            identity = substituted,
            invitation = null,
            sessionId = sessionId,
            transport = link.right,
            mode = PairingMode.RECONNECT,
        )
        val executor = Executors.newFixedThreadPool(2)
        try {
            executor.execute(responder)
            val future = executor.submit {
                PairingClient(client).reconnect(
                    expectedPeer = originalPin,
                    sessionId = sessionId,
                    transport = link.left,
                    trust = trust,
                    cancellation = PairingCancellation(),
                    timeoutMillis = CLIENT_TIMEOUT_MS,
                )
            }
            expectCode(future, PairingErrorCode.IDENTITY_MISMATCH)
            assertEquals(listOf(originalPin), trust.allPeers())
            assertEquals(0, trust.commitCount())
        } finally {
            link.left.close()
            client.close()
            pinned.close()
            substituted.close()
            executor.shutdownNow()
        }

        val unknownClient = DeviceIdentity.generate()
        val unknownPeer = DeviceIdentity.generate()
        val unknownTrust = MemoryTrustRepository(unknownClient)
        val unknownLink = PeerMemoryLink.pair()
        val unknownObserved = SendCountingTransport(unknownLink.left)
        try {
            val error: PairingException = try {
                PairingClient(unknownClient).reconnect(
                    expectedPeer = unknownPeer.publicIdentity(),
                    sessionId = freshSessionId(),
                    transport = unknownObserved,
                    trust = unknownTrust,
                    cancellation = PairingCancellation(),
                    timeoutMillis = CLIENT_TIMEOUT_MS,
                )
                fail("unknown peer pin was repaired")
                throw AssertionError("JUnit fail unexpectedly returned")
            } catch (failure: PairingException) {
                failure
            }
            assertEquals(PairingErrorCode.IDENTITY_MISMATCH, error.code)
            assertEquals(0, unknownObserved.sendCount.get())
            assertTrue(unknownTrust.allPeers().isEmpty())
            assertEquals(0, unknownTrust.commitCount())
        } finally {
            unknownLink.left.close()
            unknownClient.close()
            unknownPeer.close()
        }
    }

    @Test
    fun confirmationCiphertextFromAnEarlierSessionCannotBeReplayedWithSameIdentities() {
        val client = DeviceIdentity.generate()
        val responderIdentity = DeviceIdentity.generate()
        val captured = Capture<ByteArray>()
        val first = PairingFixture(
            clientIdentity = client,
            responderIdentity = responderIdentity,
            confirmationCapture = captured,
        )
        try {
            first.start(approval = LocalApproval { CompletableFuture.completedFuture(LocalDecision.ACCEPT) })
            first.clientFuture.get(WAIT_SECONDS, TimeUnit.SECONDS).close()
            first.responder.finished.get(WAIT_SECONDS, TimeUnit.SECONDS)
            assertNotNull(captured.value)
        } finally {
            first.close(closeIdentities = false)
        }

        val second = PairingFixture(
            clientIdentity = client,
            responderIdentity = responderIdentity,
            confirmationReplay = checkNotNull(captured.value),
        )
        try {
            second.start(approval = LocalApproval { CompletableFuture.completedFuture(LocalDecision.ACCEPT) })
            expectCode(second.clientFuture, PairingErrorCode.CRYPTO)
            assertTrue(second.clientTrust.allPeers().isEmpty())
            assertTrue(second.clientTrust.allPeers().none { it == responderIdentity.publicIdentity() })
        } finally {
            second.close(closeIdentities = false)
            client.close()
            responderIdentity.close()
        }
    }

    private inner class PairingFixture(
        private val fault: PeerFault = PeerFault.NONE,
        private val remoteAbortBeforeConfirmation: Boolean = false,
        private val failCommit: Boolean = false,
        private val clientIdentity: DeviceIdentity = DeviceIdentity.generate(),
        private val responderIdentity: DeviceIdentity = DeviceIdentity.generate(),
        private val confirmationCapture: Capture<ByteArray>? = null,
        private val confirmationReplay: ByteArray? = null,
    ) : AutoCloseable {
        val invitation = freshInvitation()
        val sessionId = freshSessionId()
        val link = PeerMemoryLink.pair()
        val clientTrust = MemoryTrustRepository(clientIdentity, failCommit)
        val cancellation = PairingCancellation()
        val responder = PairingTestResponder(
            identity = responderIdentity,
            invitation = invitation,
            sessionId = sessionId,
            transport = link.right,
            fault = fault,
            remoteAbortBeforeConfirmation = remoteAbortBeforeConfirmation,
            confirmationCapture = confirmationCapture,
            confirmationReplay = confirmationReplay,
        )
        private val executor = Executors.newFixedThreadPool(2)
        lateinit var clientFuture: Future<EstablishedSession>
            private set

        fun start(approval: LocalApproval) {
            executor.execute(responder)
            clientFuture = startPair(
                executor,
                clientIdentity,
                invitation,
                sessionId,
                link.left,
                clientTrust,
                approval,
                cancellation,
            )
        }

        override fun close() = close(closeIdentities = true)

        fun close(closeIdentities: Boolean) {
            link.left.close()
            invitation.close()
            if (closeIdentities) {
                clientIdentity.close()
                responderIdentity.close()
            }
            executor.shutdownNow()
        }
    }

    private class SendCountingTransport(private val delegate: PairingTransport) : PairingTransport {
        val sendCount = AtomicInteger()

        override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
            sendCount.incrementAndGet()
            delegate.send(channel, frame, timeoutMillis)
        }

        override fun receive(timeoutMillis: Long): TransportFrame? = delegate.receive(timeoutMillis)

        override fun cancel() = delegate.cancel()

        override fun close() = delegate.close()
    }

    private fun startPair(
        executor: java.util.concurrent.ExecutorService,
        clientIdentity: DeviceIdentity,
        invitation: PairingInvitation,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        approval: LocalApproval,
        cancellation: PairingCancellation = PairingCancellation(),
    ): Future<EstablishedSession> = executor.submit<EstablishedSession> {
        PairingClient(clientIdentity).pair(
            invitation = invitation,
            sessionId = sessionId,
            transport = transport,
            trust = trust,
            approval = approval,
            cancellation = cancellation,
            timeoutMillis = CLIENT_TIMEOUT_MS,
        )
    }

    private fun expectCode(future: Future<*>, expected: PairingErrorCode) {
        val execution = try {
            future.get(WAIT_SECONDS, TimeUnit.SECONDS)
            fail("operation unexpectedly succeeded; expected $expected")
            return
        } catch (error: ExecutionException) {
            error
        }
        val cause = execution.cause
        assertTrue("expected PairingException, got ${cause?.javaClass?.simpleName}", cause is PairingException)
        assertEquals(expected, (cause as PairingException).code)
    }

    companion object {
        private const val WAIT_SECONDS = 12L
        private const val CLIENT_TIMEOUT_MS = 10_000L
        private val sessionCounter = AtomicInteger(1)

        private fun freshSessionId(): ByteArray {
            val counter = sessionCounter.getAndIncrement()
            return ByteArray(16) { (counter + it + 1).toByte() }
        }

        private fun freshInvitation(): PairingInvitation {
            val counter = sessionCounter.getAndIncrement()
            return PairingInvitation.create(
                inviteId = ByteArray(16) { (counter + it + 1).toByte() },
                singleUseToken = ByteArray(32) { (counter + it + 65).toByte() },
                expiresAtUnixMs = (System.currentTimeMillis() + 60_000).toULong(),
            )
        }
    }
}
