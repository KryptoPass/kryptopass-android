package org.kryptopass.connection

import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import org.kryptopass.devices.DeviceId

/** Stops everything that runs for one device and takes it out of memory. */
internal class ControllerSessionEnd(private val controller: Controller) : SessionEnd {
    override suspend fun end(device: DeviceId, unpaired: Boolean): Unit = with(controller) {
        val hex = deviceIdHex(device)
        val reason = if (unpaired) SessionCloseReason.UNPAIRED else SessionCloseReason.SUPERSEDED
        val runtime = synchronized(operationLock) { activeSession?.takeIf { it.deviceId == device } }
        // At once: whatever it is receiving is no longer from somebody trusted.
        runtime?.markHumanStopPending(reason)
        val attempt = synchronized(operationLock) {
            durableEndpoints.remove(hex)
            pendingManualReconnectIds.remove(hex)
            pendingManualGenerations.remove(hex)
            cancelManualReconnectTimeoutLocked(hex)
            durableAttempt?.takeIf { it.deviceId == device }
        }
        attempt?.cancel()
        // A connected device is told, and forgets this one too.
        runtime?.requestDisconnect(reason)
        while (runtime?.isCompleted() == false || synchronized(operationLock) { durableAttempt?.deviceId == device }) {
            delay(POLL)
        }
        synchronized(operationLock) {
            syncBindings.remove(device)
            syncProgressByPeer.remove(device)
        }
        // Stopping one session stops the looking for the others, which goes on.
        mainHandler.post { if (!closed.get()) maybeStartAnotherAutoResume() }
    }

    private companion object { val POLL = 25.milliseconds }
}
