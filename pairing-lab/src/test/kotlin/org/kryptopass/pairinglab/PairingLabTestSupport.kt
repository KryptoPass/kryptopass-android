package org.kryptopass.pairinglab

import com.squareup.wire.Message
import com.stonygrey.torann.NoiseProtocol
import com.stonygrey.torann.Transport
import java.util.ArrayDeque
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import okio.ByteString
import kotlin.concurrent.withLock
import org.kryptopass.core.protocol.CanonicalContext
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.PairingCrypto
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode
import org.kryptopass.core.protocol.PairingRole
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.Envelope
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.NoiseHandshake
import org.kryptopass.protocol.v1.PairingAbort
import org.kryptopass.protocol.v1.PairingComplete
import org.kryptopass.protocol.v1.PairingConfirmation
import org.kryptopass.protocol.v1.PairingHello
import org.kryptopass.protocol.v1.PairingIdentity

/**
 * Test-only bounded in-memory carrier. `close` drains accepted frames before EOF; `cancel` prevents new
 * sends and wakes blocked calls with CANCELLED while allowing already accepted frames to drain. This
 * fixture contract does not assert delivery guarantees for a production carrier.
 */
internal class LabMemoryLink private constructor(
    private val capacity: Int,
) {
    private sealed interface Item {
        data class Frame(val channel: Channel, val bytes: ByteArray) : Item
    }

    private enum class State { OPEN, CLOSED, CANCELLED }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val waiterStateChanged = lock.newCondition()
    private val leftToRight = ArrayDeque<Item>(capacity)
    private val rightToLeft = ArrayDeque<Item>(capacity)
    private var state = State.OPEN
    private var leftSendWaiters = 0
    private var rightSendWaiters = 0
    private var leftReceiveWaiters = 0
    private var rightReceiveWaiters = 0

    val left: PairingLabTransport = Endpoint(fromLeft = true)
    val right: PairingLabTransport = Endpoint(fromLeft = false)

    private inner class Endpoint(private val fromLeft: Boolean) : PairingLabTransport {
        override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
            if (frame.isEmpty() || frame.size > MAX_FRAME_BYTES) {
                throw PairingLabTransportException(PairingLabTransportError.FRAME_TOO_LARGE)
            }

            val bytes = frame.copyOf()
            val outgoing = if (fromLeft) leftToRight else rightToLeft
            var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(0))
            lock.withLock {
                while (state == State.OPEN && outgoing.size >= capacity) {
                    if (remainingNanos <= 0) {
                        bytes.fill(0)
                        throw PairingLabTransportException(PairingLabTransportError.TIMEOUT)
                    }
                    val waitStarted = System.nanoTime()
                    incrementSendWaiters(fromLeft)
                    try {
                        waitForChange(remainingNanos)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        bytes.fill(0)
                        throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                    } finally {
                        decrementSendWaiters(fromLeft)
                    }
                    remainingNanos = remainingAfterWait(remainingNanos, waitStarted)
                }

                if (state != State.OPEN) {
                    bytes.fill(0)
                    throw terminalError()
                }
                outgoing.addLast(Item.Frame(channel, bytes))
                // A successful send is accepted. A later close must not revoke it.
                changed.signalAll()
            }
        }

        override fun receive(timeoutMillis: Long): LabTransportFrame? {
            val incoming = if (fromLeft) rightToLeft else leftToRight
            var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(0))
            lock.withLock {
                while (true) {
                    val item = incoming.pollFirst()
                    if (item != null) {
                        changed.signalAll()
                        return when (item) {
                            is Item.Frame -> try {
                                LabTransportFrame(item.channel, item.bytes)
                            } finally {
                                item.bytes.fill(0)
                            }
                        }
                    }
                    if (state != State.OPEN) throw terminalError()
                    if (remainingNanos <= 0) return null

                    val waitStarted = System.nanoTime()
                    incrementReceiveWaiters(fromLeft)
                    try {
                        waitForChange(remainingNanos)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                    } finally {
                        decrementReceiveWaiters(fromLeft)
                    }
                    remainingNanos = remainingAfterWait(remainingNanos, waitStarted)
                }
            }
        }

        override fun cancel() = cancelBoth()

        override fun close() = closeBoth()
    }

    private fun closeBoth() {
        lock.withLock {
            if (state == State.OPEN) state = State.CLOSED
            changed.signalAll()
        }
    }

    private fun cancelBoth() {
        lock.withLock {
            // Stop new sends now, then expose already accepted complete frames before CANCELLED.
            state = State.CANCELLED
            changed.signalAll()
        }
    }

    private fun terminalError() = PairingLabTransportException(
        if (state == State.CANCELLED) PairingLabTransportError.CANCELLED else PairingLabTransportError.CLOSED,
    )

    private fun waitForChange(remainingNanos: Long) {
        changed.awaitNanos(remainingNanos)
    }

    private fun remainingAfterWait(remainingNanos: Long, waitStarted: Long): Long {
        val elapsed = (System.nanoTime() - waitStarted).coerceAtLeast(0)
        return (remainingNanos - elapsed).coerceAtLeast(0)
    }

    private fun incrementSendWaiters(fromLeft: Boolean) {
        if (fromLeft) leftSendWaiters++ else rightSendWaiters++
        waiterStateChanged.signalAll()
    }

    private fun decrementSendWaiters(fromLeft: Boolean) {
        if (fromLeft) leftSendWaiters-- else rightSendWaiters--
        waiterStateChanged.signalAll()
    }

    private fun incrementReceiveWaiters(onLeft: Boolean) {
        if (onLeft) leftReceiveWaiters++ else rightReceiveWaiters++
        waiterStateChanged.signalAll()
    }

    private fun decrementReceiveWaiters(onLeft: Boolean) {
        if (onLeft) leftReceiveWaiters-- else rightReceiveWaiters--
        waiterStateChanged.signalAll()
    }

    internal fun awaitWaitingSenders(fromLeft: Boolean, count: Int = 1, timeoutMillis: Long): Boolean =
        awaitWaiter(timeoutMillis) { (if (fromLeft) leftSendWaiters else rightSendWaiters) >= count }

    internal fun awaitWaitingReceivers(onLeft: Boolean, count: Int = 1, timeoutMillis: Long): Boolean =
        awaitWaiter(timeoutMillis) { (if (onLeft) leftReceiveWaiters else rightReceiveWaiters) >= count }

    private fun awaitWaiter(timeoutMillis: Long, ready: () -> Boolean): Boolean {
        var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMillis.coerceAtLeast(0))
        lock.withLock {
            while (!ready()) {
                if (remainingNanos <= 0) return false
                val waitStarted = System.nanoTime()
                try {
                    waiterStateChanged.awaitNanos(remainingNanos)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
                remainingNanos = remainingAfterWait(remainingNanos, waitStarted)
            }
            return true
        }
    }

    companion object {
        const val MAX_FRAME_BYTES = 64 * 1024

        fun pair(capacity: Int = 8): LabMemoryLink {
            require(capacity in 1..64)
            return LabMemoryLink(capacity)
        }
    }
}

