package org.kryptopass.peers

import com.squareup.wire.Message
import com.stonygrey.torann.Transport
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import okio.ByteString
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.DecodedMessage
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode
import org.kryptopass.core.protocol.PairingRole
import org.kryptopass.core.protocol.ProtocolException
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.protocol.v1.MessageType

/** Volatile selected-path metadata, never an authorization decision. */
enum class ConnectionRoute { LOCAL, DIRECT, TURN }
enum class ConnectionFamily { UNKNOWN, IPV4, IPV6, MIXED }
data class ConnectionInfo(val route: ConnectionRoute, val family: ConnectionFamily)

/** A blocking, injectable carrier of already-framed protocol messages. */
interface PairingTransport : AutoCloseable {
    /** Nonblocking observation; returns null when unavailable or closed. */
    fun connectionInfo(): ConnectionInfo? = null

    /** Sends one complete frame. Implementations must enforce the timeout and frame-size limit. */
    @Throws(PairingTransportException::class)
    fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long)

    /** Returns one frame, or null when this receive call times out. */
    @Throws(PairingTransportException::class)
    fun receive(timeoutMillis: Long): TransportFrame?

    /** Permanently cancels and wakes any blocked operation on this link. */
    fun cancel()

    /** Closes the link. Implementations should wake blocked send and receive calls. */
    override fun close()
}

/** A frame received from the carrier, with defensive byte-array access. */
class TransportFrame(channel: Channel, data: ByteArray) : AutoCloseable {
    init {
        if (data.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw PairingTransportException(PairingTransportError.FRAME_TOO_LARGE)
        }
    }

    val channel: Channel = channel
    private val bytes = data.copyOf()

    /** Returns a copy of the complete protobuf envelope or Noise ciphertext. */
    @get:Synchronized
    val data: ByteArray
        get() = bytes.copyOf()

    internal val byteSize: Int
        get() = synchronized(this) { bytes.size }

    internal fun copyData(): ByteArray = synchronized(this) { bytes.copyOf() }

    @Synchronized
    override fun close() {
        bytes.fill(0)
    }

    override fun toString(): String = "TransportFrame(channel=$channel, data=[redacted])"
}

enum class PairingTransportError {
    CLOSED,
    IO,
    FRAME_TOO_LARGE,
    TIMEOUT,
    CANCELLED,
}

/** Transport errors carry no frame contents or peer-provided strings. */
class PairingTransportException(
    val error: PairingTransportError,
) : Exception("Pairing transport error: ${error.name}") {
    override fun toString(): String = "PairingTransportException(${error.name})"
}

/** A locally held identity for this debug pairing module. */
class DeviceIdentity private constructor(private val seedMaterial: ByteArray) : AutoCloseable {
    private var closed = false

    /** Public identity derived from the held signing and Noise static seeds. */
    @Synchronized
    fun publicIdentity(): PublicIdentity {
        ensureOpen()
        return IdentityCrypto.publicIdentity(seedMaterial)
    }

    /** Signs a caller-provided statement with this device's Ed25519 seed. */
    @Synchronized
    fun sign(message: ByteArray): ByteArray {
        ensureOpen()
        val signingSeed = seedMaterial.copyOfRange(ED_SEED_OFFSET, SEED_MATERIAL_SIZE)
        return try {
            IdentityCrypto.sign(signingSeed, message)
        } finally {
            signingSeed.fill(0)
        }
    }

    /** Exports the interoperable KPID record. Callers must store it only inside encrypted storage. */
    @Synchronized
    fun exportRecord(): ByteArray {
        ensureOpen()
        return IdentityCrypto.encodeRecord(seedMaterial)
    }

    @Synchronized
    internal fun staticSeedForNoise(): ByteArray {
        ensureOpen()
        return seedMaterial.copyOfRange(0, SEED_SIZE)
    }

    @Synchronized
    internal fun ensureOpen() {
        if (closed) throw PairingException(PairingErrorCode.CLOSED)
    }

    /** Wipes this instance's owned seed bytes. Library and JVM copies may outlive this call. */
    @Synchronized
    override fun close() {
        if (!closed) {
            seedMaterial.fill(0)
            closed = true
        }
    }

