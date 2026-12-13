package org.kryptopass.peers

import com.squareup.wire.Message
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import org.kryptopass.core.ffi.FfiCancellation
import org.kryptopass.core.ffi.FfiDeviceIdentity
import org.kryptopass.core.ffi.FfiInvitation
import org.kryptopass.core.ffi.FfiPairingException
import org.kryptopass.core.ffi.FfiPairingMode
import org.kryptopass.core.ffi.FfiPairingRole
import org.kryptopass.core.ffi.FfiPublicIdentity
import org.kryptopass.core.ffi.FfiSession
import org.kryptopass.core.ffi.deviceIdForSigningKey
import org.kryptopass.core.ffi.isValidPublicIdentity
import org.kryptopass.core.ffi.runPairing
import org.kryptopass.core.ffi.sasCatalog
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.protocol.v1.MessageType

/*
 * Pairing, reconnect and the authenticated session. Noise XX, the SAS, the identity proofs, the
 * session codec and the device identity run in the shared Rust core (kp-pairing, through
 * kp-ffi), the same engine Desktop uses. This file keeps the app's blocking API and bridges the
 * carrier, the trust repository and the SAS screen to it.
 */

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

    /** Returns a copy of the complete Noise ciphertext. */
    @get:Synchronized
    val data: ByteArray
        get() = bytes.copyOf()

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

/** Pairing or reconnect: whether a SAS and a trust commit happen. */
enum class PairingMode { PAIRING, RECONNECT }

/** This device's pairing identity. Its private keys stay in the shared core. */
class DeviceIdentity private constructor(private val core: FfiDeviceIdentity) : AutoCloseable {
    @Volatile
    private var closed = false

    /** Public identity derived from the held signing and Noise keys. */
    fun publicIdentity(): PublicIdentity = core { PublicIdentity.from(it.publicIdentity()) }

    /** Signs a caller-provided statement with this device's Ed25519 key. */
    fun sign(message: ByteArray): ByteArray = core { it.sign(message) }

    /** Exports the KPID record (Desktop format). Callers must store it only inside encrypted storage. */
    fun exportRecord(): ByteArray = core { it.exportRecord() }

    internal fun <T> core(use: (FfiDeviceIdentity) -> T): T {
        if (closed) throw PairingException(PairingErrorCode.CLOSED)
        return use(core)
    }

    /** Releases the core's copy of the keys once no call is using them. */
    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            core.close()
        }
    }

    override fun toString(): String = "DeviceIdentity([redacted])"

    companion object {
        /** Generates a new identity. Nothing is persisted. */
        @JvmStatic
        fun generate(): DeviceIdentity = translated { DeviceIdentity(FfiDeviceIdentity.generate()) }

        /** Decodes a KPID record without persisting it. */
        @JvmStatic
        fun decodeRecord(record: ByteArray): DeviceIdentity =
            translated { DeviceIdentity(FfiDeviceIdentity.decodeRecord(record)) }
    }
}

/** Validated public identity. Accessors return independent byte-array copies. */
class PublicIdentity(
    deviceId: ByteArray,
    signingPublicKey: ByteArray,
    staticPublicKey: ByteArray,
) {
    private val deviceIdBytes: ByteArray = checkedCopy(deviceId, "device_id")
    private val signingKeyBytes: ByteArray = checkedCopy(signingPublicKey, "signing_public_key")
    private val staticKeyBytes: ByteArray = checkedCopy(staticPublicKey, "static_public_key")

    init {
        require(!deviceIdBytes.all { it == 0.toByte() }) { "Invalid public identity" }
        require(!signingKeyBytes.all { it == 0.toByte() }) { "Invalid public identity" }
        require(!staticKeyBytes.all { it == 0.toByte() }) { "Invalid public identity" }
    }

    fun deviceId(): ByteArray = deviceIdBytes.copyOf()
    fun signingPublicKey(): ByteArray = signingKeyBytes.copyOf()
    fun staticPublicKey(): ByteArray = staticKeyBytes.copyOf()

    /** Revalidates the signing and Noise keys and the id before they are used as a trust binding. */
    fun validate() {
        if (!isValidPublicIdentity(toCore())) throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
    }

    internal fun toCore() = FfiPublicIdentity(deviceIdBytes.copyOf(), signingKeyBytes.copyOf(), staticKeyBytes.copyOf())

    override fun equals(other: Any?): Boolean = other is PublicIdentity &&
        deviceIdBytes.contentEquals(other.deviceIdBytes) &&
        signingKeyBytes.contentEquals(other.signingKeyBytes) &&
        staticKeyBytes.contentEquals(other.staticKeyBytes)

    override fun hashCode(): Int =
        31 * (31 * deviceIdBytes.contentHashCode() + signingKeyBytes.contentHashCode()) +
            staticKeyBytes.contentHashCode()

    override fun toString(): String = "PublicIdentity(deviceId=[redacted], keys=[redacted])"

    companion object {
        private fun checkedCopy(value: ByteArray, field: String): ByteArray {
            require(value.size == 32) { "Invalid $field length" }
            return value.copyOf()
        }

        internal fun from(core: FfiPublicIdentity) =
            PublicIdentity(core.deviceId, core.signingPublicKey, core.staticPublicKey)
    }
}

