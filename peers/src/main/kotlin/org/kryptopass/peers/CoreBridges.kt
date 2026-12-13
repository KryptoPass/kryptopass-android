package org.kryptopass.peers

import java.util.concurrent.TimeUnit
import org.kryptopass.core.ffi.FfiApproval
import org.kryptopass.core.ffi.FfiChannel
import org.kryptopass.core.ffi.FfiConnectionFamily
import org.kryptopass.core.ffi.FfiConnectionInfo
import org.kryptopass.core.ffi.FfiConnectionRoute
import org.kryptopass.core.ffi.FfiDecision
import org.kryptopass.core.ffi.FfiFrame
import org.kryptopass.core.ffi.FfiPairingException
import org.kryptopass.core.ffi.FfiPairingListener
import org.kryptopass.core.ffi.FfiPairingState
import org.kryptopass.core.ffi.FfiPublicIdentity
import org.kryptopass.core.ffi.FfiSasEmoji
import org.kryptopass.core.ffi.FfiTransport
import org.kryptopass.core.ffi.FfiTransportException
import org.kryptopass.core.ffi.FfiTrustException
import org.kryptopass.core.ffi.FfiTrustStore
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.SasEmoji

/*
 * The app's carrier, trust repository, SAS screen and progress listener as the shared core sees
 * them. The core calls these from its own threads; none of them logs frames, keys or tokens.
 */

/** The app's carrier. Kotlin exceptions become the core's carrier errors, never success. */
internal class TransportBridge(private val transport: PairingTransport) : FfiTransport {
    override fun send(channel: FfiChannel, frame: ByteArray, timeoutMs: ULong) {
        try {
            transport.send(CoreValues.channel(channel), frame, timeoutMs.toMillis())
        } catch (error: PairingTransportException) {
            throw CoreValues.transportException(error.error)
        } catch (_: Exception) {
            throw FfiTransportException.Io()
        } finally {
            frame.fill(0)
        }
    }

    override fun receive(timeoutMs: ULong): FfiFrame? {
        val frame = try {
            transport.receive(timeoutMs.toMillis())
        } catch (error: PairingTransportException) {
            throw CoreValues.transportException(error.error)
        } catch (_: Exception) {
            throw FfiTransportException.Io()
        } ?: return null
        return frame.use { FfiFrame(CoreValues.channel(it.channel), it.data) }
    }

    override fun connectionInfo(): FfiConnectionInfo? = try {
        transport.connectionInfo()?.let(CoreValues::connectionInfo)
    } catch (_: Exception) {
        null
    }

    override fun cancel() {
        try {
            transport.cancel()
        } catch (_: Exception) {
            // Cancellation is best effort; the core also stops on its own flag.
        }
    }

    override fun closeLink() {
        try {
            transport.close()
        } catch (_: Exception) {
            // Closing cannot change a completed trust decision.
        }
    }

    private fun ULong.toMillis(): Long = coerceAtMost(PairingClient.MAX_TIMEOUT_MILLIS.toULong()).toLong()
}

/** The app's trust repository. A failed commit leaves the pairing untrusted on this side. */
internal class TrustBridge(private val trust: TrustRepository) : FfiTrustStore {
    override fun localDeviceId(): ByteArray = trust.localDeviceId()

    override fun lookupTrustedPeer(deviceId: ByteArray): FfiPublicIdentity? =
        trust.lookupTrustedPeer(deviceId)?.toCore()

    override fun commitTrustedPeer(peer: FfiPublicIdentity) {
        try {
            trust.commitTrustedPeer(PublicIdentity.from(peer))
        } catch (_: Exception) {
            throw FfiTrustException.Storage()
        }
    }
}

/** The SAS screen. Waits for the person at most as long as the whole attempt may last. */
internal class ApprovalBridge(
    private val approval: LocalApproval,
    private val timeoutMillis: Long,
) : FfiApproval {
    override fun confirmSas(sas: List<FfiSasEmoji>): FfiDecision = try {
        val emojis = sas.map { SasEmoji(it.index.toInt(), it.emoji, it.name) }
        when (approval.requestApproval(emojis).toCompletableFuture().get(timeoutMillis, TimeUnit.MILLISECONDS)) {
            LocalDecision.ACCEPT -> FfiDecision.ACCEPT
            LocalDecision.REJECT -> FfiDecision.REJECT
            LocalDecision.CANCEL, null -> FfiDecision.CANCEL
        }
    } catch (_: Exception) {
        FfiDecision.CANCEL
    }
}