    override fun toString(): String = "DeviceIdentity([redacted])"

    companion object {
        private const val SEED_SIZE = 32
        private const val SEED_MATERIAL_SIZE = 64
        private const val ED_SEED_OFFSET = 32

        /** Generates a new in-memory identity. No private key is persisted. */
        @JvmStatic
        fun generate(): DeviceIdentity = IdentityCrypto.generate()

        /** Decodes the Desktop-compatible KPID record without persisting it. */
        @JvmStatic
        fun decodeRecord(record: ByteArray): DeviceIdentity = IdentityCrypto.decodeRecord(record)

        internal fun takeOwnership(seedMaterial: ByteArray): DeviceIdentity {
            require(seedMaterial.size == SEED_MATERIAL_SIZE)
            return DeviceIdentity(seedMaterial)
        }
    }
}

/** Validated public identity. Accessors return independent byte-array copies. */
class PublicIdentity(
    deviceId: ByteArray,
    signingPublicKey: ByteArray,
    staticPublicKey: ByteArray,
) {
    private val deviceIdBytes: ByteArray = checkedCopy(deviceId, 32, "device_id")
    private val signingKeyBytes: ByteArray = checkedCopy(signingPublicKey, 32, "signing_public_key")
    private val staticKeyBytes: ByteArray = checkedCopy(staticPublicKey, 32, "static_public_key")

    init {
        require(!this.deviceIdBytes.all { it == 0.toByte() }) { "Invalid public identity" }
        require(!this.signingKeyBytes.all { it == 0.toByte() }) { "Invalid public identity" }
        require(!this.staticKeyBytes.all { it == 0.toByte() }) { "Invalid public identity" }
    }

    fun deviceId(): ByteArray = deviceIdBytes.copyOf()
    fun signingPublicKey(): ByteArray = signingKeyBytes.copyOf()
    fun staticPublicKey(): ByteArray = staticKeyBytes.copyOf()

    /** Revalidates the signing and Noise keys before they are used as a trust binding. */
    fun validate() = IdentityCrypto.validatePublicIdentity(this)

    internal fun equalsKeys(other: PublicIdentity): Boolean =
        deviceIdBytes.contentEquals(other.deviceIdBytes) &&
            signingKeyBytes.contentEquals(other.signingKeyBytes) &&
            staticKeyBytes.contentEquals(other.staticKeyBytes)

    override fun equals(other: Any?): Boolean = other is PublicIdentity && equalsKeys(other)

    override fun hashCode(): Int =
        31 * (31 * deviceIdBytes.contentHashCode() + signingKeyBytes.contentHashCode()) +
            staticKeyBytes.contentHashCode()

    override fun toString(): String = "PublicIdentity(deviceId=[redacted], keys=[redacted])"

    companion object {
        private fun checkedCopy(value: ByteArray, size: Int, field: String): ByteArray {
            require(value.size == size) { "Invalid $field length" }
            return value.copyOf()
        }

        internal fun create(signingPublicKey: ByteArray, staticPublicKey: ByteArray): PublicIdentity {
            val deviceId = IdentityCrypto.deviceId(signingPublicKey)
            return try {
                PublicIdentity(deviceId, signingPublicKey, staticPublicKey)
            } finally {
                deviceId.fill(0)
            }
        }
    }
}

/** Caller-owned, profile-bound trust persistence boundary. */
interface TrustRepository {
    /** Returns the local profile's device id as a copy. */
    fun localDeviceId(): ByteArray

    /** Returns the exact trusted public identity, or null for unknown/revoked peers. */
    fun lookupTrustedPeer(deviceId: ByteArray): PublicIdentity?

    /** Atomically commits a pairing trust record. Never call before the readiness exchange. */
    fun commitTrustedPeer(peer: PublicIdentity)
}

/** The local human's independent decision for the displayed SAS. */
enum class LocalDecision {
    ACCEPT,
    REJECT,
    CANCEL,
}

