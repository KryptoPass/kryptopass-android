package org.kryptopass.peers

import com.squareup.wire.Message
import com.stonygrey.torann.HandshakeState
import com.stonygrey.torann.NoiseProtocol
import com.stonygrey.torann.Transport
import com.stonygrey.torann.KeyPair
import okio.ByteString
import org.kryptopass.core.protocol.CanonicalContext
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.DecodedMessage
import org.kryptopass.core.protocol.HandshakeRole
import org.kryptopass.core.protocol.NoiseHandshakeOrder
import org.kryptopass.core.protocol.PairingCrypto
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode
import org.kryptopass.core.protocol.PairingRole
import org.kryptopass.core.protocol.ProtocolException
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.NoiseHandshake
import org.kryptopass.protocol.v1.PairingAbort
import org.kryptopass.protocol.v1.PairingComplete
import org.kryptopass.protocol.v1.PairingConfirmation
import org.kryptopass.protocol.v1.PairingHello
import org.kryptopass.protocol.v1.PairingIdentity
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal object PairingRunner {
    private const val MAX_INVITATION_LIFETIME_MILLIS = 10 * 60 * 1000L

    fun run(
        identity: DeviceIdentity,
        mode: PairingMode,
        invitation: PairingInvitation?,
        expectedPeer: PublicIdentity?,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        approval: LocalApproval?,
        cancellation: PairingCancellation,
        timeoutMillis: Long,
        listener: PairingListener?,
        role: PairingRole = PairingRole.INITIATOR,
        hosted: HostedInvitation? = null,
    ): EstablishedSession {
        var success = false
        var noise: Transport? = null
        val sessionSnapshot = if (sessionId.size == SESSION_ID_SIZE) sessionId.copyOf() else ByteArray(0)
        cancellation.attach(transport)
        try {
            val result = runInner(
                identity = identity,
                mode = mode,
                invitation = invitation,
                expectedPeer = expectedPeer,
                sessionId = sessionSnapshot,
                role = role,
                hosted = hosted,
                transport = transport,
                trust = trust,
                approval = approval,
                cancellation = cancellation,
                timeoutMillis = timeoutMillis,
                listener = listener,
                onNoiseReady = { noise = it },
            )
            success = true
            return result
        } catch (error: PairingException) {
            notifyState(listener, stateFor(error.code))
            throw error
        } catch (error: ProtocolException) {
            val mapped = PairingException(PairingErrorCode.PROTOCOL)
            notifyState(listener, PairingState.FAILED)
            throw mapped
        } catch (error: PairingTransportException) {
            val code = when (error.error) {
                PairingTransportError.TIMEOUT -> PairingErrorCode.TIMEOUT
                PairingTransportError.CANCELLED -> PairingErrorCode.CANCELLED
                else -> PairingErrorCode.TRANSPORT
            }
            val mapped = PairingException(code)
            notifyState(listener, stateFor(code))
            throw mapped
        } catch (_: Exception) {
            val code = if (cancellation.isCancelled) PairingErrorCode.CANCELLED else PairingErrorCode.CRYPTO
            val mapped = PairingException(code)
            notifyState(listener, stateFor(code))
            throw mapped
        } finally {
            cancellation.detach(transport)
            sessionSnapshot.fill(0)
            if (!success) {
                try {
                    transport.cancel()
                } catch (_: Exception) {
                    // The primary failure determines the result.
                }
                try {
                    noise?.close()
                } catch (_: Exception) {
                    // The primary failure determines the result.
                }
                try {
                    transport.close()
                } catch (_: Exception) {
                    // The primary failure determines the result.
                }
            }
        }
    }

    private fun runInner(
        identity: DeviceIdentity,
        mode: PairingMode,
        invitation: PairingInvitation?,
        expectedPeer: PublicIdentity?,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        approval: LocalApproval?,
        cancellation: PairingCancellation,
        timeoutMillis: Long,
        listener: PairingListener?,
        role: PairingRole,
        hosted: HostedInvitation?,
        onNoiseReady: (Transport) -> Unit,
    ): EstablishedSession {
        if (timeoutMillis !in 1..PairingClient.MAX_TIMEOUT_MILLIS || sessionId.size != SESSION_ID_SIZE ||
            sessionId.all { it == 0.toByte() }
        ) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        identity.ensureOpen()
        val localIdentity = identity.publicIdentity()
        IdentityCrypto.validatePublicIdentity(localIdentity)

        val currentTimeMs = System.currentTimeMillis()
        if (currentTimeMs < 0L) throw PairingException(PairingErrorCode.INVALID_INPUT)
        val inviteRemainingMs = when (mode) {
            PairingMode.PAIRING -> {
                if (invitation == null || expectedPeer != null || approval == null) {
                    throw PairingException(PairingErrorCode.INVALID_INPUT)
                }
                val expiryUnsigned = invitation.expiresAtUnixMs
                if (expiryUnsigned > Long.MAX_VALUE.toULong()) {
                    throw PairingException(PairingErrorCode.INVALID_INPUT)
                }
                val inviteId = invitation.inviteId()
                try {
                    if (inviteId.size != INVITE_ID_SIZE || inviteId.all { it == 0.toByte() }) {
                        throw PairingException(PairingErrorCode.INVALID_INPUT)
                    }
                    val hash = invitation.tokenHash().copyBytes()
                    try {
                        if (hash.size != HASH_SIZE || hash.all { it == 0.toByte() }) {
                            throw PairingException(PairingErrorCode.INVALID_INPUT)
                        }
                    } finally {
                        hash.fill(0)
                    }
                } finally {
                    inviteId.fill(0)
                }
                val expiresAtMs = expiryUnsigned.toLong()
                val remaining = expiresAtMs - currentTimeMs
                if (remaining <= 0) throw PairingException(PairingErrorCode.EXPIRED)
                if (remaining > MAX_INVITATION_LIFETIME_MILLIS) {
                    throw PairingException(PairingErrorCode.INVALID_INPUT)
                }
                remaining
            }
            PairingMode.RECONNECT -> {
                if (invitation != null || expectedPeer == null || approval != null) {
                    throw PairingException(PairingErrorCode.INVALID_INPUT)
                }
                null
            }
        }
        val operationTimeoutMillis = minOf(timeoutMillis, inviteRemainingMs ?: timeoutMillis)
        val expiryBoundsOperation = inviteRemainingMs != null && inviteRemainingMs < timeoutMillis
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(operationTimeoutMillis)
        fun remainingMillis(): Long {
            if (cancellation.isCancelled) throw PairingException(PairingErrorCode.CANCELLED)
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) {
                throw PairingException(
                    if (expiryBoundsOperation) PairingErrorCode.EXPIRED else PairingErrorCode.TIMEOUT,
                )
            }
            return maxOf(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos))
        }

        val localDeviceId = try {
            trust.localDeviceId()
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.TRUST_FAILURE)
        }
        val expectedLocalId = localIdentity.deviceId()
        val localMatchesProfile = try {
            MessageDigest.isEqual(localDeviceId, expectedLocalId)
        } finally {
            localDeviceId.fill(0)
            expectedLocalId.fill(0)
        }
        if (!localMatchesProfile) throw PairingException(PairingErrorCode.TRUST_FAILURE)

        if (mode == PairingMode.RECONNECT) {
            val expected = checkNotNull(expectedPeer)
            IdentityCrypto.validatePublicIdentity(expected)
            if (expected.equalsKeys(localIdentity)) throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
            val stored = try {
                trust.lookupTrustedPeer(expected.deviceId())
            } catch (_: Exception) {
                throw PairingException(PairingErrorCode.TRUST_FAILURE)
            } ?: throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
            if (!stored.equalsKeys(expected)) throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        }

        notifyState(listener, PairingState.IDLE)
        if (mode == PairingMode.PAIRING) notifyState(listener, PairingState.INVITATION_READY)
        notifyState(listener, PairingState.CONNECTING)

        val codec = try {
            SessionCodec(sessionId)
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }

        // Rust uses the fresh session ID as the reconnect correlation invite_id.
        val helloInviteId = if (mode == PairingMode.PAIRING) {
            invitation?.inviteId() ?: throw PairingException(PairingErrorCode.INVALID_INPUT)
        } else {
            sessionId.copyOf()
        }
        try {
            if (role == PairingRole.INITIATOR) {
                val helloPayload = PairingHello(invite_id = ByteString.of(*helloInviteId))
                val helloFrame = codec.encode(MessageType.MESSAGE_TYPE_PAIRING_HELLO, helloPayload)
                try {
                    sendFrame(transport, Channel.CONTROL, helloFrame, remainingMillis())
                } finally {
                    helloFrame.fill(0)
                }
            } else {
                // The single-use attempt is spent before reading any peer byte.
                if (mode == PairingMode.PAIRING && hosted?.consume() != true) {
                    throw PairingException(PairingErrorCode.INVALID_INPUT)
                }
                val frame = receiveFrame(transport, remainingMillis())
                    ?: throw PairingException(PairingErrorCode.TIMEOUT)
                val hello = decodeClear(codec, frame).payload as? PairingHello
                    ?: throw PairingException(PairingErrorCode.PROTOCOL)
                val received = hello.invite_id.toByteArray()
                val matches = try {
                    MessageDigest.isEqual(received, helloInviteId)
                } finally {
                    received.fill(0)
                }
                if (!matches) throw PairingException(PairingErrorCode.INVALID_INPUT)
            }
        } finally {
            helloInviteId.fill(0)
        }

        notifyState(listener, PairingState.NOISE_HANDSHAKE)
        val prologue = try {
            PairingCrypto.buildPrologue(mode, sessionId, invitation)
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        val staticSeed = identity.staticSeedForNoise()
        var keyPair: KeyPair? = null
        var handshake: HandshakeState? = null
        var noiseTransport: Transport? = null
        var remoteEd: ByteArray? = null
        var remoteStatic: ByteArray? = null
        var noiseHash: ByteArray? = null
        try {
            val protocol = NoiseProtocol.parse(NOISE_SUITE)
            keyPair = protocol.createKeyPair(staticSeed)
            val prologueBytes = prologue.copyForProtocolUse()
            try {
                handshake = protocol.createHandshake(
                    initiator = role == PairingRole.INITIATOR,
                    localStatic = keyPair,
                    prologue = prologueBytes,
                )
            } finally {
                prologueBytes.fill(0)
            }
            val activeHandshake = checkNotNull(handshake)
            val signingKey = localIdentity.signingPublicKey()
            val finished = try {
                if (role == PairingRole.INITIATOR) {
                    initiatorHandshake(activeHandshake, codec, transport, signingKey, ::remainingMillis)
                } else {
                    responderHandshake(activeHandshake, codec, transport, signingKey, ::remainingMillis)
                }
            } finally {
                signingKey.fill(0)
            }
            noiseTransport = finished.transport
            onNoiseReady(finished.transport)
            remoteEd = finished.remoteSigningKey
            noiseHash = finished.hash
            remoteStatic = activeHandshake.remoteStaticPublicKey ?: throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
            if (remoteStatic.size != KEY_SIZE || noiseHash.size != KEY_SIZE) {
                throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
            }

        } catch (error: PairingException) {
            throw error
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.CRYPTO)
        } finally {
            try {
                handshake?.close()
            } catch (_: Exception) {}
            try {
                keyPair?.close()
            } catch (_: Exception) {}
            staticSeed.fill(0)
            prologue.close()
        }

        val secureTransport = checkNotNull(noiseTransport)
        val finalNoiseHash = checkNotNull(noiseHash)
        val remoteSigningKey = checkNotNull(remoteEd)
        val remoteStaticKey = checkNotNull(remoteStatic)

        val remoteIdentity = try {
            PublicIdentity.create(remoteSigningKey, remoteStaticKey).also(IdentityCrypto::validatePublicIdentity)
        } catch (error: PairingException) {
            throw error
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        } finally {
            remoteSigningKey.fill(0)
            remoteStaticKey.fill(0)
            remoteEd.fill(0)
            remoteStatic.fill(0)
        }
        if (MessageDigest.isEqual(remoteIdentity.deviceId(), localIdentity.deviceId())) {
            finalNoiseHash.fill(0)
            throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        }
        if (mode == PairingMode.RECONNECT && !remoteIdentity.equalsKeys(checkNotNull(expectedPeer))) {
            finalNoiseHash.fill(0)
            throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        }

        fun sendEncrypted(type: MessageType, payload: Message<*, *>) {
            val plaintext = try {
                codec.encode(type, payload)
            } catch (_: ProtocolException) {
                throw PairingException(PairingErrorCode.PROTOCOL)
            }
            if (plaintext.size > PairingClient.MAX_NOISE_PLAINTEXT_SIZE) {
                plaintext.fill(0)
                throw PairingException(PairingErrorCode.PROTOCOL)
            }
            val ciphertext = try {
                secureTransport.writeMessage(plaintext)
            } catch (_: Exception) {
                throw PairingException(PairingErrorCode.CRYPTO)
            } finally {
                plaintext.fill(0)
            }
            if (ciphertext.isEmpty() || ciphertext.size > PairingClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                ciphertext.fill(0)
                throw PairingException(PairingErrorCode.PROTOCOL)
            }
            try {
                sendFrame(transport, Channel.CONTROL, ciphertext, remainingMillis())
            } finally {
                ciphertext.fill(0)
            }
        }

        fun receiveEncrypted(): DecodedMessage {
            val frame = receiveFrame(transport, remainingMillis())
                ?: throw PairingException(PairingErrorCode.TIMEOUT)
            try {
                if (frame.channel != Channel.CONTROL) throw PairingException(PairingErrorCode.PROTOCOL)
                val ciphertext = frame.copyData()
                if (ciphertext.size !in 16..PairingClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                    ciphertext.fill(0)
                    throw PairingException(PairingErrorCode.PROTOCOL)
                }
                val plaintext = try {
                    secureTransport.readMessage(ciphertext)
                } catch (_: Exception) {
                    throw PairingException(PairingErrorCode.CRYPTO)
                } finally {
                    ciphertext.fill(0)
                }
                if (plaintext.size > PairingClient.MAX_NOISE_PLAINTEXT_SIZE) {
                    plaintext.fill(0)
                    throw PairingException(PairingErrorCode.PROTOCOL)
                }
                return try {
                    codec.decode(plaintext, Channel.CONTROL)
                } catch (_: ProtocolException) {
                    throw PairingException(PairingErrorCode.PROTOCOL)
                } finally {
                    plaintext.fill(0)
                }
            } finally {
                frame.close()
            }
        }

        try {
            notifyState(listener, PairingState.IDENTITY_BINDING)
            val isInitiator = role == PairingRole.INITIATOR
            val canonicalContext: CanonicalContext = PairingCrypto.canonicalContext(
                mode = mode,
                sessionId = sessionId,
                invitation = invitation,
                finalNoiseHash = finalNoiseHash,
                staticInitiator = if (isInitiator) localIdentity.staticPublicKey() else remoteIdentity.staticPublicKey(),
                staticResponder = if (isInitiator) remoteIdentity.staticPublicKey() else localIdentity.staticPublicKey(),
                signingInitiator = if (isInitiator) localIdentity.signingPublicKey() else remoteIdentity.signingPublicKey(),
                signingResponder = if (isInitiator) remoteIdentity.signingPublicKey() else localIdentity.signingPublicKey(),
            )
            val localProofMessage = canonicalContext.proofMessage(role)
            val localProof = try {
                identity.sign(localProofMessage)
            } finally {
                localProofMessage.fill(0)
            }
            val localDeviceId = localIdentity.deviceId()
            val localSigningKey = localIdentity.signingPublicKey()
            val identityPayload = PairingIdentity(
                device_id = ByteString.of(*localDeviceId),
                signing_public_key = ByteString.of(*localSigningKey),
                transcript_hash = ByteString.of(*finalNoiseHash),
                proof = ByteString.of(*localProof),
            )
            localDeviceId.fill(0)
            localSigningKey.fill(0)
            localProof.fill(0)
            sendEncrypted(MessageType.MESSAGE_TYPE_PAIRING_IDENTITY, identityPayload)

            val receivedIdentity = receiveEncrypted()
            val remoteIdentityPayload = receivedIdentity.payload
            if (remoteIdentityPayload is PairingAbort) throw translateAbort(remoteIdentityPayload)
            val remoteIdentityMessage = remoteIdentityPayload as? PairingIdentity
                ?: throw PairingException(PairingErrorCode.PROTOCOL)
            val messageDeviceId = remoteIdentityMessage.device_id.toByteArray()
            val messageSigningKey = remoteIdentityMessage.signing_public_key.toByteArray()
            val messageHash = remoteIdentityMessage.transcript_hash.toByteArray()
            val remoteProof = remoteIdentityMessage.proof.toByteArray()
            try {
                if (!MessageDigest.isEqual(messageHash, finalNoiseHash) ||
                    !MessageDigest.isEqual(messageSigningKey, remoteIdentity.signingPublicKey()) ||
                    !MessageDigest.isEqual(messageDeviceId, remoteIdentity.deviceId())
                ) {
                    throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
                }
                val remoteProofMessage = canonicalContext.proofMessage(
                    if (isInitiator) PairingRole.RESPONDER else PairingRole.INITIATOR,
                )
                try {
                    if (!IdentityCrypto.verify(remoteIdentity.signingPublicKey(), remoteProofMessage, remoteProof)) {
                        throw PairingException(PairingErrorCode.CRYPTO)
                    }
                } finally {
                    remoteProofMessage.fill(0)
                }
            } finally {
                messageDeviceId.fill(0)
                messageSigningKey.fill(0)
                messageHash.fill(0)
                remoteProof.fill(0)
            }

            var sasEmojis: List<SasEmoji>? = null
            if (mode == PairingMode.PAIRING) {
                notifyState(listener, PairingState.AWAITING_LOCAL_APPROVAL)
                val sas = PairingCrypto.deriveSas(canonicalContext)
                sasEmojis = sas
                val approvalStage = try {
                    checkNotNull(approval).requestApproval(sas)
                } catch (_: Exception) {
                    throw PairingException(PairingErrorCode.LOCAL_APPROVAL_FAILED)
                }
                val decisionFuture = try {
                    approvalStage.toCompletableFuture()
                } catch (_: Exception) {
                    throw PairingException(PairingErrorCode.LOCAL_APPROVAL_FAILED)
                }
                var localDecision: LocalDecision? = null
                var remoteAccepted = false
                while (localDecision == null || !remoteAccepted) {
                    remainingMillis()
                    if (localDecision == null && decisionFuture.isDone) {
                        localDecision = try {
                            decisionFuture.get()
                        } catch (_: Exception) {
                            throw PairingException(PairingErrorCode.LOCAL_APPROVAL_FAILED)
                        }
                        when (localDecision) {
                            LocalDecision.ACCEPT -> sendEncrypted(
                                MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION,
                                PairingConfirmation(ByteString.of(*finalNoiseHash), true),
                            )
                            LocalDecision.REJECT -> {
                                try {
                                    sendEncrypted(
                                        MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION,
                                        PairingConfirmation(ByteString.of(*finalNoiseHash), false),
                                    )
                                } catch (_: Exception) {}
                                throw PairingException(PairingErrorCode.REJECTED)
                            }
                            LocalDecision.CANCEL -> {
                                try {
                                    sendEncrypted(
                                        MessageType.MESSAGE_TYPE_PAIRING_ABORT,
                                        PairingAbort(AbortCode.ABORT_CODE_USER_CANCELLED),
                                    )
                                } catch (_: Exception) {}
                                throw PairingException(PairingErrorCode.CANCELLED)
                            }
                            null -> throw PairingException(PairingErrorCode.LOCAL_APPROVAL_FAILED)
                        }
                    }

                    if (!remoteAccepted || localDecision == null) {
                        val frame = receiveFrame(transport, minOf(100L, remainingMillis()))
                        if (frame != null) {
                            try {
                                if (frame.channel != Channel.CONTROL) {
                                    throw PairingException(PairingErrorCode.PROTOCOL)
                                }
                                val ciphertext = frame.copyData()
                                if (ciphertext.size !in 16..PairingClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                                    ciphertext.fill(0)
                                    throw PairingException(PairingErrorCode.PROTOCOL)
                                }
                                val plaintext = try {
                                    secureTransport.readMessage(ciphertext)
                                } catch (_: Exception) {
                                    throw PairingException(PairingErrorCode.CRYPTO)
                                } finally {
                                    ciphertext.fill(0)
                                }
                                val decoded = try {
                                    codec.decode(plaintext, Channel.CONTROL)
                                } catch (_: ProtocolException) {
                                    throw PairingException(PairingErrorCode.PROTOCOL)
                                } finally {
                                    plaintext.fill(0)
                                }
                                when (val payload = decoded.payload) {
                                    is PairingAbort -> throw translateAbort(payload)
                                    is PairingConfirmation -> {
                                        val confirmationHash = payload.transcript_hash.toByteArray()
                                        val isExpectedHash = try {
                                            MessageDigest.isEqual(confirmationHash, finalNoiseHash)
                                        } finally {
                                            confirmationHash.fill(0)
                                        }
                                        if (remoteAccepted || !isExpectedHash) {
                                            throw PairingException(PairingErrorCode.PROTOCOL)
                                        }
                                        if (!payload.accepted) throw PairingException(PairingErrorCode.REJECTED)
                                        remoteAccepted = true
                                    }
                                    else -> throw PairingException(PairingErrorCode.PROTOCOL)
                                }
                            } finally {
                                frame.close()
                            }
                        }
                    }
                }
            }

            notifyState(listener, PairingState.CONFIRMATION_EXCHANGE)
            sendEncrypted(
                MessageType.MESSAGE_TYPE_PAIRING_COMPLETE,
                PairingComplete(ByteString.of(*finalNoiseHash)),
            )
            val completeMessage = receiveEncrypted()
            val completePayload = completeMessage.payload
            if (completePayload is PairingAbort) throw translateAbort(completePayload)
            val complete = completePayload as? PairingComplete
                ?: throw PairingException(PairingErrorCode.PROTOCOL)
            val completeHash = complete.transcript_hash.toByteArray()
            try {
                if (!MessageDigest.isEqual(completeHash, finalNoiseHash)) {
                    throw PairingException(PairingErrorCode.CRYPTO)
                }
            } finally {
                completeHash.fill(0)
            }

            notifyState(listener, PairingState.PERSISTING_TRUST)
            remainingMillis()
            val sessionLocalDeviceId = localIdentity.deviceId()
            val established = try {
                EstablishedSession(
                    peer = remoteIdentity,
                    mode = mode,
                    sas = sasEmojis,
                    transport = transport,
                    noise = secureTransport,
                    codec = codec,
                    localDeviceId = sessionLocalDeviceId,
                )
            } finally {
                sessionLocalDeviceId.fill(0)
            }

            // Prepare the return value before the final fallible trust operation.
            if (mode == PairingMode.PAIRING) {
                try {
                    trust.commitTrustedPeer(remoteIdentity)
                } catch (_: Exception) {
                    throw PairingException(PairingErrorCode.TRUST_FAILURE)
                }
                notifyState(listener, PairingState.TRUSTED)
            } else {
                remainingMillis()
                val trustedNow = try {
                    trust.lookupTrustedPeer(remoteIdentity.deviceId())
                } catch (_: Exception) {
                    throw PairingException(PairingErrorCode.TRUST_FAILURE)
                }
                if (trustedNow == null || !trustedNow.equalsKeys(remoteIdentity)) {
                    throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
                }
                notifyState(listener, PairingState.RECONNECTED)
            }

            return established
        } finally {
            finalNoiseHash.fill(0)
        }
    }

    private class FinishedHandshake(val transport: Transport, val remoteSigningKey: ByteArray, val hash: ByteArray)

    private fun sendHandshake(
        codec: SessionCodec,
        transport: PairingTransport,
        step: Int,
        message: ByteArray,
        remaining: () -> Long,
    ) {
        if (message.isEmpty() || message.size > PairingClient.MAX_NOISE_HANDSHAKE_MESSAGE_SIZE) {
            message.fill(0)
            throw PairingException(PairingErrorCode.PROTOCOL)
        }
        val payload = NoiseHandshake(step = step, handshake_message = ByteString.of(*message))
        message.fill(0)
        val frame = codec.encode(MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE, payload)
        try {
            sendFrame(transport, Channel.CONTROL, frame, remaining())
        } finally {
            frame.fill(0)
        }
    }

    private fun receiveHandshake(
        codec: SessionCodec,
        transport: PairingTransport,
        step: Int,
        remaining: () -> Long,
    ): ByteArray {
        val frame = receiveFrame(transport, remaining())
            ?: throw PairingException(PairingErrorCode.TIMEOUT)
        val message = decodeClear(codec, frame).payload as? NoiseHandshake
            ?: throw PairingException(PairingErrorCode.PROTOCOL)
        if (message.step != step || message.handshake_message.size !in 1..PairingClient.MAX_NOISE_HANDSHAKE_MESSAGE_SIZE) {
            throw PairingException(PairingErrorCode.PROTOCOL)
        }
        return message.handshake_message.toByteArray()
    }

    /** XX: -> e; <- e, ee, s, es with the responder's Ed25519 key; -> s, se with ours. */
    private fun initiatorHandshake(
        handshake: HandshakeState,
        codec: SessionCodec,
        transport: PairingTransport,
        signingKey: ByteArray,
        remaining: () -> Long,
    ): FinishedHandshake {
        val order = NoiseHandshakeOrder(HandshakeRole.INITIATOR)
        check(order.nextOutgoing() == 1)
        sendHandshake(codec, transport, 1, noise { handshake.writeMessage(ByteArray(0)) }.message, remaining)
        order.recordOutgoing(1)

        check(order.nextIncoming() == 2)
        val incoming = receiveHandshake(codec, transport, 2, remaining)
        val read = try {
            noise { handshake.readMessage(incoming) }
        } finally {
            incoming.fill(0)
        }
        if (read.payload.size != KEY_SIZE) {
            read.payload.fill(0)
            throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        }
        val remote = read.payload.copyOf()
        read.payload.fill(0)
        order.recordIncoming(2)

        check(order.nextOutgoing() == 3)
        val last = noise { handshake.writeMessage(signingKey) }
        val secure = last.transport ?: throw PairingException(PairingErrorCode.CRYPTO)
        val hash = last.handshakeHash?.copyOf() ?: throw PairingException(PairingErrorCode.CRYPTO)
        last.handshakeHash?.fill(0)
        sendHandshake(codec, transport, 3, last.message, remaining)
        order.recordOutgoing(3)
        if (!order.isComplete()) throw PairingException(PairingErrorCode.PROTOCOL)
        return FinishedHandshake(secure, remote, hash)
    }

    /** The other side of [initiatorHandshake]. */
    private fun responderHandshake(
        handshake: HandshakeState,
        codec: SessionCodec,
        transport: PairingTransport,
        signingKey: ByteArray,
        remaining: () -> Long,
    ): FinishedHandshake {
        val order = NoiseHandshakeOrder(HandshakeRole.RESPONDER)
        check(order.nextIncoming() == 1)
        val first = receiveHandshake(codec, transport, 1, remaining)
        val firstRead = try {
            noise { handshake.readMessage(first) }
        } finally {
            first.fill(0)
        }
        if (firstRead.payload.isNotEmpty()) throw PairingException(PairingErrorCode.PROTOCOL)
        order.recordIncoming(1)

        check(order.nextOutgoing() == 2)
        sendHandshake(codec, transport, 2, noise { handshake.writeMessage(signingKey) }.message, remaining)
        order.recordOutgoing(2)

        check(order.nextIncoming() == 3)
        val third = receiveHandshake(codec, transport, 3, remaining)
        val last = try {
            noise { handshake.readMessage(third) }
        } finally {
            third.fill(0)
        }
        if (last.payload.size != KEY_SIZE) {
            last.payload.fill(0)
            throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        }
        val remote = last.payload.copyOf()
        last.payload.fill(0)
        order.recordIncoming(3)
        if (!order.isComplete()) throw PairingException(PairingErrorCode.PROTOCOL)
        val secure = last.transport ?: throw PairingException(PairingErrorCode.CRYPTO)
        val hash = last.handshakeHash?.copyOf() ?: throw PairingException(PairingErrorCode.CRYPTO)
        last.handshakeHash?.fill(0)
        return FinishedHandshake(secure, remote, hash)
    }

    private inline fun <T> noise(block: () -> T): T = try {
        block()
    } catch (error: PairingException) {
        throw error
    } catch (_: Exception) {
        throw PairingException(PairingErrorCode.CRYPTO)
    }

    private fun sendFrame(
        transport: PairingTransport,
        channel: Channel,
        frame: ByteArray,
        timeoutMillis: Long,
    ) {
        if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw PairingException(PairingErrorCode.PROTOCOL)
        }
        val snapshot = frame.copyOf()
        try {
            transport.send(channel, snapshot, timeoutMillis)
        } catch (error: PairingTransportException) {
            throw error
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.TRANSPORT)
        } finally {
            snapshot.fill(0)
        }
    }

    private fun receiveFrame(transport: PairingTransport, timeoutMillis: Long): TransportFrame? {
        val frame = try {
            transport.receive(timeoutMillis)
        } catch (error: PairingTransportException) {
            throw error
        } catch (_: Exception) {
            throw PairingException(PairingErrorCode.TRANSPORT)
        }
        if (frame != null && (frame.byteSize !in 1..ProtocolLimits.MAX_FRAME_SIZE)) {
            frame.close()
            throw PairingException(PairingErrorCode.PROTOCOL)
        }
        return frame
    }

    private fun decodeClear(codec: SessionCodec, frame: TransportFrame): DecodedMessage {
        try {
            val data = frame.copyData()
            try {
                return codec.decode(data, frame.channel)
            } catch (_: ProtocolException) {
                throw PairingException(PairingErrorCode.PROTOCOL)
            } finally {
                data.fill(0)
            }
        } finally {
            frame.close()
        }
    }

    private fun translateAbort(abort: PairingAbort): PairingException = when (abort.code) {
        AbortCode.ABORT_CODE_USER_CANCELLED -> PairingException(PairingErrorCode.CANCELLED)
        AbortCode.ABORT_CODE_EXPIRED -> PairingException(PairingErrorCode.EXPIRED)
        AbortCode.ABORT_CODE_REJECTED -> PairingException(PairingErrorCode.REJECTED)
        AbortCode.ABORT_CODE_FAILED,
        AbortCode.ABORT_CODE_UNSPECIFIED -> PairingException(PairingErrorCode.REMOTE_ABORTED)
    }

    private fun notifyState(listener: PairingListener?, state: PairingState) {
        try {
            listener?.onState(state)
        } catch (_: Exception) {
            // UI observers cannot change a protocol or committed trust result.
        }
    }

    private fun stateFor(code: PairingErrorCode): PairingState = when (code) {
        PairingErrorCode.EXPIRED -> PairingState.EXPIRED
        PairingErrorCode.TIMEOUT -> PairingState.TIMED_OUT
        PairingErrorCode.CANCELLED -> PairingState.CANCELLED
        PairingErrorCode.REJECTED -> PairingState.REJECTED
        else -> PairingState.FAILED
    }

    private const val SESSION_ID_SIZE = 16
    private const val INVITE_ID_SIZE = 16
    private const val KEY_SIZE = 32
    private const val HASH_SIZE = 32
    private const val NOISE_SUITE = "Noise_XX_25519_AESGCM_SHA256"
}
