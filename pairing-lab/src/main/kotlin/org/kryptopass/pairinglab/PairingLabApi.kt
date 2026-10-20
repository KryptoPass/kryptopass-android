package org.kryptopass.pairinglab

import com.squareup.wire.Message
import com.stonygrey.torann.Transport
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import okio.ByteString
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.DecodedMessage
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode
import org.kryptopass.core.protocol.ProtocolException
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.protocol.v1.MessageType

/** Volatile selected-path metadata, never an authorization decision. */
enum class LabConnectionRoute { LOCAL, DIRECT, TURN }
enum class LabConnectionFamily { UNKNOWN, IPV4, IPV6, MIXED }
data class LabConnectionInfo(val route: LabConnectionRoute, val family: LabConnectionFamily)

/** A blocking, injectable carrier of already-framed protocol messages. */
interface PairingLabTransport : AutoCloseable {
    /** Nonblocking observation; returns null when unavailable or closed. */
    fun connectionInfo(): LabConnectionInfo? = null

    /** Sends one complete frame. Implementations must enforce the timeout and frame-size limit. */
    @Throws(PairingLabTransportException::class)
    fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long)

    /** Returns one frame, or null when this receive call times out. */
    @Throws(PairingLabTransportException::class)
    fun receive(timeoutMillis: Long): LabTransportFrame?

    /** Permanently cancels and wakes any blocked operation on this link. */
    fun cancel()

    /** Closes the link. Implementations should wake blocked send and receive calls. */
    override fun close()
}

