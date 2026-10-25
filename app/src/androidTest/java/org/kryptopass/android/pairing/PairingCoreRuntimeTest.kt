package org.kryptopass.android.pairing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.stonygrey.torann.NoiseProtocol
import com.stonygrey.torann.Transport
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.PairingCrypto
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode
import org.kryptopass.core.protocol.PairingRole
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.pairinglab.EstablishedSession
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.pairinglab.LabPublicIdentity
import org.kryptopass.pairinglab.LabTransportFrame
import org.kryptopass.pairinglab.LocalApproval
import org.kryptopass.pairinglab.LocalDecision
import org.kryptopass.pairinglab.PairingLabCancellation
import org.kryptopass.pairinglab.PairingLabClient
import org.kryptopass.pairinglab.PairingLabException
import org.kryptopass.pairinglab.PairingLabErrorCode
import org.kryptopass.pairinglab.PairingLabTransport
import org.kryptopass.pairinglab.PairingLabTransportError
import org.kryptopass.pairinglab.PairingLabTransportException
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.NoiseHandshake
import org.kryptopass.protocol.v1.PairingComplete
import org.kryptopass.protocol.v1.PairingConfirmation
import org.kryptopass.protocol.v1.PairingHello
import org.kryptopass.protocol.v1.PairingIdentity
import org.kryptopass.protocol.v1.SessionClose
import org.kryptopass.protocol.v1.SessionPing
import org.kryptopass.protocol.v1.SessionPong

/** Runs the public pairing engine and Noise provider on ART with synthetic peer identities. */
@RunWith(AndroidJUnit4::class)
class PairingCoreRuntimeTest {
    @Test
    fun noiseXxPairingReopensPinsAndReconnectsWithoutSasOnAndroidRuntime() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val localProfile = newTrustProfile(context, "local")
        val peerProfile = newTrustProfile(context, "peer")
        val localIdentity = LabIdentity.generate()
        val peerIdentity = LabIdentity.generate()
        val localPublic = localIdentity.publicIdentity()
        val peerPublic = peerIdentity.publicIdentity()
        val localDeviceId = localPublic.deviceId()
        val peerDeviceId = peerPublic.deviceId()
        val localTrust = DebugTrustRepository(context, localProfile, localDeviceId)
        val peerTrust = DebugTrustRepository(context, peerProfile, peerDeviceId)
        var executor: ExecutorService? = null
        var pairLink: MemoryLink? = null
        var reconnectLink: MemoryLink? = null
        var pairSession: EstablishedSession? = null
        var reconnectSession: EstablishedSession? = null
        var invitation: PairingInvitation? = null
        var pairSessionId: ByteArray? = null
        var reconnectSessionId: ByteArray? = null
        val releasePairReadiness = CountDownLatch(1)

