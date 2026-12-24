package org.kryptopass.android.pairing


import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.LinkedHashMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.devicecore.DeviceSnapshot
import org.kryptopass.devicecore.DeviceSubscription
import org.kryptopass.peers.LocalDecision
import org.kryptopass.android.ui.DeviceInvitationPreview
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings
import org.kryptopass.android.ui.DeviceNetworkPrivacyState
import org.kryptopass.android.ui.SyntheticKeyTransferSnapshot
import org.kryptopass.android.ui.SyntheticKeyTransferAvailability
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.sync.SyncSession

/** UI callbacks attached temporarily to the process-owned debug connection backend. */
interface ConnectionUi {
    fun onStatus(status: PairingUiStatus)

    fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision>
}

/** A revocable UI attachment. Closing an old lease cannot detach a newer UI. */
class UiLease internal constructor(private val detachAction: () -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    override fun close() {
        if (closed.compareAndSet(false, true)) detachAction()
    }
}

/**
 * Process-owned lifecycle for the debug pairing backend. It stores application context and a
 * callback bridge only; screen implementations must explicitly attach and release a UI lease.
 */
class ConnectionOwner private constructor(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val uiBridge = UiBridge()
    private val controller = PairingController(appContext, uiBridge)

    fun attachUi(ui: ConnectionUi): UiLease {
        check(!closed.get()) { "Debug connection owner is shut down" }
        val generation = uiBridge.attach(ui)
        return UiLease { uiBridge.detach(generation) }
    }

    fun isProfileMissing(): Boolean = controller.isProfileMissing()
    fun refreshProfileState() = controller.refreshProfileState()
    fun createProfile() = controller.createProfile()
    fun loadProfile() = controller.loadProfile()
    fun inspectInvitation(code: String): DeviceInvitationPreview? = controller.inspectInvitation(code)
    fun connect(code: String, reconnect: Boolean?, expectedDeviceId: DeviceId? = null) =
        controller.connect(code, reconnect, expectedDeviceId)
    fun forgetDevice(deviceId: DeviceId) = controller.forgetDevice(deviceId)
    fun resetProfile() = controller.resetProfile()
    fun cancel() = controller.cancel()
    fun disconnect() = controller.disconnect()
    fun disconnectDevice(deviceId: DeviceId): Boolean = controller.disconnectDevice(deviceId)
    fun reconnectDevice(deviceId: DeviceId): Boolean = controller.reconnectDevice(deviceId)
    val lastReconnectFailure: String? get() = controller.lastReconnectFailure

    fun reconnectRequiresLanPermission(deviceId: DeviceId): Boolean =
        controller.reconnectRequiresLanPermission(deviceId)
    fun resumeConnections() = controller.resumeConnections()
    fun setHostingForeground(foreground: Boolean) = controller.setHostingForeground(foreground)
    fun setHostingKeepAlive(keepAlive: Boolean) = controller.setHostingKeepAlive(keepAlive)
    fun inviteDevice(onState: (org.kryptopass.android.ui.HostInvitationState) -> Unit) = controller.inviteDevice(onState)
    fun devicesSnapshot(): DeviceSnapshot? = controller.devicesSnapshot()
    fun networkPrivacyState(): DeviceNetworkPrivacyState = controller.networkPrivacyState()
    fun observeNetworkPrivacy(observer: (DeviceNetworkPrivacyState) -> Unit): AutoCloseable =
        controller.observeNetworkPrivacy(observer)
    fun updateNetworkPrivacy(settings: DeviceNetworkPrivacySettings): Boolean = controller.updateNetworkPrivacy(settings)
    fun observeDevices(observer: (DeviceSnapshot?) -> Unit): DeviceSubscription =
        controller.observeDevices(observer)
    fun observeSyntheticKeyTransfer(observer: (SyntheticKeyTransferSnapshot?) -> Unit): AutoCloseable =
        controller.observeSyntheticKeyTransfer(observer)
    fun syntheticKeyTransferAvailability(): SyntheticKeyTransferAvailability =
        controller.syntheticKeyTransferAvailability()
    fun setSyntheticKeyTransferForeground(foreground: Boolean) =
        controller.setSyntheticKeyTransferForeground(foreground)
    fun decideSyntheticKeyTransfer(transferId: String, accept: Boolean): Boolean =
        controller.decideSyntheticKeyTransfer(transferId, accept)
    fun importSyntheticKeyTransfer(transferId: String, passphrase: CharArray, sync: Boolean, authenticate: AuthenticateVault) =
        controller.importSyntheticKeyTransfer(transferId, passphrase, sync, authenticate)
    fun cancelSyntheticKeyTransfer(transferId: String) = controller.cancelSyntheticKeyTransfer(transferId)
    fun cancelSyntheticKeyTransferForBackground() = controller.cancelSyntheticKeyTransferForBackground()
    fun sessionHandle(): SessionHandle? = controller.sessionHandle()
    fun connectionInfo(deviceId: DeviceId) = controller.connectionInfo(deviceId)
    fun syncProgress(deviceId: DeviceId): SyncSession.Progress? = controller.syncProgress(deviceId)

    val deviceAuthority: org.kryptopass.android.sync.DeviceAuthority get() = controller.vaultSync

    fun vaultSyncStatus(deviceId: DeviceId, callback: (org.kryptopass.android.ui.VaultSyncStatus?) -> Unit) =
        controller.vaultSyncStatus(deviceId, callback)
    fun activateVaultSync(deviceId: DeviceId) = controller.activateVaultSync(deviceId)
    fun disableVaultSync(deviceId: DeviceId, callback: (Boolean?) -> Unit) =
        controller.disableVaultSync(deviceId, callback)
    fun retryVaultSync(deviceId: DeviceId, callback: (Boolean?) -> Unit) = controller.retryVaultSync(deviceId, callback)
    fun vaultRepository(callback: (org.kryptopass.android.vault.VaultRepository?) -> Unit) =
        controller.vaultRepository(callback)

    /** Explicitly shuts down the process-owned connection; detaching a UI does not call this. */
    fun shutdown() = synchronized(INSTANCE_LOCK) {
        if (!closed.compareAndSet(false, true)) return@synchronized
        uiBridge.close()
        controller.onShutdownComplete {
            synchronized(INSTANCE_LOCK) {
                if (instance === this) instance = null
            }
        }
        controller.close()
    }

    override fun close() = shutdown()

    private class UiBridge : PairingController.Ui {
        private val lock = Any()
        private val mainHandler = Handler(Looper.getMainLooper())
        private var generation = 0L
        private var current: Registration? = null
        private var closed = false
        private var nextApprovalId = 1L
        private var lastStatus: PairingUiStatus? = null
        private val approvals = LinkedHashMap<Long, PendingApproval>()

        fun attach(ui: ConnectionUi): Long {
            val token: Long
            val toCancel = synchronized(lock) {
                check(!closed) { "Debug connection owner is shut down" }
                generation++
                token = generation
                val old = current?.generation
                current = Registration(generation, ui)
                if (old == null) emptyList() else cancelApprovalsLocked(old)
            }
            toCancel.forEach { it.complete(LocalDecision.CANCEL) }
            mainHandler.post {
                val status = synchronized(lock) {
                    if (closed || current?.generation != token) null else lastStatus
                }
                status?.let { ui.onStatus(it) }
            }
            return token
        }

        fun detach(expectedGeneration: Long) {
            val toCancel = synchronized(lock) {
                if (current?.generation != expectedGeneration) return
                current = null
                cancelApprovalsLocked(expectedGeneration)
            }
            toCancel.forEach { it.complete(LocalDecision.CANCEL) }
        }

        override fun onStatus(status: PairingUiStatus) {
            val registration = synchronized(lock) {
                if (closed) null else { lastStatus = status; current }
            } ?: return
            try {
                registration.ui.onStatus(status)
            } catch (_: Exception) {
                // A detached or broken UI observer cannot stop the backend actor.
            }
        }

        override fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision> {
            val approval = CompletableFuture<LocalDecision>()
            val item = synchronized(lock) {
                if (closed) return CompletableFuture.completedFuture(LocalDecision.CANCEL)
                val registration = current ?: return CompletableFuture.completedFuture(LocalDecision.CANCEL)
                val id = nextApprovalId++
                val pending = PendingApproval(id, registration.generation, approval)
                approvals[id] = pending
                pending
            }
            mainHandler.post {
                val registration = synchronized(lock) {
                    if (closed || current?.generation != item.generation || approvals[item.id] !== item) null
                    else current
                }
                if (registration == null) {
                    completeApproval(item.id, item.generation, LocalDecision.CANCEL)
                    return@post
                }
                val response = try {
                    registration.ui.requestSasApproval(choices.toList())
                } catch (_: Exception) {
                    completeApproval(item.id, item.generation, LocalDecision.REJECT)
                    return@post
                }
                try {
                    response.whenComplete { decision, error ->
                        completeApproval(
                            item.id,
                            item.generation,
                            if (error != null) LocalDecision.REJECT else decision ?: LocalDecision.REJECT,
                        )
                    }
                } catch (_: Exception) {
                    completeApproval(item.id, item.generation, LocalDecision.REJECT)
                }
            }
            return approval
        }

        fun close() {
            val toCancel = synchronized(lock) {
                if (closed) return
                closed = true
                current = null
                approvals.values.map { it.result }.also { approvals.clear() }
            }
            toCancel.forEach { it.complete(LocalDecision.CANCEL) }
        }

        private fun completeApproval(id: Long, token: Long, decision: LocalDecision) {
            val result = synchronized(lock) {
                val pending = approvals[id]
                if (pending == null || pending.generation != token || current?.generation != token) null
                else approvals.remove(id)?.result
            }
            result?.complete(decision)
        }

        private fun cancelApprovalsLocked(token: Long): List<CompletableFuture<LocalDecision>> {
            val selected = approvals.values.filter { it.generation == token }
            selected.forEach { approvals.remove(it.id) }
            return selected.map { it.result }
        }

        private data class Registration(val generation: Long, val ui: ConnectionUi)
        private data class PendingApproval(
            val id: Long,
            val generation: Long,
            val result: CompletableFuture<LocalDecision>,
        )
    }

    companion object {
        private val INSTANCE_LOCK = Any()
        @Volatile
        private var instance: ConnectionOwner? = null

        /** Creates a new owner only when explicitly requested after shutdown. */
        @JvmStatic
        fun get(context: Context): ConnectionOwner = synchronized(INSTANCE_LOCK) {
            val current = instance
            if (current != null) {
                check(!current.closed.get()) { "Debug connection owner is still shutting down" }
                current
            } else {
                ConnectionOwner(context).also { instance = it }
            }
        }
    }
}
