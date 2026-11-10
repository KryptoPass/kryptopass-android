package org.kryptopass.android.pairing

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean
import org.kryptopass.devicecore.DeviceConnectionStatus
import org.kryptopass.devicecore.DeviceDisconnectReason
import org.kryptopass.peers.EstablishedSession
import org.kryptopass.peers.LocalDecision
import org.kryptopass.peers.PairingCancellation

internal data class Termination(
    val status: DeviceConnectionStatus,
    val reason: DeviceDisconnectReason,
    val closeReason: SessionCloseReason? = null,
    val recoveryTrigger: DeviceDisconnectReason? = null,
)

internal data class RecoveryEndpoint(
    val host: String,
    val port: Int,
    val durableMode: Boolean = false,
    val relayOrigin: String? = null,
    val roomHex: String? = null,
) {
    val isInternetMode: Boolean
        get() = relayOrigin != null || roomHex != null
}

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

internal data class Operation(
    val profileLoad: Boolean = false,
    @Volatile var maintenance: Boolean = false,
    val startedNanos: Long = System.nanoTime(),
    val finished: AtomicBoolean = AtomicBoolean(false),
    val cancellation: PairingCancellation = PairingCancellation(),
    var terminalStatus: PairingUiStatus? = null,
    @Volatile var transport: ConnectableTransport? = null,
    @Volatile var pendingApproval: CompletableFuture<LocalDecision>? = null,
    @Volatile var uiApproval: CompletableFuture<LocalDecision>? = null,
)