/** May complete asynchronously while the engine continues reading authenticated peer aborts. */
fun interface LocalApproval {
    fun requestApproval(sas: List<SasEmoji>): CompletionStage<LocalDecision>
}

/** Cancellation for a single running session. */
class PairingCancellation {
    @Volatile
    private var cancelled = false
    @Volatile
    private var transport: PairingTransport? = null

    fun cancel() {
        cancelled = true
        try {
            transport?.cancel()
        } catch (_: Exception) {
            // The operation still observes the cancellation flag.
        }
    }

    val isCancelled: Boolean
        get() = cancelled

    internal fun attach(value: PairingTransport) {
        transport = value
        if (cancelled) {
            try {
                value.cancel()
            } catch (_: Exception) {
                // The operation still sees the cancellation flag.
            }
        }
    }

    internal fun detach(value: PairingTransport) {
        if (transport === value) transport = null
    }
}

/** Safe state notification; it contains no peer-controlled text or key material. */
enum class PairingState {
    IDLE,
    INVITATION_READY,
    CONNECTING,
    NOISE_HANDSHAKE,
    IDENTITY_BINDING,
    AWAITING_LOCAL_APPROVAL,
    CONFIRMATION_EXCHANGE,
    PERSISTING_TRUST,
    TRUSTED,
    RECONNECTED,
    REJECTED,
    CANCELLED,
    EXPIRED,
    TIMED_OUT,
    FAILED,
    CLOSED,
}

fun interface PairingListener {
    fun onState(state: PairingState)
}

enum class PairingErrorCode {
    INVALID_INPUT,
    EXPIRED,
    CANCELLED,
    REJECTED,
    LOCAL_APPROVAL_FAILED,
    TIMEOUT,
    TRANSPORT,
    PROTOCOL,
    CRYPTO,
    IDENTITY_MISMATCH,
    TRUST_FAILURE,
    REMOTE_ABORTED,
    CLOSED,
}

/** Redacted failure category for pairing operations. */
class PairingException(
    val code: PairingErrorCode,
) : Exception("Pairing operation failed: ${code.name}") {
    override fun toString(): String = "PairingException(${code.name})"
}

