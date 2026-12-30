package org.kryptopass.connection

import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.kryptopass.devices.DeviceId
import org.kryptopass.sync.SyncException

// Turning Sync on and off with a device, and asking for a round.

/**
 * One more round over the live session, which stays up: Sync again is not connecting again. Asking twice within
 * two seconds is asking once. False if there is no session with Sync running.
 */
internal fun Controller.requestSyncRound(deviceId: DeviceId): Boolean {
    val runtime = synchronized(operationLock) { activeSession?.takeIf { it.deviceId == deviceId } } ?: return false
    val now = System.nanoTime()
    val previous = lastRetryNanos[deviceId]
    if (previous != null && now - previous < TimeUnit.SECONDS.toNanos(2)) return runtime.supportsContinuousSyncRounds()
    lastRetryNanos[deviceId] = now
    return runtime.requestSyncRound().also { Log.i("KryptoPassSync", "state=round_requested accepted=$it") }
}

/** Starts syncing the held keys with [deviceId] and renegotiates so the next session carries Sync. */
internal suspend fun Controller.enableSync(deviceId: DeviceId): Boolean = vaultSyncTask {
    vaultSync.enable(deviceId)
    Log.i("KryptoPassSync", "Vault sync enabled for a device; renegotiating session")
    val runtime = dropSyncState(deviceId)
    if (runtime != null) runtime.requestDisconnect(SessionCloseReason.SUPERSEDED)
    else mainHandler.post { reconnectDevice(deviceId) }
}

/** Stops syncing with [deviceId]; this device's vault stays. */
internal suspend fun Controller.disableSync(deviceId: DeviceId): Boolean = vaultSyncTask {
    vaultSync.disable(deviceId)
    dropSyncState(deviceId)?.requestDisconnect(SessionCloseReason.SUPERSEDED)
}

private fun Controller.dropSyncState(deviceId: DeviceId): SessionRuntime? = synchronized(operationLock) {
    syncBindings.remove(deviceId)
    syncProgressByPeer.remove(deviceId)
    activeSession?.takeIf { it.deviceId == deviceId }
}

/**
 * Sync was turned on while receiving a key. A session reads its Sync binding when it starts, so
 * this one must end. The sender renews it on its own when it syncs too; this waits for that and
 * acts only if the same session is still alive.
 */
internal fun Controller.renewSessionForSync(runtime: SessionRuntime) {
    synchronized(operationLock) {
        if (activeSession !== runtime) return
        syncBindings.remove(runtime.deviceId)
        syncProgressByPeer.remove(runtime.deviceId)
    }
    mainHandler.postDelayed({
        if (!closed.get()) worker.execute {
            if (synchronized(operationLock) { activeSession === runtime }) {
                android.util.Log.i("KryptoPassSync", "Sync enabled with the received key; renegotiating session")
                runtime.requestDisconnect(SessionCloseReason.SUPERSEDED)
            }
        }
    }, SYNC_RENEWAL_DELAY_MS)
}

/** Runs a vault-sync action on the worker. False if it failed. */
internal suspend fun Controller.vaultSyncTask(action: () -> Unit): Boolean = suspendCancellableCoroutine { waiting ->
    val task = Runnable {
        val result = runCatching {
            check(!closed.get()) { "vault_sync_unavailable" }
            action()
        }
        result.exceptionOrNull()?.let { failure ->
            val code = (failure as? SyncException)?.code?.name
                ?: (failure.javaClass.simpleName + (failure.message?.let { ":" + it.take(80) } ?: ""))
            Log.w("KryptoPassSync", "Vault sync action failed error=$code")
        }
        waiting.resume(result.isSuccess)
    }
    try {
        worker.execute(task)
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        waiting.resume(false)
    }
}