internal enum class PeerFault {
    NONE,
    CORRUPT_NOISE_MESSAGE_2,
    SUBSTITUTE_NOISE_SIGNING_KEY,
    INVALID_IDENTITY_PROOF,
    CORRUPT_IDENTITY_CIPHERTEXT,
}

internal data class PeerResult(
    val sas: List<SasEmoji>?,
    val clientConfirmed: Boolean,
    val completed: Boolean,
    val failure: Throwable? = null,
)

/** Test-only Noise XX responder. It uses Torann for Noise and the shared codec for all wire frames. */
internal class PairingLabTestResponder(
    private val identity: LabIdentity,
    private val invitation: PairingInvitation?,
    private val sessionId: ByteArray,
    private val transport: PairingLabTransport,
    private val mode: PairingMode = PairingMode.PAIRING,
    private val fault: PeerFault = PeerFault.NONE,
    private val confirmationAccepted: Boolean = true,
    private val remoteAbortBeforeConfirmation: Boolean = false,
    private val holdBeforeComplete: CountDownLatch? = null,
    private val confirmationCapture: Capture<ByteArray>? = null,
    private val confirmationReplay: ByteArray? = null,
    private val completionSent: CountDownLatch = CountDownLatch(0),
) : Runnable {
    val finished = CompletableFuture<PeerResult>()
    val sasSeen = CompletableFuture<List<SasEmoji>?>()
    val remoteConfirmationSent = CountDownLatch(1)
    val clientConfirmationSeen = CountDownLatch(1)
    val firstCompleteSeen = CountDownLatch(1)
    private val codec = SessionCodec(sessionId)
    private var sendOrdinal = 0

    override fun run() {
        try {
            val result = execute().also { sasSeen.complete(it.sas) }
            finished.complete(result)
            if (!result.completed) transport.close()
        } catch (error: Throwable) {
            sasSeen.complete(null)
            finished.complete(PeerResult(null, false, false, error))
            transport.close()
        }
    }

    private fun execute(): PeerResult {
        val hello = receiveClear()
        val helloPayload = hello.payload as? PairingHello ?: fail("expected PairingHello")
        val expectedHelloId = if (mode == PairingMode.PAIRING) {
            invitation?.inviteId() ?: fail("missing invitation")
        } else {
            sessionId
        }
        if (!helloPayload.invite_id.toByteArray().contentEquals(expectedHelloId)) fail("hello mismatch")

        val protocol = NoiseProtocol.parse("Noise_XX_25519_AESGCM_SHA256")
        val staticSeed = identity.staticSeedForNoise()
        val localStatic = protocol.createKeyPair(staticSeed)
        val prologue = PairingCrypto.buildPrologue(mode, sessionId, invitation)
        val prologueBytes = prologue.copyForProtocolUse()
        val handshake = protocol.createHandshake(false, prologueBytes, localStatic)
        var noiseTransport: Transport? = null
        var context: CanonicalContext? = null
        var noiseHash: ByteArray? = null
        try {
            val first = receiveClear()
            val firstPayload = first.payload as? NoiseHandshake ?: fail("expected Noise message 1")
            if (firstPayload.step != 1) fail("Noise message 1 step mismatch")
            val firstRead = handshake.readMessage(firstPayload.handshake_message.toByteArray())
            if (firstRead.payload.isNotEmpty()) fail("Noise message 1 payload must be empty")

            var localEd = identity.publicIdentity().signingPublicKey()
            if (fault == PeerFault.SUBSTITUTE_NOISE_SIGNING_KEY) {
                localEd = localEd.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
            }
            val secondWrite = handshake.writeMessage(localEd)
            val second = NoiseHandshake(step = 2, handshake_message = ByteString.of(*secondWrite.message))
            sendClear(MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE, second)

            val third = receiveClear()
            val thirdPayload = third.payload as? NoiseHandshake ?: fail("expected Noise message 3")
            if (thirdPayload.step != 3) fail("Noise message 3 step mismatch")
            val thirdRead = handshake.readMessage(thirdPayload.handshake_message.toByteArray())
            if (thirdRead.payload.size != 32) fail("initiator Ed25519 key missing from XX message 3")
            val initiatorEd = thirdRead.payload
            val responderStatic = identity.publicIdentity().staticPublicKey()
            val initiatorStatic = handshake.remoteStaticPublicKey ?: fail("initiator static key missing")
            noiseHash = thirdRead.handshakeHash
            noiseTransport = thirdRead.transport
            context = PairingCrypto.canonicalContext(
                mode = mode,
                sessionId = sessionId,
                invitation = invitation,
                finalNoiseHash = checkNotNull(noiseHash),
                staticInitiator = initiatorStatic,
                staticResponder = responderStatic,
                signingInitiator = initiatorEd,
                signingResponder = localEd,
            )

            val incomingIdentity = receiveEncrypted(checkNotNull(noiseTransport)) as? PairingIdentity
                ?: fail("expected initiator PairingIdentity")
            val initiatorPublic = LabPublicIdentity(
                incomingIdentity.device_id.toByteArray(),
                incomingIdentity.signing_public_key.toByteArray(),
                initiatorStatic,
            )
            if (!initiatorPublic.signingPublicKey().contentEquals(initiatorEd) ||
                !incomingIdentity.transcript_hash.toByteArray().contentEquals(noiseHash)
            ) fail("initiator identity did not match Noise")
            val initiatorProofMessage = checkNotNull(context).proofMessage(PairingRole.INITIATOR)
            if (!IdentityCrypto.verify(initiatorEd, initiatorProofMessage, incomingIdentity.proof.toByteArray())) {
                fail("initiator proof invalid")
            }

            val responderPublic = identity.publicIdentity()
            val responderProofMessage = checkNotNull(context).proofMessage(PairingRole.RESPONDER)
            val proof = identity.sign(responderProofMessage)
            if (fault == PeerFault.INVALID_IDENTITY_PROOF) proof[0] = (proof[0].toInt() xor 1).toByte()
            val response = PairingIdentity(
                device_id = ByteString.of(*responderPublic.deviceId()),
                signing_public_key = ByteString.of(*responderPublic.signingPublicKey()),
                transcript_hash = ByteString.of(*checkNotNull(noiseHash)),
                proof = ByteString.of(*proof),
            )
            sendEncrypted(checkNotNull(noiseTransport), MessageType.MESSAGE_TYPE_PAIRING_IDENTITY, response)

            val sas = if (mode == PairingMode.PAIRING) PairingCrypto.deriveSas(checkNotNull(context)) else null
            sasSeen.complete(sas)
            if (mode == PairingMode.PAIRING) {
                if (remoteAbortBeforeConfirmation) {
                    sendEncrypted(
                        checkNotNull(noiseTransport),
                        MessageType.MESSAGE_TYPE_PAIRING_ABORT,
                        PairingAbort(code = AbortCode.ABORT_CODE_USER_CANCELLED),
                    )
                    return PeerResult(sas, false, false)
                }

                val confirmation = PairingConfirmation(
                    transcript_hash = ByteString.of(*checkNotNull(noiseHash)),
                    accepted = confirmationAccepted,
                )
                if (confirmationReplay != null) {
                    sendRawEncryptedCiphertext(confirmationReplay)
                } else {
                    sendEncrypted(checkNotNull(noiseTransport), MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION, confirmation)
                }
                remoteConfirmationSent.countDown()
                if (!confirmationAccepted) return PeerResult(sas, false, false)

                val clientConfirmation = receiveEncrypted(checkNotNull(noiseTransport)) as? PairingConfirmation
                    ?: fail("expected initiator PairingConfirmation")
                if (!clientConfirmation.transcript_hash.toByteArray().contentEquals(noiseHash)) {
                    fail("initiator confirmation transcript mismatch")
                }
                clientConfirmationSeen.countDown()
                if (!clientConfirmation.accepted) return PeerResult(sas, false, false)
            }

            val firstComplete = receiveEncrypted(checkNotNull(noiseTransport)) as? PairingComplete
                ?: fail("expected initiator PairingComplete")
            if (!firstComplete.transcript_hash.toByteArray().contentEquals(noiseHash)) {
                fail("initiator completion transcript mismatch")
            }
            firstCompleteSeen.countDown()
            holdBeforeComplete?.await(10, TimeUnit.SECONDS)
            val finalComplete = PairingComplete(transcript_hash = ByteString.of(*checkNotNull(noiseHash)))
            sendEncrypted(checkNotNull(noiseTransport), MessageType.MESSAGE_TYPE_PAIRING_COMPLETE, finalComplete)
            completionSent.countDown()
            return PeerResult(sas, mode != PairingMode.PAIRING || confirmationAccepted, true)
        } finally {
            noiseTransport?.close()
            handshake.close()
            localStatic.close()
            staticSeed.fill(0)
            prologueBytes.fill(0)
            prologue.close()
            noiseHash?.fill(0)
            context?.encode()?.fill(0)
        }
    }

    private fun receiveClear(): org.kryptopass.core.protocol.DecodedMessage {
        val frame = transport.receive(TIMEOUT_MILLIS) ?: throw PairingLabTransportException(PairingLabTransportError.TIMEOUT)
        return codec.decode(frame.data, frame.channel)
    }

    private fun sendClear(type: MessageType, payload: Message<*, *>) {
        var bytes = codec.encode(type, payload)
        if (fault == PeerFault.CORRUPT_NOISE_MESSAGE_2 &&
            type == MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE && payload is NoiseHandshake && payload.step == 2
        ) {
            val envelope = Envelope.ADAPTER.decode(bytes)
            val noise = NoiseHandshake.ADAPTER.decode(envelope.payload.toByteArray())
            val handshake = noise.handshake_message.toByteArray().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
            bytes = envelope.copy(
                payload = ByteString.of(*NoiseHandshake.ADAPTER.encode(noise.copy(handshake_message = ByteString.of(*handshake)))),
            ).encode()
        }
        sendRaw(Channel.CONTROL, bytes)
    }

    private fun receiveEncrypted(noise: Transport): Message<*, *> {
        val frame = transport.receive(TIMEOUT_MILLIS) ?: throw PairingLabTransportException(PairingLabTransportError.TIMEOUT)
        if (frame.channel != Channel.CONTROL) fail("encrypted frame on wrong lane")
        val plaintext = noise.readMessage(frame.data)
        return codec.decode(plaintext, Channel.CONTROL).payload
    }

    private fun sendEncrypted(noise: Transport, type: MessageType, payload: Message<*, *>) {
        val plaintext = codec.encode(type, payload)
        val ciphertext = noise.writeMessage(plaintext)
        sendOrdinal += 1
        var outgoing = ciphertext
        if (fault == PeerFault.CORRUPT_IDENTITY_CIPHERTEXT &&
            type == MessageType.MESSAGE_TYPE_PAIRING_IDENTITY
        ) {
            outgoing = ciphertext.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        }
        if (type == MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION && confirmationCapture != null) {
            confirmationCapture.value = ciphertext.copyOf()
        }
        sendRaw(Channel.CONTROL, outgoing)
    }

    private fun sendRawEncryptedCiphertext(ciphertext: ByteArray) {
        sendOrdinal += 1
        sendRaw(Channel.CONTROL, ciphertext)
    }

    private fun sendRaw(channel: Channel, bytes: ByteArray) {
        transport.send(channel, bytes, TIMEOUT_MILLIS)
    }

    private fun fail(reason: String): Nothing = error("test responder: $reason")

    companion object {
        const val TIMEOUT_MILLIS = 3_000L
    }
}

internal class Capture<T>(@Volatile var value: T? = null)

internal class MemoryTrustRepository(
    localIdentity: LabIdentity,
    private val failCommit: Boolean = false,
) : TrustRepository {
    private val localId = localIdentity.publicIdentity().deviceId()
    private val peers = linkedMapOf<String, LabPublicIdentity>()
    private val commits = AtomicInteger()

    override fun localDeviceId(): ByteArray = localId.copyOf()

    @Synchronized
    override fun lookupTrustedPeer(deviceId: ByteArray): LabPublicIdentity? = peers[deviceId.key()]

    @Synchronized
    override fun commitTrustedPeer(peer: LabPublicIdentity) {
        commits.incrementAndGet()
        if (failCommit) throw IllegalStateException("injected trust persistence failure")
        peers[peer.deviceId().key()] = peer
    }

    @Synchronized
    fun seed(peer: LabPublicIdentity) {
        peers[peer.deviceId().key()] = peer
    }

    fun commitCount(): Int = commits.get()

    @Synchronized
    fun allPeers(): List<LabPublicIdentity> = peers.values.toList()
}

private fun ByteArray.key(): String = joinToString(separator = "") { "%02x".format(it) }
