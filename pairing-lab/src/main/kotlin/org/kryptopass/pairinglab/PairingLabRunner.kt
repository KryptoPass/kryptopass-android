package org.kryptopass.pairinglab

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

internal object PairingLabRunner {
    private const val MAX_INVITATION_LIFETIME_MILLIS = 10 * 60 * 1000L

    fun run(
        identity: LabIdentity,
        mode: PairingMode,
        invitation: PairingInvitation?,
        expectedPeer: LabPublicIdentity?,
        sessionId: ByteArray,
        transport: PairingLabTransport,
        trust: TrustRepository,
        approval: LocalApproval?,
        cancellation: PairingLabCancellation,
        timeoutMillis: Long,
        listener: PairingLabListener?,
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
        } catch (error: PairingLabException) {
            notifyState(listener, stateFor(error.code))
            throw error
        } catch (error: ProtocolException) {
            val mapped = PairingLabException(PairingLabErrorCode.PROTOCOL)
            notifyState(listener, PairingLabState.FAILED)
            throw mapped
        } catch (error: PairingLabTransportException) {
            val code = when (error.error) {
                PairingLabTransportError.TIMEOUT -> PairingLabErrorCode.TIMEOUT
                PairingLabTransportError.CANCELLED -> PairingLabErrorCode.CANCELLED
                else -> PairingLabErrorCode.TRANSPORT
            }
            val mapped = PairingLabException(code)
            notifyState(listener, stateFor(code))
            throw mapped
        } catch (_: Exception) {
            val code = if (cancellation.isCancelled) PairingLabErrorCode.CANCELLED else PairingLabErrorCode.CRYPTO
            val mapped = PairingLabException(code)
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
        identity: LabIdentity,
        mode: PairingMode,
        invitation: PairingInvitation?,
        expectedPeer: LabPublicIdentity?,
        sessionId: ByteArray,
        transport: PairingLabTransport,
        trust: TrustRepository,
        approval: LocalApproval?,
        cancellation: PairingLabCancellation,
        timeoutMillis: Long,
        listener: PairingLabListener?,
        onNoiseReady: (Transport) -> Unit,
    ): EstablishedSession {
        if (timeoutMillis !in 1..PairingLabClient.MAX_TIMEOUT_MILLIS || sessionId.size != SESSION_ID_SIZE ||
            sessionId.all { it == 0.toByte() }
        ) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        }
        identity.ensureOpen()
        val localIdentity = identity.publicIdentity()
        IdentityCrypto.validatePublicIdentity(localIdentity)