        try {
            localTrust.prepare()
            peerTrust.prepare()
            assertNull(localTrust.lookupTrustedPeer(peerDeviceId))
            assertNull(peerTrust.lookupTrustedPeer(localDeviceId))

            executor = Executors.newFixedThreadPool(2)
            pairLink = MemoryLink()
            invitation = freshInvitation()
            pairSessionId = freshSessionId()

            val localDecision = CompletableFuture<LocalDecision>()
            val peerDecision = CompletableFuture<LocalDecision>()
            val localSas = AtomicReference<List<SasEmoji>?>()
            val peerSas = AtomicReference<List<SasEmoji>?>()
            val localApprovalRequested = CountDownLatch(1)
            val peerApprovalRequested = CountDownLatch(1)
            val peerConfirmationSent = CountDownLatch(1)
            val localConfirmationSeen = CountDownLatch(1)
            val localReadinessSeen = CountDownLatch(1)
            val pairEstablished = CountDownLatch(1)
            val peerReady = CountDownLatch(1)
            val peer = NoisePeerSimulator(
                identity = peerIdentity,
                expectedRemoteIdentity = localIdentity,
                mode = PairingMode.PAIRING,
                invitation = invitation,
                sessionId = checkNotNull(pairSessionId),
                transport = checkNotNull(pairLink).right,
                trust = peerTrust,
                remoteDecision = peerDecision,
                approvalRequested = peerApprovalRequested,
                sasObserved = peerSas,
                confirmationSent = peerConfirmationSent,
                remoteConfirmationSeen = localConfirmationSeen,
                firstCompleteSeen = localReadinessSeen,
                releaseFinalComplete = releasePairReadiness,
                established = pairEstablished,
                ready = peerReady,
            )
            val peerPairFuture = executor.submit<PairingPeerResult> { peer.run() }
            val localPairFuture = executor.submit<EstablishedSession> {
                PairingLabClient(localIdentity).pair(
                    invitation = checkNotNull(invitation),
                    sessionId = checkNotNull(pairSessionId),
                    transport = checkNotNull(pairLink).left,
                    trust = localTrust,
                    approval = LocalApproval { sas ->
                        localSas.set(sas.toList())
                        localApprovalRequested.countDown()
                        localDecision
                    },
                    cancellation = PairingLabCancellation(),
                    timeoutMillis = CLIENT_TIMEOUT_MILLIS,
                )
            }

            assertTrue(
                "the local user simulator is asked to compare the SAS",
                localApprovalRequested.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue(
                "the peer user simulator is asked to compare the SAS",
                peerApprovalRequested.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertEquals("both independent endpoints derive the same SAS", localSas.get(), peerSas.get())
            assertEquals(7, localSas.get()?.size)
            assertFalse(localPairFuture.isDone)
            assertNull("the local trust store stays empty while both users decide", localTrust.lookupTrustedPeer(peerDeviceId))
            assertNull("the peer trust store stays empty while both users decide", peerTrust.lookupTrustedPeer(localDeviceId))

            // One real local confirmation is still insufficient while the peer user has not approved.
            localDecision.complete(LocalDecision.ACCEPT)
            assertFalse(localPairFuture.isDone)
            assertNull(localTrust.lookupTrustedPeer(peerDeviceId))
            assertNull(peerTrust.lookupTrustedPeer(localDeviceId))

            peerDecision.complete(LocalDecision.ACCEPT)
            assertTrue("the peer acceptance reaches the initiator", peerConfirmationSent.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertTrue(
                "the peer receives the initiator's independently approved confirmation",
                localConfirmationSeen.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertTrue(
                "the initiator reaches the final readiness exchange",
                localReadinessSeen.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertFalse("trust waits for the final authenticated readiness response", localPairFuture.isDone)
            assertNull(localTrust.lookupTrustedPeer(peerDeviceId))
            assertNull(peerTrust.lookupTrustedPeer(localDeviceId))

            releasePairReadiness.countDown()
            pairSession = localPairFuture.get(SESSION_WAIT_SECONDS, TimeUnit.SECONDS)
            assertTrue(
                "the peer persists its side of the completed pairing",
                pairEstablished.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertEquals(PairingMode.PAIRING, pairSession?.mode)
            assertEquals(localSas.get(), pairSession?.sas)
            assertEquals(listOf(peerPublic), localTrust.listAuthorizedPeers())
            assertEquals(listOf(localPublic), peerTrust.listAuthorizedPeers())

            // Fresh repository instances prove that the two profile-bound SQLite pins survive reopen.
            val reopenedLocalTrust = DebugTrustRepository(context, localProfile, localDeviceId).also {
                it.validateExistingProfile()
            }
            val reopenedPeerTrust = DebugTrustRepository(context, peerProfile, peerDeviceId).also {
                it.validateExistingProfile()
            }
            assertEquals(listOf(peerPublic), reopenedLocalTrust.listAuthorizedPeers())
            assertEquals(listOf(localPublic), reopenedPeerTrust.listAuthorizedPeers())

            val pingNonce = 0x4b50544cL
            exchangeAuthenticatedPing(
                session = checkNotNull(pairSession),
                nonce = pingNonce,
                peerFuture = peerPairFuture,
                peerReady = peerReady,
            )
            checkNotNull(pairSession).close()
            pairSession = null
            checkNotNull(invitation).close()
            invitation = null
            checkNotNull(pairLink).close()
            pairLink = null
            assertTrue("the peer observes authenticated session close", peerReady.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS))

            // Reconnect uses newly opened trust repositories, a fresh carrier and fresh Noise state.
            reconnectLink = MemoryLink()
            reconnectSessionId = freshSessionId()
            val reconnectPeerApprovalRequests = AtomicInteger()
            val reconnectEstablished = CountDownLatch(1)
            val reconnectPeerReady = CountDownLatch(1)
            val reconnectPeer = NoisePeerSimulator(
                identity = peerIdentity,
                expectedRemoteIdentity = localIdentity,
                mode = PairingMode.RECONNECT,
                invitation = null,
                sessionId = checkNotNull(reconnectSessionId),
                transport = checkNotNull(reconnectLink).right,
                trust = reopenedPeerTrust,
                remoteDecision = null,
                approvalRequested = CountDownLatch(0),
                sasObserved = AtomicReference<List<SasEmoji>?>(null),
                confirmationSent = CountDownLatch(0),
                remoteConfirmationSeen = CountDownLatch(0),
                firstCompleteSeen = CountDownLatch(0),
                releaseFinalComplete = CountDownLatch(0),
                established = reconnectEstablished,
                ready = reconnectPeerReady,
                approvalRequestCounter = reconnectPeerApprovalRequests,
            )
            val reconnectPeerFuture = executor.submit<PairingPeerResult> { reconnectPeer.run() }
            val reconnectFuture = executor.submit<EstablishedSession> {
                PairingLabClient(localIdentity).reconnect(
                    expectedPeer = peerPublic,
                    sessionId = checkNotNull(reconnectSessionId),
                    transport = checkNotNull(reconnectLink).left,
                    trust = reopenedLocalTrust,
                    cancellation = PairingLabCancellation(),
                    timeoutMillis = CLIENT_TIMEOUT_MILLIS,
                )
            }
            reconnectSession = reconnectFuture.get(SESSION_WAIT_SECONDS, TimeUnit.SECONDS)
            assertTrue("the peer completes its pinned reconnect", reconnectEstablished.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            assertEquals(PairingMode.RECONNECT, reconnectSession?.mode)
            assertNull("reconnect presents no SAS", reconnectSession?.sas)
            assertEquals("reconnect does not ask the peer user to approve again", 0, reconnectPeerApprovalRequests.get())
            assertEquals(listOf(peerPublic), reopenedLocalTrust.listAuthorizedPeers())
            assertEquals(listOf(localPublic), reopenedPeerTrust.listAuthorizedPeers())

            exchangeAuthenticatedPing(
                session = checkNotNull(reconnectSession),
                nonce = pingNonce + 1,
                peerFuture = reconnectPeerFuture,
                peerReady = reconnectPeerReady,
            )
            checkNotNull(reconnectSession).close()
            reconnectSession = null
            checkNotNull(reconnectLink).close()
            reconnectLink = null
            assertTrue(
                "the reconnected peer observes authenticated session close",
                reconnectPeerReady.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )

            // Forgetting one side's peer pin makes the engine reject before it emits a frame.
            reopenedLocalTrust.forgetAuthorizedPeer(peerDeviceId)
            assertNull(reopenedLocalTrust.lookupTrustedPeer(peerDeviceId))
            val forgottenLink = MemoryLink()
            val observedTransport = CountingTransport(forgottenLink.left)
            val forgottenSessionId = freshSessionId()
            try {
                val failure = try {
                    PairingLabClient(localIdentity).reconnect(
                        expectedPeer = peerPublic,
                        sessionId = forgottenSessionId,
                        transport = observedTransport,
                        trust = reopenedLocalTrust,
                        cancellation = PairingLabCancellation(),
                        timeoutMillis = CLIENT_TIMEOUT_MILLIS,
                    )
                    error("reconnect unexpectedly repaired a forgotten peer pin")
                } catch (error: PairingLabException) {
                    error
                }
                assertEquals(PairingLabErrorCode.IDENTITY_MISMATCH, failure.code)
                assertEquals("a forgotten-peer reconnect is rejected before network I/O", 0, observedTransport.sendCount.get())
                assertTrue(reopenedLocalTrust.listAuthorizedPeers().isEmpty())
                assertEquals(listOf(localPublic), reopenedPeerTrust.listAuthorizedPeers())
            } finally {
                forgottenSessionId.fill(0)
                forgottenLink.close()
            }
        } finally {
            releasePairReadiness.countDown()
            pairSession?.close()
            reconnectSession?.close()
            pairLink?.cancel()
            reconnectLink?.cancel()
            executor?.shutdownNow()
            executor?.awaitTermination(CLEANUP_WAIT_SECONDS, TimeUnit.SECONDS)
            invitation?.close()
            pairSessionId?.fill(0)
            reconnectSessionId?.fill(0)
            localDeviceId.fill(0)
            peerDeviceId.fill(0)
            localIdentity.close()
            peerIdentity.close()
            assertTrue(DebugTrustRepository.resetInstrumentedTest(context, localProfile))
            assertTrue(DebugTrustRepository.resetInstrumentedTest(context, peerProfile))
        }
    }

    private fun exchangeAuthenticatedPing(
        session: EstablishedSession,
        nonce: Long,
        peerFuture: Future<PairingPeerResult>,
        peerReady: CountDownLatch,
    ) {
        session.sendMessage(MessageType.MESSAGE_TYPE_SESSION_PING, SessionPing(nonce = nonce), IO_TIMEOUT_MILLIS)
        val response = session.receiveMessage(IO_TIMEOUT_MILLIS)
        assertNotNull("the peer returns an authenticated session pong", response)
        assertEquals(MessageType.MESSAGE_TYPE_SESSION_PONG, response?.messageType)
        assertEquals(nonce, (response?.payload as? SessionPong)?.nonce)
        session.sendMessage(MessageType.MESSAGE_TYPE_SESSION_CLOSE, SessionClose(reason = 2), IO_TIMEOUT_MILLIS)
        assertTrue("the peer consumes the authenticated close control", peerReady.await(SIGNAL_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue("the peer simulator completes its bounded session", peerFuture.get(SESSION_WAIT_SECONDS, TimeUnit.SECONDS).completed)
    }

    private fun newTrustProfile(context: android.content.Context, name: String): ProfileId {
        val suffix = "$name-${UUID.randomUUID().toString().replace("-", "")}"
        val parsed = ProfileId.parse(DebugPairingIdentityStore.TEST_PROFILE_PREFIX + suffix)
        val profile = when (parsed) {
            is SecurityResult.Success -> parsed.value
            is SecurityResult.Failure -> error("generated isolated trust profile id is invalid")
        }
        assertTrue("test profile cleanup is restricted to its unique id", DebugTrustRepository.resetInstrumentedTest(context, profile))
        return profile
    }

    private fun freshInvitation(): PairingInvitation {
        val inviteId = ByteArray(16).also(java.security.SecureRandom()::nextBytes)
        val token = ByteArray(32).also(java.security.SecureRandom()::nextBytes)
        return try {
            PairingInvitation.create(
                inviteId = inviteId,
                singleUseToken = token,
                expiresAtUnixMs = (System.currentTimeMillis() + 60_000).toULong(),
            )
        } finally {
            inviteId.fill(0)
            token.fill(0)
        }
    }

    private fun freshSessionId(): ByteArray = ByteArray(16).also(java.security.SecureRandom()::nextBytes)

    private class NoisePeerSimulator(
        private val identity: LabIdentity,
        private val expectedRemoteIdentity: LabIdentity,
        private val mode: PairingMode,
        private val invitation: PairingInvitation?,
        private val sessionId: ByteArray,
        private val transport: PairingLabTransport,
        private val trust: DebugTrustRepository,
        private val remoteDecision: CompletableFuture<LocalDecision>?,
        private val approvalRequested: CountDownLatch,
        private val sasObserved: AtomicReference<List<SasEmoji>?>,
        private val confirmationSent: CountDownLatch,
        private val remoteConfirmationSeen: CountDownLatch,
        private val firstCompleteSeen: CountDownLatch,
        private val releaseFinalComplete: CountDownLatch,
        private val established: CountDownLatch,
        private val ready: CountDownLatch,
        private val approvalRequestCounter: AtomicInteger = AtomicInteger(),
    ) {
        private val expectedRemote = expectedRemoteIdentity.publicIdentity()
        private val codec = SessionCodec(sessionId)
        private var peerDeviceId = ByteArray(0)

        fun run(): PairingPeerResult {
            var staticSeed: ByteArray? = null
            var prologue: org.kryptopass.core.protocol.SensitiveBytes? = null
            var prologueBytes: ByteArray? = null
            var staticKey: com.stonygrey.torann.KeyPair? = null
            var handshake: com.stonygrey.torann.HandshakeState? = null
            var noise: Transport? = null
            var noiseHash: ByteArray? = null
            var context: org.kryptopass.core.protocol.CanonicalContext? = null
            var sas: List<SasEmoji>? = null
            try {
                peerDeviceId = expectedRemote.deviceId()
                require(trust.lookupTrustedPeer(peerDeviceId) == expectedRemote || mode == PairingMode.PAIRING)

                val hello = receiveClear()
                val helloPayload = hello.payload as? PairingHello ?: error("expected pairing hello")
                val expectedHelloId = if (mode == PairingMode.PAIRING) invitation?.inviteId() else sessionId
                require(expectedHelloId != null && helloPayload.invite_id.toByteArray().contentEquals(expectedHelloId))

                staticSeed = decodeRecordSeed(identity)
                val protocol = NoiseProtocol.parse(NOISE_SUITE)
                staticKey = protocol.createKeyPair(checkNotNull(staticSeed))
                prologue = PairingCrypto.buildPrologue(mode, sessionId, invitation)
                prologueBytes = prologue.copyForProtocolUse()
                handshake = protocol.createHandshake(
                    initiator = false,
                    localStatic = checkNotNull(staticKey),
                    prologue = checkNotNull(prologueBytes),
                )

                val first = receiveClear().payload as? NoiseHandshake ?: error("expected Noise message one")
                require(first.step == 1)
                val firstBytes = first.handshake_message.toByteArray()
                try {
                    require(handshake.readMessage(firstBytes).payload.isEmpty())
                } finally {
                    firstBytes.fill(0)
                }

                val localSigning = identity.publicIdentity().signingPublicKey()
                val secondWrite = try {
                    handshake.writeMessage(localSigning)
                } finally {
                    localSigning.fill(0)
                }
                try {
                    sendClear(
                        MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE,
                        NoiseHandshake(step = 2, handshake_message = ByteString.of(*secondWrite.message)),
                    )
                } finally {
                    secondWrite.message.fill(0)
                }

                val third = receiveClear().payload as? NoiseHandshake ?: error("expected Noise message three")
                require(third.step == 3)
                val thirdBytes = third.handshake_message.toByteArray()
                val finalRead = try {
                    handshake.readMessage(thirdBytes)
                } finally {
                    thirdBytes.fill(0)
                }
                val remoteEd = finalRead.payload
                val expectedEd = expectedRemote.signingPublicKey()
                val noiseStatic = handshake.remoteStaticPublicKey ?: error("Noise initiator static key missing")
                val expectedStatic = expectedRemote.staticPublicKey()
                noiseHash = finalRead.handshakeHash?.copyOf() ?: error("Noise transcript hash missing")
                noise = finalRead.transport ?: error("Noise transport missing")
                try {
                    require(remoteEd.contentEquals(expectedEd))
                    require(noiseStatic.contentEquals(expectedStatic))
                } finally {
                    remoteEd.fill(0)
                    expectedEd.fill(0)
                    noiseStatic.fill(0)
                    expectedStatic.fill(0)
                    finalRead.handshakeHash?.fill(0)
                }

                val remotePublic = expectedRemote.staticPublicKey()
                val localPublic = identity.publicIdentity()
                val remoteSigningPublic = expectedRemote.signingPublicKey()
                val localSigningPublic = localPublic.signingPublicKey()
                val localStaticPublic = localPublic.staticPublicKey()
                context = try {
                    PairingCrypto.canonicalContext(
                        mode = mode,
                        sessionId = sessionId,
                        invitation = invitation,
                        finalNoiseHash = checkNotNull(noiseHash),
                        staticInitiator = remotePublic,
                        staticResponder = localStaticPublic,
                        signingInitiator = remoteSigningPublic,
                        signingResponder = localSigningPublic,
                    )
                } finally {
                    remotePublic.fill(0)
                    remoteSigningPublic.fill(0)
                    localSigningPublic.fill(0)
                    localStaticPublic.fill(0)
                }

                val identityPayload = receiveEncrypted(checkNotNull(noise)).payload as? PairingIdentity
                    ?: error("expected authenticated initiator identity")
                val receivedId = identityPayload.device_id.toByteArray()
                val receivedSigning = identityPayload.signing_public_key.toByteArray()
                val receivedHash = identityPayload.transcript_hash.toByteArray()
                val receivedProof = identityPayload.proof.toByteArray()
                val expectedId = expectedRemote.deviceId()
                val expectedSigning = expectedRemote.signingPublicKey()
                val initiatorProofMessage = checkNotNull(context).proofMessage(PairingRole.INITIATOR)
                val expectedProof = try {
                    expectedRemoteIdentity.sign(initiatorProofMessage)
                } finally {
                    initiatorProofMessage.fill(0)
                }
                try {
                    require(receivedId.contentEquals(expectedId))
                    require(receivedSigning.contentEquals(expectedSigning))
                    require(receivedHash.contentEquals(checkNotNull(noiseHash)))
                    require(receivedProof.contentEquals(expectedProof))
                } finally {
                    receivedId.fill(0)
                    receivedSigning.fill(0)
                    receivedHash.fill(0)
                    receivedProof.fill(0)
                    expectedId.fill(0)
                    expectedSigning.fill(0)
                    expectedProof.fill(0)
                }

                val localId = localPublic.deviceId()
                val signingPublic = localPublic.signingPublicKey()
                val transcript = checkNotNull(noiseHash).copyOf()
                val proofMessage = checkNotNull(context).proofMessage(PairingRole.RESPONDER)
                val proof = try {
                    identity.sign(proofMessage)
                } finally {
                    proofMessage.fill(0)
                }
                try {
                    sendEncrypted(
                        checkNotNull(noise),
                        MessageType.MESSAGE_TYPE_PAIRING_IDENTITY,
                        PairingIdentity(
                            device_id = ByteString.of(*localId),
                            signing_public_key = ByteString.of(*signingPublic),
                            transcript_hash = ByteString.of(*transcript),
                            proof = ByteString.of(*proof),
                        ),
                    )
                } finally {
                    localId.fill(0)
                    signingPublic.fill(0)
                    transcript.fill(0)
                    proof.fill(0)
                }

                if (mode == PairingMode.PAIRING) {
                    sas = PairingCrypto.deriveSas(checkNotNull(context))
                    sasObserved.set(sas.toList())
                    approvalRequestCounter.incrementAndGet()
                    approvalRequested.countDown()
                    val decision = checkNotNull(remoteDecision).get(IO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                    val accepted = decision == LocalDecision.ACCEPT
                    sendEncrypted(
                        checkNotNull(noise),
                        MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION,
                        PairingConfirmation(ByteString.of(*checkNotNull(noiseHash)), accepted),
                    )
                    confirmationSent.countDown()
                    if (!accepted) return PairingPeerResult(sas, false)

                    val localConfirmation = receiveEncrypted(checkNotNull(noise))
                    require(localConfirmation.messageType == MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION)
                    val localConfirmationPayload = localConfirmation.payload as? PairingConfirmation
                        ?: error("expected initiator confirmation")
                    require(localConfirmationPayload.accepted)
                    require(localConfirmationPayload.transcript_hash.toByteArray().contentEquals(noiseHash))
                    remoteConfirmationSeen.countDown()
                }

                val localComplete = receiveEncrypted(checkNotNull(noise))
                require(localComplete.messageType == MessageType.MESSAGE_TYPE_PAIRING_COMPLETE)
                val localCompletePayload = localComplete.payload as? PairingComplete
                    ?: error("expected initiator readiness")
                require(localCompletePayload.transcript_hash.toByteArray().contentEquals(noiseHash))
                firstCompleteSeen.countDown()
                check(releaseFinalComplete.await(IO_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                sendEncrypted(
                    checkNotNull(noise),
                    MessageType.MESSAGE_TYPE_PAIRING_COMPLETE,
                    PairingComplete(ByteString.of(*checkNotNull(noiseHash))),
                )
                if (mode == PairingMode.PAIRING) trust.commitTrustedPeer(expectedRemote)
                established.countDown()

                val ping = receiveEncrypted(checkNotNull(noise))
                require(ping.messageType == MessageType.MESSAGE_TYPE_SESSION_PING)
                val pingPayload = ping.payload as? SessionPing ?: error("expected authenticated session ping")
                require(pingPayload.nonce != 0L)
                sendEncrypted(
                    checkNotNull(noise),
                    MessageType.MESSAGE_TYPE_SESSION_PONG,
                    SessionPong(nonce = pingPayload.nonce),
                )
                val close = receiveEncrypted(checkNotNull(noise))
                require(close.messageType == MessageType.MESSAGE_TYPE_SESSION_CLOSE)
                val closePayload = close.payload as? SessionClose ?: error("expected authenticated session close")
                require(closePayload.reason == 2)
                ready.countDown()
                return PairingPeerResult(sas, true)
            } finally {
                try {
                    noise?.close()
                } catch (_: Exception) {
                    // Keep the primary test result if cleanup is also interrupted.
                }
                try {
                    handshake?.close()
                } catch (_: Exception) {
                    // Keep the primary test result if cleanup is also interrupted.
                }
                try {
                    staticKey?.close()
                } catch (_: Exception) {
                    // Keep the primary test result if cleanup is also interrupted.
                }
                prologueBytes?.fill(0)
                staticSeed?.fill(0)
                noiseHash?.fill(0)
                context?.encode()?.fill(0)
                prologue?.close()
                peerDeviceId.fill(0)
            }
        }

        private fun receiveClear(): org.kryptopass.core.protocol.DecodedMessage {
            val frame = transport.receive(IO_TIMEOUT_MILLIS) ?: throw AssertionError("clear-frame wait timed out")
            return try {
                val bytes = frame.data
                try {
                    codec.decode(bytes, frame.channel)
                } finally {
                    bytes.fill(0)
                }
            } finally {
                frame.close()
            }
        }

        private fun sendClear(type: MessageType, payload: com.squareup.wire.Message<*, *>) {
            val frame = codec.encode(type, payload)
            try {
                transport.send(Channel.CONTROL, frame, IO_TIMEOUT_MILLIS)
            } finally {
                frame.fill(0)
            }
        }

        private fun receiveEncrypted(noise: Transport): org.kryptopass.core.protocol.DecodedMessage {
            val frame = transport.receive(IO_TIMEOUT_MILLIS) ?: throw AssertionError("encrypted-frame wait timed out")
            return try {
                require(frame.channel == Channel.CONTROL)
                val ciphertext = frame.data
                try {
                    val plaintext = noise.readMessage(ciphertext)
                    try {
                        codec.decode(plaintext, Channel.CONTROL)
                    } finally {
                        plaintext.fill(0)
                    }
                } finally {
                    ciphertext.fill(0)
                }
            } finally {
                frame.close()
            }
        }

        private fun sendEncrypted(noise: Transport, type: MessageType, payload: com.squareup.wire.Message<*, *>) {
            val plaintext = codec.encode(type, payload)
            val ciphertext = try {
                noise.writeMessage(plaintext)
            } finally {
                plaintext.fill(0)
            }
            try {
                transport.send(Channel.CONTROL, ciphertext, IO_TIMEOUT_MILLIS)
            } finally {
                ciphertext.fill(0)
            }
        }
    }

    private class CountingTransport(private val delegate: PairingLabTransport) : PairingLabTransport {
        val sendCount = AtomicInteger()

        override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
            sendCount.incrementAndGet()
            delegate.send(channel, frame, timeoutMillis)
        }

        override fun receive(timeoutMillis: Long): LabTransportFrame? = delegate.receive(timeoutMillis)

        override fun cancel() = delegate.cancel()

        override fun close() = delegate.close()
    }

    private data class PairingPeerResult(val sas: List<SasEmoji>?, val completed: Boolean)

    /** Test-only bounded in-memory carrier; it carries protocol frames and no product/UI behavior. */
    private class MemoryLink(private val capacity: Int = 16) : AutoCloseable {
        private enum class State { OPEN, CLOSED, CANCELLED }

        private sealed interface Item {
            data class Frame(val channel: Channel, val bytes: ByteArray) : Item
            data object Wake : Item
        }

        private val leftToRight = ArrayBlockingQueue<Item>(capacity)
        private val rightToLeft = ArrayBlockingQueue<Item>(capacity)
        @Volatile
        private var state = State.OPEN

        val left: PairingLabTransport = Endpoint(fromLeft = true)
        val right: PairingLabTransport = Endpoint(fromLeft = false)

        private inner class Endpoint(private val fromLeft: Boolean) : PairingLabTransport {
            override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
                if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
                    throw PairingLabTransportException(PairingLabTransportError.FRAME_TOO_LARGE)
                }
                if (state != State.OPEN) throw terminalError()
                val bytes = frame.copyOf()
                val item = Item.Frame(channel, bytes)
                var queued = false
                try {
                    val accepted = outgoing(fromLeft).offer(item, timeoutMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
                    queued = accepted
                    if (!accepted || state != State.OPEN) {
                        if (accepted && outgoing(fromLeft).remove(item)) queued = false
                        throw if (state == State.OPEN) {
                            PairingLabTransportException(PairingLabTransportError.TIMEOUT)
                        } else {
                            terminalError()
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    if (outgoing(fromLeft).remove(item)) queued = false
                    throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                } finally {
                    if (!queued) bytes.fill(0)
                }
            }

            override fun receive(timeoutMillis: Long): LabTransportFrame? {
                val incoming = incoming(fromLeft)
                if (state != State.OPEN && incoming.isEmpty()) throw terminalError()
                val item = try {
                    incoming.poll(timeoutMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                } ?: run {
                    if (state != State.OPEN) throw terminalError()
                    return null
                }
                if (item === Item.Wake) throw terminalError()
                item as Item.Frame
                return try {
                    if (state == State.CANCELLED) throw terminalError()
                    LabTransportFrame(item.channel, item.bytes)
                } finally {
                    item.bytes.fill(0)
                }
            }

            override fun cancel() = cancelBoth()

            override fun close() = closeBoth()
        }

        override fun close() = closeBoth()

        fun cancel() = cancelBoth()

        private fun closeBoth() = terminate(State.CLOSED)

        private fun cancelBoth() = terminate(State.CANCELLED)

        private fun terminate(next: State) {
            if (state != State.OPEN) return
            state = next
            listOf(leftToRight, rightToLeft).forEach { queue ->
                while (true) {
                    val item = queue.poll() ?: break
                    if (item is Item.Frame) item.bytes.fill(0)
                }
                queue.offer(Item.Wake)
            }
        }

        private fun outgoing(fromLeft: Boolean): ArrayBlockingQueue<Item> = if (fromLeft) leftToRight else rightToLeft

        private fun incoming(fromLeft: Boolean): ArrayBlockingQueue<Item> = if (fromLeft) rightToLeft else leftToRight

        private fun terminalError() = PairingLabTransportException(
            if (state == State.CANCELLED) PairingLabTransportError.CANCELLED else PairingLabTransportError.CLOSED,
        )
    }

    companion object {
        private const val NOISE_SUITE = "Noise_XX_25519_AESGCM_SHA256"
        private const val NOISE_STATIC_SEED_BYTES = 32
        private const val KPID_SEED_OFFSET = 6
        private const val IO_TIMEOUT_MILLIS = 12_000L
        private const val CLIENT_TIMEOUT_MILLIS = 20_000L
        private const val SIGNAL_TIMEOUT_SECONDS = 12L
        private const val SESSION_WAIT_SECONDS = 24L
        private const val CLEANUP_WAIT_SECONDS = 3L

        private fun decodeRecordSeed(identity: LabIdentity): ByteArray {
            // LabIdentity exposes only its opaque KPID record. This synthetic responder fixture extracts
            // its throwaway X25519 seed for Torann, then wipes the exported record and seed after use.
            val record = identity.exportRecord()
            return try {
                record.copyOfRange(KPID_SEED_OFFSET, KPID_SEED_OFFSET + NOISE_STATIC_SEED_BYTES)
            } finally {
                record.fill(0)
            }
        }
    }
}