/** Authenticated, open Noise session. It owns the carrier until closed. */
class EstablishedSession internal constructor(
    val peer: PublicIdentity,
    val mode: PairingMode,
    sas: List<SasEmoji>?,
    private val transport: PairingTransport,
    private val noise: Transport,
    private val codec: SessionCodec,
    localDeviceId: ByteArray,
) : AutoCloseable {
    private val sasItems = sas?.toList()
    private val localDeviceIdBytes = localDeviceId.copyOf()
    private val cryptoLock = Any()
    private val sendLock = Any()
    private val closed = AtomicBoolean(false)

    /** SAS shown during pairing; null for reconnect. */
    val sas: List<SasEmoji>?
        get() = sasItems?.toList()

    val isClosed: Boolean
        get() = closed.get()

    /** No key material or protocol counters are exposed through diagnostics. */
    fun connectionInfo(): ConnectionInfo? = if (closed.get()) null else transport.connectionInfo()


    /** Returns a defensive copy of the authenticated local device id. */
    fun localDeviceId(): ByteArray = synchronized(cryptoLock) {
        ensureOpen()
        localDeviceIdBytes.copyOf()
    }

    /** Encodes and sends one authenticated control message using the pairing session counters. */
    fun sendMessage(
        type: MessageType,
        payload: Message<*, *>,
        timeoutMillis: Long = DEFAULT_SESSION_IO_TIMEOUT_MILLIS,
    ) {
        if (timeoutMillis !in 1..PairingClient.MAX_TIMEOUT_MILLIS) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        try {
            synchronized(sendLock) {
                val ciphertext = synchronized(cryptoLock) {
                    ensureOpen()
                    val plaintext = try {
                        codec.encode(type, payload)
                    } catch (_: ProtocolException) {
                        throw PairingException(PairingErrorCode.PROTOCOL)
                    }
                    try {
                        if (plaintext.size > PairingClient.MAX_NOISE_PLAINTEXT_SIZE) {
                            throw PairingException(PairingErrorCode.PROTOCOL)
                        }
                        noise.writeMessage(plaintext)
                    } catch (error: PairingException) {
                        throw error
                    } catch (_: Exception) {
                        throw PairingException(PairingErrorCode.CRYPTO)
                    } finally {
                        plaintext.fill(0)
                    }
                }
                try {
                    if (ciphertext.isEmpty() || ciphertext.size > PairingClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                        throw PairingException(PairingErrorCode.PROTOCOL)
                    }
                    ensureOpen()
                    transport.send(SessionCodec.channelForType(type), ciphertext, timeoutMillis)
                } catch (error: PairingException) {
                    throw error
                } catch (error: PairingTransportException) {
                    throw error
                } catch (_: Exception) {
                    throw PairingException(PairingErrorCode.TRANSPORT)
                } finally {
                    ciphertext.fill(0)
                }
            }
        } catch (error: Exception) {
            finishClose(cancelCarrier = true)
            throw error
        }
    }

    /** Receives one authenticated protocol message, or null when the bounded wait expires. */
    fun receiveMessage(timeoutMillis: Long): DecodedMessage? {
        if (timeoutMillis !in 0..PairingClient.MAX_TIMEOUT_MILLIS) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        return try {
            ensureOpen()
            val frame = try {
                transport.receive(timeoutMillis)
            } catch (error: PairingTransportException) {
                throw error
            } catch (_: Exception) {
                throw PairingException(PairingErrorCode.TRANSPORT)
            } ?: return null
            try {
                if (frame.byteSize !in 16..PairingClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                    throw PairingException(PairingErrorCode.PROTOCOL)
                }
                val ciphertext = frame.copyData()
                try {
                    synchronized(cryptoLock) {
                        ensureOpen()
                        val plaintext = try {
                            noise.readMessage(ciphertext)
                        } catch (_: Exception) {
                            throw PairingException(PairingErrorCode.CRYPTO)
                        }
                        try {
                            if (plaintext.size > PairingClient.MAX_NOISE_PLAINTEXT_SIZE) {
                                throw PairingException(PairingErrorCode.PROTOCOL)
                            }
                            try {
                                codec.decode(plaintext, frame.channel)
                            } catch (_: ProtocolException) {
                                throw PairingException(PairingErrorCode.PROTOCOL)
                            }
                        } finally {
                            plaintext.fill(0)
                        }
                    }
                } finally {
                    ciphertext.fill(0)
                }
            } finally {
                frame.close()
            }
        } catch (error: Exception) {
            finishClose(cancelCarrier = true)
            throw error
        }
    }

    override fun close() {
        finishClose(cancelCarrier = false)
    }

    private fun finishClose(cancelCarrier: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        if (cancelCarrier) {
            try {
                // Poisoned sessions cancel the carrier before local cryptographic cleanup.
                transport.cancel()
            } catch (_: Exception) {
                // Continue best-effort cleanup.
            }
        }
        synchronized(cryptoLock) {
            localDeviceIdBytes.fill(0)
            try {
                noise.close()
            } catch (_: Exception) {
                // Closing cannot change a completed trust decision.
            }
        }
        try {
            // Normal close lets the carrier flush a queued authenticated close frame before teardown.
            transport.close()
        } catch (_: Exception) {
            // Continue best-effort cleanup.
        }
    }

    private fun ensureOpen() {
        if (closed.get()) throw PairingException(PairingErrorCode.CLOSED)
    }

    override fun toString(): String = "EstablishedSession(mode=$mode, peer=$peer, closed=$closed)"

    companion object {
        const val DEFAULT_SESSION_IO_TIMEOUT_MILLIS: Long = 3_000
    }
}

/**
 * An invitation this device issued, for one pairing attempt. Its token lives only in this process's
 * memory, so spending it here is what makes it single-use: after a restart nobody can answer it.
 */
class HostedInvitation private constructor(val invitation: PairingInvitation) : AutoCloseable {
    private val spent = AtomicBoolean(false)

    /** True the first time only; every later attempt must be refused. */
    internal fun consume(): Boolean = spent.compareAndSet(false, true)

    override fun close() = invitation.close()