        val currentTimeMs = System.currentTimeMillis()
        if (currentTimeMs < 0L) throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        val inviteRemainingMs = when (mode) {
            PairingMode.PAIRING -> {
                if (invitation == null || expectedPeer != null || approval == null) {
                    throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
                }
                val expiryUnsigned = invitation.expiresAtUnixMs
                if (expiryUnsigned > Long.MAX_VALUE.toULong()) {
                    throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
                }
                val inviteId = invitation.inviteId()
                try {
                    if (inviteId.size != INVITE_ID_SIZE || inviteId.all { it == 0.toByte() }) {
                        throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
                    }
                    val hash = invitation.tokenHash().copyBytes()
                    try {
                        if (hash.size != HASH_SIZE || hash.all { it == 0.toByte() }) {
                            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
                        }
                    } finally {
                        hash.fill(0)
                    }
                } finally {
                    inviteId.fill(0)
                }
                val expiresAtMs = expiryUnsigned.toLong()
                val remaining = expiresAtMs - currentTimeMs
                if (remaining <= 0) throw PairingLabException(PairingLabErrorCode.EXPIRED)
                if (remaining > MAX_INVITATION_LIFETIME_MILLIS) {
                    throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
                }
                remaining
            }
            PairingMode.RECONNECT -> {
                if (invitation != null || expectedPeer == null || approval != null) {
                    throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
                }
                null
            }
        }
        val operationTimeoutMillis = minOf(timeoutMillis, inviteRemainingMs ?: timeoutMillis)
        val expiryBoundsOperation = inviteRemainingMs != null && inviteRemainingMs < timeoutMillis
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(operationTimeoutMillis)
        fun remainingMillis(): Long {
            if (cancellation.isCancelled) throw PairingLabException(PairingLabErrorCode.CANCELLED)
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) {
                throw PairingLabException(
                    if (expiryBoundsOperation) PairingLabErrorCode.EXPIRED else PairingLabErrorCode.TIMEOUT,
                )
            }
            return maxOf(1L, TimeUnit.NANOSECONDS.toMillis(remainingNanos))
        }

        val localDeviceId = try {
            trust.localDeviceId()
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
        }
        val expectedLocalId = localIdentity.deviceId()
        val localMatchesProfile = try {
            MessageDigest.isEqual(localDeviceId, expectedLocalId)
        } finally {
            localDeviceId.fill(0)
            expectedLocalId.fill(0)
        }
        if (!localMatchesProfile) throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)

        if (mode == PairingMode.RECONNECT) {
            val expected = checkNotNull(expectedPeer)
            IdentityCrypto.validatePublicIdentity(expected)
            if (expected.equalsKeys(localIdentity)) throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            val stored = try {
                trust.lookupTrustedPeer(expected.deviceId())
            } catch (_: Exception) {
                throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
            } ?: throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            if (!stored.equalsKeys(expected)) throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        }

        notifyState(listener, PairingLabState.IDLE)
        if (mode == PairingMode.PAIRING) notifyState(listener, PairingLabState.INVITATION_READY)
        notifyState(listener, PairingLabState.CONNECTING)

        val codec = try {
            SessionCodec(sessionId)
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        }

        // Rust uses the fresh session ID as the reconnect correlation invite_id.
        val helloInviteId = if (mode == PairingMode.PAIRING) {
            invitation?.inviteId() ?: throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        } else {
            sessionId.copyOf()
        }
        try {
            val helloPayload = PairingHello(invite_id = ByteString.of(*helloInviteId))
            val helloFrame = codec.encode(MessageType.MESSAGE_TYPE_PAIRING_HELLO, helloPayload)
            try {
                sendFrame(transport, Channel.CONTROL, helloFrame, remainingMillis())
            } finally {
                helloFrame.fill(0)
            }
        } finally {
            helloInviteId.fill(0)
        }

        notifyState(listener, PairingLabState.NOISE_HANDSHAKE)
        val prologue = try {
            PairingCrypto.buildPrologue(mode, sessionId, invitation)
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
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
                    initiator = true,
                    localStatic = keyPair,
                    prologue = prologueBytes,
                )
            } finally {
                prologueBytes.fill(0)
            }
            val order = NoiseHandshakeOrder(HandshakeRole.INITIATOR)
            val activeHandshake = checkNotNull(handshake)

            // XX message 1: -> e, empty payload.
            val outgoingStep1 = order.nextOutgoing()
            if (outgoingStep1 != 1) throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            val w1 = try {
                activeHandshake.writeMessage(ByteArray(0))
            } catch (_: Exception) {
                throw PairingLabException(PairingLabErrorCode.CRYPTO)
            }
            if (w1.message.isEmpty() || w1.message.size > PairingLabClient.MAX_NOISE_HANDSHAKE_MESSAGE_SIZE) {
                w1.message.fill(0)
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            val step1Payload = NoiseHandshake(step = 1, handshake_message = ByteString.of(*w1.message))
            w1.message.fill(0)
            val step1Frame = codec.encode(MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE, step1Payload)
            try {
                sendFrame(transport, Channel.CONTROL, step1Frame, remainingMillis())
            } finally {
                step1Frame.fill(0)
            }
            order.recordOutgoing(1)

            // XX message 2: <- e, ee, s, es; responder payload is Ed25519 public key.
            if (order.nextIncoming() != 2) throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            val frame2 = receiveFrame(transport, remainingMillis())
                ?: throw PairingLabException(PairingLabErrorCode.TIMEOUT)
            val decoded2 = decodeClear(codec, frame2)
            val noiseMessage2 = decoded2.payload as? NoiseHandshake
                ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            if (noiseMessage2.step != 2 || noiseMessage2.handshake_message.size !in 1..PairingLabClient.MAX_NOISE_HANDSHAKE_MESSAGE_SIZE) {
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            val handshakeBytes2 = noiseMessage2.handshake_message.toByteArray()
            val read2 = try {
                activeHandshake.readMessage(handshakeBytes2)
            } catch (_: Exception) {
                throw PairingLabException(PairingLabErrorCode.CRYPTO)
            } finally {
                handshakeBytes2.fill(0)
            }
            if (read2.payload.size != KEY_SIZE) {
                read2.payload.fill(0)
                throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            }
            remoteEd = read2.payload.copyOf()
            read2.payload.fill(0)
            order.recordIncoming(2)

            // XX message 3: -> s, se; initiator payload is Ed25519 public key.
            if (order.nextOutgoing() != 3) throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            val localSigningKey = localIdentity.signingPublicKey()
            val w3 = try {
                activeHandshake.writeMessage(localSigningKey)
            } catch (_: Exception) {
                throw PairingLabException(PairingLabErrorCode.CRYPTO)
            } finally {
                localSigningKey.fill(0)
            }
            noiseTransport = w3.transport ?: throw PairingLabException(PairingLabErrorCode.CRYPTO)
            onNoiseReady(checkNotNull(noiseTransport))
            if (w3.message.isEmpty() || w3.message.size > PairingLabClient.MAX_NOISE_HANDSHAKE_MESSAGE_SIZE) {
                w3.message.fill(0)
                w3.handshakeHash?.fill(0)
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            val step3Payload = NoiseHandshake(step = 3, handshake_message = ByteString.of(*w3.message))
            w3.message.fill(0)
            val step3Frame = codec.encode(MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE, step3Payload)
            try {
                sendFrame(transport, Channel.CONTROL, step3Frame, remainingMillis())
            } finally {
                step3Frame.fill(0)
            }
            order.recordOutgoing(3)
            if (!order.isComplete()) throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            noiseHash = w3.handshakeHash?.copyOf() ?: throw PairingLabException(PairingLabErrorCode.CRYPTO)
            remoteStatic = activeHandshake.remoteStaticPublicKey ?: throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            if (remoteStatic.size != KEY_SIZE || noiseHash.size != KEY_SIZE) {
                throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            }
            w3.handshakeHash?.fill(0)
        } catch (error: PairingLabException) {
            throw error
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.CRYPTO)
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
            LabPublicIdentity.create(remoteSigningKey, remoteStaticKey).also(IdentityCrypto::validatePublicIdentity)
        } catch (error: PairingLabException) {
            throw error
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        } finally {
            remoteSigningKey.fill(0)
            remoteStaticKey.fill(0)
            remoteEd.fill(0)
            remoteStatic.fill(0)
        }
        if (MessageDigest.isEqual(remoteIdentity.deviceId(), localIdentity.deviceId())) {
            finalNoiseHash.fill(0)
            throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        }
        if (mode == PairingMode.RECONNECT && !remoteIdentity.equalsKeys(checkNotNull(expectedPeer))) {
            finalNoiseHash.fill(0)
            throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        }

        fun sendEncrypted(type: MessageType, payload: Message<*, *>) {
            val plaintext = try {
                codec.encode(type, payload)
            } catch (_: ProtocolException) {
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            if (plaintext.size > PairingLabClient.MAX_NOISE_PLAINTEXT_SIZE) {
                plaintext.fill(0)
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            val ciphertext = try {
                secureTransport.writeMessage(plaintext)
            } catch (_: Exception) {
                throw PairingLabException(PairingLabErrorCode.CRYPTO)
            } finally {
                plaintext.fill(0)
            }
            if (ciphertext.isEmpty() || ciphertext.size > PairingLabClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                ciphertext.fill(0)
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            }
            try {
                sendFrame(transport, Channel.CONTROL, ciphertext, remainingMillis())
            } finally {
                ciphertext.fill(0)
            }
        }

        fun receiveEncrypted(): DecodedMessage {
            val frame = receiveFrame(transport, remainingMillis())
                ?: throw PairingLabException(PairingLabErrorCode.TIMEOUT)
            try {
                if (frame.channel != Channel.CONTROL) throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                val ciphertext = frame.copyData()
                if (ciphertext.size !in 16..PairingLabClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                    ciphertext.fill(0)
                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                }
                val plaintext = try {
                    secureTransport.readMessage(ciphertext)
                } catch (_: Exception) {
                    throw PairingLabException(PairingLabErrorCode.CRYPTO)
                } finally {
                    ciphertext.fill(0)
                }
                if (plaintext.size > PairingLabClient.MAX_NOISE_PLAINTEXT_SIZE) {
                    plaintext.fill(0)
                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                }
                return try {
                    codec.decode(plaintext, Channel.CONTROL)
                } catch (_: ProtocolException) {
                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                } finally {
                    plaintext.fill(0)
                }
            } finally {
                frame.close()
            }
        }

        try {
            notifyState(listener, PairingLabState.IDENTITY_BINDING)
            val canonicalContext: CanonicalContext = PairingCrypto.canonicalContext(
                mode = mode,
                sessionId = sessionId,
                invitation = invitation,
                finalNoiseHash = finalNoiseHash,
                staticInitiator = localIdentity.staticPublicKey(),
                staticResponder = remoteIdentity.staticPublicKey(),
                signingInitiator = localIdentity.signingPublicKey(),
                signingResponder = remoteIdentity.signingPublicKey(),
            )
            val localProofMessage = canonicalContext.proofMessage(PairingRole.INITIATOR)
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
                ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            val messageDeviceId = remoteIdentityMessage.device_id.toByteArray()
            val messageSigningKey = remoteIdentityMessage.signing_public_key.toByteArray()
            val messageHash = remoteIdentityMessage.transcript_hash.toByteArray()
            val remoteProof = remoteIdentityMessage.proof.toByteArray()
            try {
                if (!MessageDigest.isEqual(messageHash, finalNoiseHash) ||
                    !MessageDigest.isEqual(messageSigningKey, remoteIdentity.signingPublicKey()) ||
                    !MessageDigest.isEqual(messageDeviceId, remoteIdentity.deviceId())
                ) {
                    throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
                }
                val responderProofMessage = canonicalContext.proofMessage(PairingRole.RESPONDER)
                try {
                    if (!IdentityCrypto.verify(remoteIdentity.signingPublicKey(), responderProofMessage, remoteProof)) {
                        throw PairingLabException(PairingLabErrorCode.CRYPTO)
                    }
                } finally {
                    responderProofMessage.fill(0)
                }
            } finally {
                messageDeviceId.fill(0)
                messageSigningKey.fill(0)
                messageHash.fill(0)
                remoteProof.fill(0)
            }

            var sasEmojis: List<SasEmoji>? = null
            if (mode == PairingMode.PAIRING) {
                notifyState(listener, PairingLabState.AWAITING_LOCAL_APPROVAL)
                val sas = PairingCrypto.deriveSas(canonicalContext)
                sasEmojis = sas
                val approvalStage = try {
                    checkNotNull(approval).requestApproval(sas)
                } catch (_: Exception) {
                    throw PairingLabException(PairingLabErrorCode.LOCAL_APPROVAL_FAILED)
                }
                val decisionFuture = try {
                    approvalStage.toCompletableFuture()
                } catch (_: Exception) {
                    throw PairingLabException(PairingLabErrorCode.LOCAL_APPROVAL_FAILED)
                }
                var localDecision: LocalDecision? = null
                var remoteAccepted = false
                while (localDecision == null || !remoteAccepted) {
                    remainingMillis()
                    if (localDecision == null && decisionFuture.isDone) {
                        localDecision = try {
                            decisionFuture.get()
                        } catch (_: Exception) {
                            throw PairingLabException(PairingLabErrorCode.LOCAL_APPROVAL_FAILED)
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
                                throw PairingLabException(PairingLabErrorCode.REJECTED)
                            }
                            LocalDecision.CANCEL -> {
                                try {
                                    sendEncrypted(
                                        MessageType.MESSAGE_TYPE_PAIRING_ABORT,
                                        PairingAbort(AbortCode.ABORT_CODE_USER_CANCELLED),
                                    )
                                } catch (_: Exception) {}
                                throw PairingLabException(PairingLabErrorCode.CANCELLED)
                            }
                            null -> throw PairingLabException(PairingLabErrorCode.LOCAL_APPROVAL_FAILED)
                        }
                    }

                    if (!remoteAccepted || localDecision == null) {
                        val frame = receiveFrame(transport, minOf(100L, remainingMillis()))
                        if (frame != null) {
                            try {
                                if (frame.channel != Channel.CONTROL) {
                                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                                }
                                val ciphertext = frame.copyData()
                                if (ciphertext.size !in 16..PairingLabClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                                    ciphertext.fill(0)
                                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                                }
                                val plaintext = try {
                                    secureTransport.readMessage(ciphertext)
                                } catch (_: Exception) {
                                    throw PairingLabException(PairingLabErrorCode.CRYPTO)
                                } finally {
                                    ciphertext.fill(0)
                                }
                                val decoded = try {
                                    codec.decode(plaintext, Channel.CONTROL)
                                } catch (_: ProtocolException) {
                                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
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
                                            throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                                        }
                                        if (!payload.accepted) throw PairingLabException(PairingLabErrorCode.REJECTED)
                                        remoteAccepted = true
                                    }
                                    else -> throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                                }
                            } finally {
                                frame.close()
                            }
                        }
                    }
                }
            }

            notifyState(listener, PairingLabState.CONFIRMATION_EXCHANGE)
            sendEncrypted(
                MessageType.MESSAGE_TYPE_PAIRING_COMPLETE,
                PairingComplete(ByteString.of(*finalNoiseHash)),
            )
            val completeMessage = receiveEncrypted()
            val completePayload = completeMessage.payload
            if (completePayload is PairingAbort) throw translateAbort(completePayload)
            val complete = completePayload as? PairingComplete
                ?: throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            val completeHash = complete.transcript_hash.toByteArray()
            try {
                if (!MessageDigest.isEqual(completeHash, finalNoiseHash)) {
                    throw PairingLabException(PairingLabErrorCode.CRYPTO)
                }
            } finally {
                completeHash.fill(0)
            }

            notifyState(listener, PairingLabState.PERSISTING_TRUST)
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
                    throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
                }
                notifyState(listener, PairingLabState.TRUSTED)
            } else {
                remainingMillis()
                val trustedNow = try {
                    trust.lookupTrustedPeer(remoteIdentity.deviceId())
                } catch (_: Exception) {
                    throw PairingLabException(PairingLabErrorCode.TRUST_FAILURE)
                }
                if (trustedNow == null || !trustedNow.equalsKeys(remoteIdentity)) {
                    throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
                }
                notifyState(listener, PairingLabState.RECONNECTED)
            }

            return established
        } finally {
            finalNoiseHash.fill(0)
        }
    }

    private fun sendFrame(
        transport: PairingLabTransport,
        channel: Channel,
        frame: ByteArray,
        timeoutMillis: Long,
    ) {
        if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw PairingLabException(PairingLabErrorCode.PROTOCOL)
        }
        val snapshot = frame.copyOf()
        try {
            transport.send(channel, snapshot, timeoutMillis)
        } catch (error: PairingLabTransportException) {
            throw error
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.TRANSPORT)
        } finally {
            snapshot.fill(0)
        }
    }

    private fun receiveFrame(transport: PairingLabTransport, timeoutMillis: Long): LabTransportFrame? {
        val frame = try {
            transport.receive(timeoutMillis)
        } catch (error: PairingLabTransportException) {
            throw error
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.TRANSPORT)
        }
        if (frame != null && (frame.byteSize !in 1..ProtocolLimits.MAX_FRAME_SIZE)) {
            frame.close()
            throw PairingLabException(PairingLabErrorCode.PROTOCOL)
        }
        return frame
    }

    private fun decodeClear(codec: SessionCodec, frame: LabTransportFrame): DecodedMessage {
        try {
            val data = frame.copyData()
            try {
                return codec.decode(data, frame.channel)
            } catch (_: ProtocolException) {
                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
            } finally {
                data.fill(0)
            }
        } finally {
            frame.close()
        }
    }

    private fun translateAbort(abort: PairingAbort): PairingLabException = when (abort.code) {
        AbortCode.ABORT_CODE_USER_CANCELLED -> PairingLabException(PairingLabErrorCode.CANCELLED)
        AbortCode.ABORT_CODE_EXPIRED -> PairingLabException(PairingLabErrorCode.EXPIRED)
        AbortCode.ABORT_CODE_REJECTED -> PairingLabException(PairingLabErrorCode.REJECTED)
        AbortCode.ABORT_CODE_FAILED,
        AbortCode.ABORT_CODE_UNSPECIFIED -> PairingLabException(PairingLabErrorCode.REMOTE_ABORTED)
    }

    private fun notifyState(listener: PairingLabListener?, state: PairingLabState) {
        try {
            listener?.onState(state)
        } catch (_: Exception) {
            // UI observers cannot change a protocol or committed trust result.
        }
    }

    private fun stateFor(code: PairingLabErrorCode): PairingLabState = when (code) {
        PairingLabErrorCode.EXPIRED -> PairingLabState.EXPIRED
        PairingLabErrorCode.TIMEOUT -> PairingLabState.TIMED_OUT
        PairingLabErrorCode.CANCELLED -> PairingLabState.CANCELLED
        PairingLabErrorCode.REJECTED -> PairingLabState.REJECTED
        else -> PairingLabState.FAILED
    }

    private const val SESSION_ID_SIZE = 16
    private const val INVITE_ID_SIZE = 16
    private const val KEY_SIZE = 32
    private const val HASH_SIZE = 32
    private const val NOISE_SUITE = "Noise_XX_25519_AESGCM_SHA256"
}