/** Device ids as the protocol derives them. */
object DeviceIds {
    /** The id that belongs to an Ed25519 signing public key (32 bytes). */
    @JvmStatic
    fun forSigningKey(signingPublicKey: ByteArray): ByteArray =
        translated { deviceIdForSigningKey(signingPublicKey) }
}

/** The 64 SAS symbols (Matrix v1.16 catalog), as the shared core numbers them. */
object SasCatalog {
    val entries: List<SasEmoji> by lazy {
        java.util.Collections.unmodifiableList(sasCatalog().map { SasEmoji(it.index.toInt(), it.emoji, it.name) })
    }

    fun at(index: Int): SasEmoji = entries[index]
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

/** May complete asynchronously while the engine keeps reading authenticated peer aborts. */
fun interface LocalApproval {
    fun requestApproval(sas: List<SasEmoji>): CompletionStage<LocalDecision>
}

/** Cancellation for a single running attempt. */
class PairingCancellation {
    internal val core = FfiCancellation()

    fun cancel() = core.cancel()

    val isCancelled: Boolean
        get() = core.isCancelled()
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

/** One authenticated message, already checked by the shared core. */
class DecodedMessage internal constructor(
    val messageId: Long,
    val messageType: MessageType,
    val channel: Channel,
    /** Generated Wire message. Avoid logging it; its `toString()` is not redacted. */
    val payload: Message<*, *>,
) {
    override fun toString(): String =
        "DecodedMessage(messageId=$messageId, messageType=$messageType, channel=$channel, payload=[redacted])"
}

/** Authenticated, open Noise session. It owns the carrier until closed. */
class EstablishedSession internal constructor(
    private val core: FfiSession,
) : AutoCloseable {
    val peer: PublicIdentity = PublicIdentity.from(core.peer())
    val mode: PairingMode = if (core.mode() == FfiPairingMode.PAIRING) PairingMode.PAIRING else PairingMode.RECONNECT
    private val sasItems: List<SasEmoji>? = core.sas()?.map { SasEmoji(it.index.toInt(), it.emoji, it.name) }

    /** SAS shown during pairing; null for reconnect. */
    val sas: List<SasEmoji>?
        get() = sasItems?.toList()

    /** Set once [close] ran; the core object is destroyed then and must not be touched. */
    private val released = AtomicBoolean(false)

    val isClosed: Boolean
        get() = released.get() || core.isClosed()

    /** No key material or protocol counters are exposed through diagnostics. */
    fun connectionInfo(): ConnectionInfo? =
        if (released.get()) null else core.connectionInfo()?.let(CoreValues::connectionInfo)

    /** Returns a copy of the authenticated local device id. */
    fun localDeviceId(): ByteArray = translated { core.localDeviceId() }

    /** Encrypts and sends one control or data message. Any failure closes the session. */
    fun sendMessage(
        type: MessageType,
        payload: Message<*, *>,
        timeoutMillis: Long = DEFAULT_SESSION_IO_TIMEOUT_MILLIS,
    ) {
        if (timeoutMillis !in 1..PairingClient.MAX_TIMEOUT_MILLIS) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        val bytes = payload.encode()
        try {
            translated { core.sendMessage(type.value, bytes, timeoutMillis.toULong()) }
        } finally {
            bytes.fill(0)
        }
    }

    /** Receives one authenticated message, or null when the bounded wait expires. */
    fun receiveMessage(timeoutMillis: Long): DecodedMessage? {
        if (timeoutMillis !in 0..PairingClient.MAX_TIMEOUT_MILLIS) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        val decoded = translated { core.receiveMessage(timeoutMillis.toULong()) } ?: return null
        try {
            val type = MessageType.fromValue(decoded.messageType)
                ?: throw PairingException(PairingErrorCode.PROTOCOL)
            val payload = try {
                WirePayloads.decode(type, decoded.payload)
            } catch (error: PairingException) {
                throw error
            } catch (_: Exception) {
                throw PairingException(PairingErrorCode.PROTOCOL)
            }
            return DecodedMessage(decoded.messageId.toLong(), type, CoreValues.channel(decoded.channel), payload)
        } catch (error: PairingException) {
            core.cancel()
            throw error
        } finally {
            decoded.payload.fill(0)
        }
    }

    /**
     * Closes the session, letting the carrier flush a queued close frame first. Idempotent: a
     * session closed before a failed recovery is closed again when the runtime ends, and the
     * destroyed core object would throw.
     */
    override fun close() {
        if (!released.compareAndSet(false, true)) return
        try {
            core.shutdown()
        } finally {
            core.close()
        }
    }

    override fun toString(): String = "EstablishedSession(mode=$mode, peer=$peer, closed=$isClosed)"

    companion object {
        const val DEFAULT_SESSION_IO_TIMEOUT_MILLIS: Long = 3_000
    }
}

/** An invitation read from a QR code or a pasted bootstrap. */
class PairingInvitation private constructor(internal val core: FfiInvitation) : AutoCloseable {
    /** Unix milliseconds after which nobody can answer it. */
    val expiresAtUnixMs: ULong = core.expiresAtMs().coerceAtLeast(0).toULong()