    override fun toString(): String = "HostedInvitation([redacted])"

    companion object {
        /** A fresh invitation valid for [lifetimeMillis], at most ten minutes. */
        fun issue(lifetimeMillis: Long, nowMillis: Long = System.currentTimeMillis()): HostedInvitation {
            require(lifetimeMillis in 1..MAX_LIFETIME_MILLIS) { "invitation_lifetime" }
            val random = java.security.SecureRandom()
            val inviteId = ByteArray(16).also(random::nextBytes)
            val token = ByteArray(32).also(random::nextBytes)
            try {
                return HostedInvitation(
                    PairingInvitation.create(inviteId, token, (nowMillis + lifetimeMillis).toULong()),
                )
            } finally {
                inviteId.fill(0)
                token.fill(0)
            }
        }

        private const val MAX_LIFETIME_MILLIS = 10 * 60 * 1000L
    }
}

/** Synchronous, bounded pairing API intended to run on a worker thread. */
class PairingClient(private val identity: DeviceIdentity) {
    /** Accepts one device answering [hosted]. This endpoint is Noise XX responder. */
    fun hostPairing(
        hosted: HostedInvitation,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        approval: LocalApproval,
        cancellation: PairingCancellation,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        listener: PairingListener? = null,
    ): EstablishedSession = PairingRunner.run(
        identity = identity,
        mode = PairingMode.PAIRING,
        invitation = hosted.invitation,
        expectedPeer = null,
        sessionId = sessionId,
        transport = transport,
        trust = trust,
        approval = approval,
        cancellation = cancellation,
        timeoutMillis = timeoutMillis,
        listener = listener,
        role = PairingRole.RESPONDER,
        hosted = hosted,
    )

    /** Accepts an exact, already trusted peer reconnecting to this device. */
    fun hostReconnect(
        expectedPeer: PublicIdentity,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        cancellation: PairingCancellation,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        listener: PairingListener? = null,
    ): EstablishedSession = PairingRunner.run(
        identity = identity,
        mode = PairingMode.RECONNECT,
        invitation = null,
        expectedPeer = expectedPeer,
        sessionId = sessionId,
        transport = transport,
        trust = trust,
        approval = null,
        cancellation = cancellation,
        timeoutMillis = timeoutMillis,
        listener = listener,
        role = PairingRole.RESPONDER,
    )


    /** Pairs using an out-of-band invitation. This endpoint is Noise XX initiator. */
    fun pair(
        invitation: PairingInvitation,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        approval: LocalApproval,
        cancellation: PairingCancellation,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        listener: PairingListener? = null,
    ): EstablishedSession = runSession(
        PairingMode.PAIRING,
        invitation,
        null,
        sessionId,
        transport,
        trust,
        approval,
        cancellation,
        timeoutMillis,
        listener,
    )

    /** Reauthenticates an exact, already trusted peer without SAS or trust repair. */
    fun reconnect(
        expectedPeer: PublicIdentity,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        cancellation: PairingCancellation,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        listener: PairingListener? = null,
    ): EstablishedSession = runSession(
        PairingMode.RECONNECT,
        null,
        expectedPeer,
        sessionId,
        transport,
        trust,
        null,
        cancellation,
        timeoutMillis,
        listener,
    )

    private fun runSession(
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
    ): EstablishedSession = PairingRunner.run(
        identity = identity,
        mode = mode,
        invitation = invitation,
        expectedPeer = expectedPeer,
        sessionId = sessionId,
        transport = transport,
        trust = trust,
        approval = approval,
        cancellation = cancellation,
        timeoutMillis = timeoutMillis,
        listener = listener,
    )

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 120_000
        const val MAX_TIMEOUT_MILLIS: Long = 86_400_000
        const val MAX_NOISE_HANDSHAKE_MESSAGE_SIZE: Int = 1_024
        const val MAX_NOISE_CIPHERTEXT_SIZE: Int = 65_535
        const val MAX_NOISE_PLAINTEXT_SIZE: Int = 65_519
    }
}

private const val SEED_SIZE = 32
private const val SEED_MATERIAL_SIZE = 64
