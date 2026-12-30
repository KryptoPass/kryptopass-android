package org.kryptopass.connection

import kotlinx.coroutines.cancel
import org.kryptopass.devices.DeviceConnectionState
import org.kryptopass.devices.DeviceConnectionStatus
import org.kryptopass.devices.DeviceDisconnectReason
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.LocalDecision

// The person stops what is going on.

/** Disconnects the current authenticated session only when it belongs to [deviceId]. */
internal fun Controller.disconnectDevice(deviceId: DeviceId): Boolean {
    if (!isAuthorizedPeer(deviceId)) return false
    val runtime: SessionRuntime?
    val attempt: DurableRecoveryAttempt?
    val pendingGeneration: Long?
    val idHex = deviceIdHex(deviceId)
    synchronized(operationLock) {
        runtime = activeSession?.takeIf { it.deviceId == deviceId }
        attempt = durableAttempt?.takeIf { it.deviceId == deviceId }
        blockedDurablePeerIds += idHex
        runtime?.markHumanStopPending()
        pendingManualReconnectIds.remove(idHex)
        pendingGeneration = pendingManualGenerations.remove(idHex)
        cancelManualReconnectTimeoutLocked(idHex)
    }
    // Block installation under operationLock first; a racing authenticated actor either is
    // already the runtime below or cannot become current after this human stop.
    attempt?.cancel()
    val persisted = runtime?.requestDisconnect(SessionCloseReason.USER_REQUESTED)
        ?: disableRecoveryIntent(deviceId, here = true)
    if (!persisted) {
        synchronized(operationLock) { blockedDurablePeerIds += idHex }
        postStatus(PairingStatus.TRUST_ERROR)
    }
    if (pendingGeneration != null) {
        val idBytes = deviceId.copyBytes()
        try {
            deviceDirectory?.updateConnectionState(
                idBytes,
                pendingGeneration,
                DeviceConnectionState(DeviceConnectionStatus.DISCONNECTED, DeviceDisconnectReason.USER_REQUESTED),
            )
        } finally {
            idBytes.fill(0)
        }
    }
    return persisted
}

internal fun Controller.isAuthorizedPeer(deviceId: DeviceId): Boolean = synchronized(operationLock) {
    deviceDirectory?.snapshot()?.devices?.any { it.deviceId == deviceId } == true
}

internal fun Controller.cancel() {
    val state = synchronized(operationLock) {
        Triple(operation, durableAttempt, pendingManualReconnectIds.firstOrNull())
    }
    if (state.first == null) {
        val targetHex = state.second?.let { deviceIdHex(it.deviceId) } ?: state.third
        val target = targetHex?.let(::parseDeviceIdHex)
        if (target != null) {
            disconnectDevice(target)
        }
        // Cancelling an empty QR form must not close an unrelated active peer session.
        return
    }
    stop(PairingStatus.CANCELLED, SessionCloseReason.USER_REQUESTED)
}

internal fun Controller.disconnect() {
    stop(PairingStatus.CLOSED, SessionCloseReason.USER_REQUESTED)
}

internal fun Controller.stop(finalStatus: PairingStatus, sessionReason: SessionCloseReason) {
    val (op, runtime, recovery) = synchronized(operationLock) {
        val current = operation
        // A QR attempt may coexist with an older active peer until replacement succeeds.
        // Cancelling that attempt only stops its own operation.
        val runtime = activeSession.takeIf { current == null }
        val recovery = durableAttempt
        if (current != null) {
            current.finished.set(true)
            current.terminalStatus = finalStatus
            postStatus(PairingStatus.CLOSING)
        } else {
            postStatus(finalStatus)
        }
        Triple(current, runtime, recovery)
    }
    op?.cancellation?.cancel()
    op?.pendingApproval?.complete(LocalDecision.CANCEL)
    op?.uiApproval?.complete(LocalDecision.CANCEL)
    op?.transport?.cancel()
    recovery?.cancel()
    runtime?.requestDisconnect(sessionReason)
}