/** A frame received from the carrier, with defensive byte-array access. */
class LabTransportFrame(channel: Channel, data: ByteArray) : AutoCloseable {
    init {
        if (data.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw PairingLabTransportException(PairingLabTransportError.FRAME_TOO_LARGE)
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

    override fun toString(): String = "LabTransportFrame(channel=$channel, data=[redacted])"
}

enum class PairingLabTransportError {
    CLOSED,
    IO,
    FRAME_TOO_LARGE,
    TIMEOUT,
    CANCELLED,
}

/** Transport errors carry no frame contents or peer-provided strings. */
class PairingLabTransportException(
    val error: PairingLabTransportError,
) : Exception("Pairing transport error: ${error.name}") {
    override fun toString(): String = "PairingLabTransportException(${error.name})"
}

/** A locally held identity for this debug pairing module. */
class LabIdentity private constructor(private val seedMaterial: ByteArray) : AutoCloseable {
    private var closed = false

    /** Public identity derived from the held signing and Noise static seeds. */
    @Synchronized
    fun publicIdentity(): LabPublicIdentity {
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
        if (closed) throw PairingLabException(PairingLabErrorCode.CLOSED)
    }

    /** Wipes this instance's owned seed bytes. Library and JVM copies may outlive this call. */
    @Synchronized
    override fun close() {
        if (!closed) {
            seedMaterial.fill(0)
            closed = true
        }
    }

    override fun toString(): String = "LabIdentity([redacted])"

    companion object {
        private const val SEED_SIZE = 32
        private const val SEED_MATERIAL_SIZE = 64
        private const val ED_SEED_OFFSET = 32

        /** Generates a new in-memory identity. No private key is persisted. */
        @JvmStatic
        fun generate(): LabIdentity = IdentityCrypto.generate()

        /** Decodes the Desktop-compatible KPID record without persisting it. */
        @JvmStatic
        fun decodeRecord(record: ByteArray): LabIdentity = IdentityCrypto.decodeRecord(record)

        internal fun takeOwnership(seedMaterial: ByteArray): LabIdentity {
            require(seedMaterial.size == SEED_MATERIAL_SIZE)
            return LabIdentity(seedMaterial)
        }
    }
}

/** Validated public identity. Accessors return independent byte-array copies. */
class LabPublicIdentity(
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

    internal fun equalsKeys(other: LabPublicIdentity): Boolean =
        deviceIdBytes.contentEquals(other.deviceIdBytes) &&
            signingKeyBytes.contentEquals(other.signingKeyBytes) &&
            staticKeyBytes.contentEquals(other.staticKeyBytes)

    override fun equals(other: Any?): Boolean = other is LabPublicIdentity && equalsKeys(other)

    override fun hashCode(): Int =
        31 * (31 * deviceIdBytes.contentHashCode() + signingKeyBytes.contentHashCode()) +
            staticKeyBytes.contentHashCode()

    override fun toString(): String = "LabPublicIdentity(deviceId=[redacted], keys=[redacted])"

    companion object {
        private fun checkedCopy(value: ByteArray, size: Int, field: String): ByteArray {
            require(value.size == size) { "Invalid $field length" }
            return value.copyOf()
        }

        internal fun create(signingPublicKey: ByteArray, staticPublicKey: ByteArray): LabPublicIdentity {
            val deviceId = IdentityCrypto.deviceId(signingPublicKey)
            return try {
                LabPublicIdentity(deviceId, signingPublicKey, staticPublicKey)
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
    fun lookupTrustedPeer(deviceId: ByteArray): LabPublicIdentity?

    /** Atomically commits a pairing trust record. Never call before the readiness exchange. */
    fun commitTrustedPeer(peer: LabPublicIdentity)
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
class PairingLabCancellation {
    @Volatile
    private var cancelled = false
    @Volatile
    private var transport: PairingLabTransport? = null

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

    internal fun attach(value: PairingLabTransport) {
        transport = value
        if (cancelled) {
            try {
                value.cancel()
            } catch (_: Exception) {
                // The operation still sees the cancellation flag.
            }
        }
    }

    internal fun detach(value: PairingLabTransport) {
        if (transport === value) transport = null
    }
}

/** Safe state notification; it contains no peer-controlled text or key material. */
enum class PairingLabState {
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

fun interface PairingLabListener {
    fun onState(state: PairingLabState)
}

enum class PairingLabErrorCode {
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
class PairingLabException(
    val code: PairingLabErrorCode,
) : Exception("Pairing operation failed: ${code.name}") {
    override fun toString(): String = "PairingLabException(${code.name})"
}

/** Authenticated, open Noise session. It owns the carrier until closed. */
class EstablishedSession internal constructor(
    val peer: LabPublicIdentity,
    val mode: PairingMode,
    sas: List<SasEmoji>?,
    private val transport: PairingLabTransport,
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
    fun connectionInfo(): LabConnectionInfo? = if (closed.get()) null else transport.connectionInfo()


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
        if (timeoutMillis !in 1..PairingLabClient.MAX_TIMEOUT_MILLIS) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        }
        try {
            synchronized(sendLock) {
                val ciphertext = synchronized(cryptoLock) {
                    ensureOpen()
                    val plaintext = try {
                        codec.encode(type, payload)
                    } catch (_: ProtocolException) {
                        throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                    }
                    try {
                        if (plaintext.size > PairingLabClient.MAX_NOISE_PLAINTEXT_SIZE) {
                            throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                        }
                        noise.writeMessage(plaintext)
                    } catch (error: PairingLabException) {
                        throw error
                    } catch (_: Exception) {
                        throw PairingLabException(PairingLabErrorCode.CRYPTO)
                    } finally {
                        plaintext.fill(0)
                    }
                }
                try {
                    if (ciphertext.isEmpty() || ciphertext.size > PairingLabClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                        throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                    }
                    ensureOpen()
                    transport.send(SessionCodec.channelForType(type), ciphertext, timeoutMillis)
                } catch (error: PairingLabException) {
                    throw error
                } catch (error: PairingLabTransportException) {
                    throw error
                } catch (_: Exception) {
                    throw PairingLabException(PairingLabErrorCode.TRANSPORT)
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
        if (timeoutMillis !in 0..PairingLabClient.MAX_TIMEOUT_MILLIS) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        }
        return try {
            ensureOpen()
            val frame = try {
                transport.receive(timeoutMillis)
            } catch (error: PairingLabTransportException) {
                throw error
            } catch (_: Exception) {
                throw PairingLabException(PairingLabErrorCode.TRANSPORT)
            } ?: return null
            try {
                if (frame.byteSize !in 16..PairingLabClient.MAX_NOISE_CIPHERTEXT_SIZE) {
                    throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                }
                val ciphertext = frame.copyData()
                try {
                    synchronized(cryptoLock) {
                        ensureOpen()
                        val plaintext = try {
                            noise.readMessage(ciphertext)
                        } catch (_: Exception) {
                            throw PairingLabException(PairingLabErrorCode.CRYPTO)
                        }
                        try {
                            if (plaintext.size > PairingLabClient.MAX_NOISE_PLAINTEXT_SIZE) {
                                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
                            }
                            try {
                                codec.decode(plaintext, frame.channel)
                            } catch (_: ProtocolException) {
                                throw PairingLabException(PairingLabErrorCode.PROTOCOL)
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
        if (closed.get()) throw PairingLabException(PairingLabErrorCode.CLOSED)
    }

    override fun toString(): String = "EstablishedSession(mode=$mode, peer=$peer, closed=$closed)"

    companion object {
        const val DEFAULT_SESSION_IO_TIMEOUT_MILLIS: Long = 3_000
    }
}

/** Synchronous, bounded pairing API intended to run on a worker thread. */
class PairingLabClient(private val identity: LabIdentity) {
    /** Pairs using an out-of-band invitation. This endpoint is Noise XX initiator. */
    fun pair(
        invitation: PairingInvitation,
        sessionId: ByteArray,
        transport: PairingLabTransport,
        trust: TrustRepository,
        approval: LocalApproval,
        cancellation: PairingLabCancellation,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        listener: PairingLabListener? = null,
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
        expectedPeer: LabPublicIdentity,
        sessionId: ByteArray,
        transport: PairingLabTransport,
        trust: TrustRepository,
        cancellation: PairingLabCancellation,
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
        listener: PairingLabListener? = null,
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
        expectedPeer: LabPublicIdentity?,
        sessionId: ByteArray,
        transport: PairingLabTransport,
        trust: TrustRepository,
        approval: LocalApproval?,
        cancellation: PairingLabCancellation,
        timeoutMillis: Long,
        listener: PairingLabListener?,
    ): EstablishedSession = PairingLabRunner.run(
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