    /** The bytes for the QR code. They carry the bearer token: show them, never log them. */
    fun toQrBytes(): ByteArray = translated { core.toQrBytes() }

    override fun close() = core.close()

    override fun toString(): String = "PairingInvitation([redacted])"

    companion object {
        @JvmStatic
        fun fromQrBytes(bytes: ByteArray): PairingInvitation =
            translated { PairingInvitation(FfiInvitation.fromQrBytes(bytes)) }

        internal fun issue(lifetimeMillis: Long, nowMillis: Long): PairingInvitation =
            translated { PairingInvitation(FfiInvitation.issue(lifetimeMillis.toULong(), nowMillis)) }
    }
}

/**
 * An invitation this device issued, for one pairing attempt. The shared core keeps its token
 * digest only in this process's memory and spends it on the first answer, so it is single-use
 * and nobody can answer it after a restart.
 */
class HostedInvitation private constructor(val invitation: PairingInvitation) : AutoCloseable {
    override fun close() = invitation.close()

    override fun toString(): String = "HostedInvitation([redacted])"

    companion object {
        /** A fresh invitation valid for [lifetimeMillis], at most ten minutes. */
        fun issue(lifetimeMillis: Long, nowMillis: Long = System.currentTimeMillis()): HostedInvitation {
            require(lifetimeMillis in 1..MAX_LIFETIME_MILLIS) { "invitation_lifetime" }
            return HostedInvitation(PairingInvitation.issue(lifetimeMillis, nowMillis))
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
    ): EstablishedSession = run(
        PairingMode.PAIRING, FfiPairingRole.RESPONDER, hosted.invitation, null, sessionId,
        transport, trust, approval, cancellation, timeoutMillis, listener,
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
    ): EstablishedSession = run(
        PairingMode.RECONNECT, FfiPairingRole.RESPONDER, null, expectedPeer, sessionId,
        transport, trust, null, cancellation, timeoutMillis, listener,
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
    ): EstablishedSession = run(
        PairingMode.PAIRING, FfiPairingRole.INITIATOR, invitation, null, sessionId,
        transport, trust, approval, cancellation, timeoutMillis, listener,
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
    ): EstablishedSession = run(
        PairingMode.RECONNECT, FfiPairingRole.INITIATOR, null, expectedPeer, sessionId,
        transport, trust, null, cancellation, timeoutMillis, listener,
    )

    private fun run(
        mode: PairingMode,
        role: FfiPairingRole,
        invitation: PairingInvitation?,
        expectedPeer: PublicIdentity?,
        sessionId: ByteArray,
        transport: PairingTransport,
        trust: TrustRepository,
        approval: LocalApproval?,
        cancellation: PairingCancellation,
        timeoutMillis: Long,
        listener: PairingListener?,
    ): EstablishedSession {
        if (timeoutMillis !in 1..MAX_TIMEOUT_MILLIS || sessionId.size != SESSION_ID_SIZE) {
            throw PairingException(PairingErrorCode.INVALID_INPUT)
        }
        val carrier = TransportBridge(transport)
        val session = identity.core { core ->
            translated {
                runPairing(
                    identity = core,
                    mode = if (mode == PairingMode.PAIRING) FfiPairingMode.PAIRING else FfiPairingMode.RECONNECT,
                    role = role,
                    invitation = invitation?.core,
                    expectedPeer = expectedPeer?.toCore(),
                    sessionId = sessionId.copyOf(),
                    nowMs = System.currentTimeMillis(),
                    transport = carrier,
                    trust = TrustBridge(trust),
                    approval = approval?.let { ApprovalBridge(it, timeoutMillis) },
                    cancellation = cancellation.core,
                    timeoutMs = timeoutMillis.toULong(),
                    listener = listener?.let(::ListenerBridge),
                )
            }
        }
        return EstablishedSession(session)
    }

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 120_000
        const val MAX_TIMEOUT_MILLIS: Long = 86_400_000
        private const val SESSION_ID_SIZE = 16
    }
}

/** Runs a core call and turns the core's failures into the app's exceptions. */
internal inline fun <T> translated(call: () -> T): T = try {
    call()
} catch (error: FfiPairingException) {
    throw CoreValues.exception(error)
}