/** Progress for the screen. */
internal class ListenerBridge(private val listener: PairingListener) : FfiPairingListener {
    override fun onState(state: FfiPairingState) {
        val mapped = when (state) {
            FfiPairingState.CONNECTING -> PairingState.CONNECTING
            FfiPairingState.NOISE_HANDSHAKE -> PairingState.NOISE_HANDSHAKE
            FfiPairingState.AWAITING_LOCAL_APPROVAL -> PairingState.AWAITING_LOCAL_APPROVAL
            FfiPairingState.CONFIRMATION_EXCHANGE -> PairingState.CONFIRMATION_EXCHANGE
            FfiPairingState.PERSISTING_TRUST -> PairingState.PERSISTING_TRUST
        }
        try {
            listener.onState(mapped)
        } catch (_: Exception) {
            // A screen update cannot change the outcome of the attempt.
        }
    }
}

/** Conversions between the app's values and the core's. */
internal object CoreValues {
    fun channel(channel: FfiChannel): Channel = when (channel) {
        FfiChannel.CONTROL -> Channel.CONTROL
        FfiChannel.DATA -> Channel.DATA
    }

    fun channel(channel: Channel): FfiChannel = when (channel) {
        Channel.CONTROL -> FfiChannel.CONTROL
        Channel.DATA -> FfiChannel.DATA
    }

    fun connectionInfo(info: FfiConnectionInfo) = ConnectionInfo(
        route = when (info.route) {
            FfiConnectionRoute.LOCAL -> ConnectionRoute.LOCAL
            FfiConnectionRoute.DIRECT -> ConnectionRoute.DIRECT
            FfiConnectionRoute.TURN -> ConnectionRoute.TURN
        },
        family = when (info.family) {
            FfiConnectionFamily.UNKNOWN -> ConnectionFamily.UNKNOWN
            FfiConnectionFamily.IPV4 -> ConnectionFamily.IPV4
            FfiConnectionFamily.IPV6 -> ConnectionFamily.IPV6
            FfiConnectionFamily.MIXED -> ConnectionFamily.MIXED
        },
    )

    fun connectionInfo(info: ConnectionInfo) = FfiConnectionInfo(
        route = when (info.route) {
            ConnectionRoute.LOCAL -> FfiConnectionRoute.LOCAL
            ConnectionRoute.DIRECT -> FfiConnectionRoute.DIRECT
            ConnectionRoute.TURN -> FfiConnectionRoute.TURN
        },
        family = when (info.family) {
            ConnectionFamily.UNKNOWN -> FfiConnectionFamily.UNKNOWN
            ConnectionFamily.IPV4 -> FfiConnectionFamily.IPV4
            ConnectionFamily.IPV6 -> FfiConnectionFamily.IPV6
            ConnectionFamily.MIXED -> FfiConnectionFamily.MIXED
        },
    )

    fun transportException(error: PairingTransportError): FfiTransportException = when (error) {
        PairingTransportError.CLOSED -> FfiTransportException.Closed()
        PairingTransportError.IO -> FfiTransportException.Io()
        PairingTransportError.FRAME_TOO_LARGE -> FfiTransportException.FrameTooLarge()
        PairingTransportError.TIMEOUT -> FfiTransportException.Timeout()
        PairingTransportError.CANCELLED -> FfiTransportException.Cancelled()
    }

    private fun transportError(error: FfiTransportException): PairingTransportError = when (error) {
        is FfiTransportException.Closed -> PairingTransportError.CLOSED
        is FfiTransportException.Io -> PairingTransportError.IO
        is FfiTransportException.FrameTooLarge -> PairingTransportError.FRAME_TOO_LARGE
        is FfiTransportException.Timeout -> PairingTransportError.TIMEOUT
        is FfiTransportException.Cancelled -> PairingTransportError.CANCELLED
    }

    /** The app's exception for a core failure; carrier failures keep their own type, as before. */
    fun exception(error: FfiPairingException): Exception = when (error) {
        is FfiPairingException.Transport -> PairingTransportException(transportError(error.kind))
        is FfiPairingException.InvalidInput -> PairingException(PairingErrorCode.INVALID_INPUT)
        is FfiPairingException.Expired -> PairingException(PairingErrorCode.EXPIRED)
        is FfiPairingException.Cancelled -> PairingException(PairingErrorCode.CANCELLED)
        is FfiPairingException.Rejected -> PairingException(PairingErrorCode.REJECTED)
        is FfiPairingException.Timeout -> PairingException(PairingErrorCode.TIMEOUT)
        is FfiPairingException.Protocol -> PairingException(PairingErrorCode.PROTOCOL)
        is FfiPairingException.Crypto -> PairingException(PairingErrorCode.CRYPTO)
        is FfiPairingException.IdentityMismatch -> PairingException(PairingErrorCode.IDENTITY_MISMATCH)
        is FfiPairingException.TrustFailure -> PairingException(PairingErrorCode.TRUST_FAILURE)
        is FfiPairingException.RemoteAborted -> PairingException(PairingErrorCode.REMOTE_ABORTED)
        is FfiPairingException.Closed -> PairingException(PairingErrorCode.CLOSED)
    }
}
