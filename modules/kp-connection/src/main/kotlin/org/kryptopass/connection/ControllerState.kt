package org.kryptopass.connection

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceDisconnectReason
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.EstablishedSession
import org.kryptopass.peers.LocalDecision
import org.kryptopass.peers.PairingCancellation
import org.kryptopass.transport.ConnectableTransport
import org.kryptopass.transport.RecoveryEndpoint

internal data class Termination(
    val status: DeviceConnectionStatus,
    val reason: DeviceDisconnectReason,
    val closeReason: SessionCloseReason? = null,
    val recoveryTrigger: DeviceDisconnectReason? = null,
)

internal data class RecoveryResult(
    val session: EstablishedSession? = null,
    val termination: Termination? = null,
)

internal sealed class ReconnectAttemptResult {
    data class Success(val session: EstablishedSession, val endpoint: RecoveryEndpoint) : ReconnectAttemptResult()
    data class Stop(val termination: Termination) : ReconnectAttemptResult()
    object Retry : ReconnectAttemptResult()
}

internal enum class DurableWaitResult {
    READY,
    CANCELLED,
    TRUST_REVOKED,
    WINDOW_EXPIRED,
}

/** Linking or loading: only one at a time. [onEnd] hears how it ended, once its resources are free. */
internal class Operation(
    val profileLoad: Boolean = false,
    val finished: AtomicBoolean = AtomicBoolean(false),
    val cancellation: PairingCancellation = PairingCancellation(),
    var terminalStatus: PairingStatus? = null,
    val onEnd: ((PairingStatus, DeviceId?) -> Unit)? = null,
    /** The device of the session that came out of it. */
    @Volatile var peer: DeviceId? = null,
    @Volatile var transport: ConnectableTransport? = null,
    @Volatile var pendingApproval: CompletableFuture<LocalDecision>? = null,
    @Volatile var uiApproval: CompletableFuture<LocalDecision>? = null,
)
