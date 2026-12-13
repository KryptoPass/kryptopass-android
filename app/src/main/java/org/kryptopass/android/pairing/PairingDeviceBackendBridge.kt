package org.kryptopass.android.pairing


import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import org.kryptopass.android.ui.DeviceBackendStatus
import org.kryptopass.android.ui.DeviceBackendBridge
import org.kryptopass.android.ui.DeviceInvitationPreview
import org.kryptopass.android.ui.DeviceSasDecision
import org.kryptopass.android.ui.DiscoveredDesktop
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings
import org.kryptopass.android.ui.DeviceNetworkPrivacyState
import org.kryptopass.android.ui.SyntheticKeyTransferSnapshot
import org.kryptopass.android.ui.SyntheticKeyTransferAvailability
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.devicecore.DeviceSnapshot
import org.kryptopass.peers.LocalDecision

/**
 * Adapter connecting the debug backend facade (ConnectionOwner and LanDiscovery)
 * to the main UI contract (DeviceBackendBridge).
 */
class PairingDeviceBackendBridge(context: Context) : DeviceBackendBridge {
    private val appContext = context.applicationContext
    private val owner = ConnectionOwner.get(appContext)

    override fun isAvailable(): Boolean = true

    override fun attachUi(
        onStatus: (DeviceBackendStatus) -> Unit,
        requestSasApproval: (choices: List<SasEmoji>, onDecision: (DeviceSasDecision) -> Unit) -> Unit,
    ): AutoCloseable {
        val lease = owner.attachUi(object : ConnectionUi {
            override fun onStatus(status: PairingUiStatus) {
                val label = when (status) {
                    PairingUiStatus.NO_PROFILE -> "Crea un perfil de vinculación para empezar."
                    PairingUiStatus.PROFILE_READY -> "Perfil listo"
                    PairingUiStatus.PROFILE_ERROR -> "Error de perfil"
                    PairingUiStatus.TRUST_ERROR -> "Error de base de confianza"
                    PairingUiStatus.MAINTENANCE -> "Cerrando la sesión y eliminando los datos de vinculación…"
                    PairingUiStatus.LOADING_PROFILE -> "Cargando perfil..."
                    PairingUiStatus.CONNECTING -> "Conectando con Desktop..."
                    PairingUiStatus.HANDSHAKE -> "Estableciendo canal Noise..."
                    PairingUiStatus.VERIFYING_IDENTITY -> "Verificando identidad..."
                    PairingUiStatus.AWAITING_SAS -> "Esperando verificación de emojis..."
                    PairingUiStatus.CONFIRMING -> "Confirmando emparejamiento..."
                    PairingUiStatus.SAVING_TRUST -> "Guardando dispositivo confiable..."
                    PairingUiStatus.TRUSTED -> "¡Dispositivo vinculado y de confianza!"
                    PairingUiStatus.RECONNECTED -> "Reconectado exitosamente"
                    PairingUiStatus.REJECTED -> "Vinculación rechazada"
                    PairingUiStatus.EXPIRED -> "Código expirado"
                    PairingUiStatus.CANCELLED -> "Cancelado"
                    PairingUiStatus.TIMED_OUT -> "Tiempo de espera agotado"
                    PairingUiStatus.INVALID_CODE -> "Código no válido. Copia el código completo o escanea el QR de Desktop."
                    PairingUiStatus.NEEDS_PAIRING -> "No hay una vinculación guardada con este Desktop. En Desktop pulsa «Vincular dispositivo» y escanea el nuevo QR."
                    PairingUiStatus.WRONG_DEVICE -> "Este código no es la reconexión del dispositivo seleccionado. Genera uno nuevo en Desktop."
                    PairingUiStatus.FAILED -> "Error en la conexión"
                    PairingUiStatus.TURN_UNAVAILABLE -> "TURN no está configurado o no pudo entregar credenciales."
                    PairingUiStatus.CONNECTION_ERROR -> "Error de red"
                    PairingUiStatus.CLOSING -> "Cerrando conexión..."
                    PairingUiStatus.CLOSED -> "Conexión cerrada"
                }
                onStatus(DeviceBackendStatus(status.name.lowercase(), label, status in setOf(
                    PairingUiStatus.MAINTENANCE, PairingUiStatus.LOADING_PROFILE, PairingUiStatus.CONNECTING,
                    PairingUiStatus.HANDSHAKE, PairingUiStatus.VERIFYING_IDENTITY,
                    PairingUiStatus.AWAITING_SAS, PairingUiStatus.CONFIRMING,
                    PairingUiStatus.SAVING_TRUST, PairingUiStatus.CLOSING,
                ), profileMissing = owner.isProfileMissing()))
            }

            override fun requestSasApproval(choices: List<SasEmoji>): CompletionStage<LocalDecision> {
                val future = CompletableFuture<LocalDecision>()
                requestSasApproval(choices) { decision ->
                    val local = when (decision) {
                        DeviceSasDecision.ACCEPT -> LocalDecision.ACCEPT
                        DeviceSasDecision.REJECT -> LocalDecision.REJECT
                        DeviceSasDecision.CANCEL -> LocalDecision.CANCEL
                    }
                    future.complete(local)
                }
                return future
            }
        })
        return AutoCloseable { lease.close() }
    }

    override fun observeDevices(observer: (DeviceSnapshot?) -> Unit): AutoCloseable {
        val active = AtomicBoolean(true)
        val main = Handler(Looper.getMainLooper())
        val sub = owner.observeDevices { snapshot ->
            main.post { if (active.get()) observer(snapshot) }
        }
        return AutoCloseable { active.set(false); sub.close() }
    }

    override fun observeSyntheticKeyTransfer(observer: (SyntheticKeyTransferSnapshot?) -> Unit): AutoCloseable =
        owner.observeSyntheticKeyTransfer(observer)

    override fun syntheticKeyTransferAvailability(): SyntheticKeyTransferAvailability =
        owner.syntheticKeyTransferAvailability()

    override fun setSyntheticKeyTransferForeground(foreground: Boolean) =
        owner.setSyntheticKeyTransferForeground(foreground)

    override fun decideSyntheticKeyTransfer(transferId: String, accept: Boolean): Boolean =
        owner.decideSyntheticKeyTransfer(transferId, accept)

    override fun importSyntheticKeyTransfer(
        transferId: String,
        passphrase: CharArray,
        authenticate: AuthenticateVault,
    ) = owner.importSyntheticKeyTransfer(transferId, passphrase, authenticate)

    override fun cancelSyntheticKeyTransfer(transferId: String) = owner.cancelSyntheticKeyTransfer(transferId)

    override fun cancelSyntheticKeyTransferForBackground() = owner.cancelSyntheticKeyTransferForBackground()

    override fun networkPrivacyState(): DeviceNetworkPrivacyState = owner.networkPrivacyState()

    override fun observeNetworkPrivacy(observer: (DeviceNetworkPrivacyState) -> Unit): AutoCloseable =
        owner.observeNetworkPrivacy(observer)

    override fun updateNetworkPrivacy(settings: DeviceNetworkPrivacySettings): Boolean =
        owner.updateNetworkPrivacy(settings)

    override fun connectionDetails(deviceId: DeviceId): org.kryptopass.android.ui.DeviceConnectionDetails? {
        val info = owner.connectionInfo(deviceId) ?: return null
        val route = when (info.route) {
            org.kryptopass.peers.ConnectionRoute.LOCAL -> "LAN"
            org.kryptopass.peers.ConnectionRoute.DIRECT -> "Directo"
            org.kryptopass.peers.ConnectionRoute.TURN -> "TURN"
        }
        val family = when (info.family) {
            org.kryptopass.peers.ConnectionFamily.IPV4 -> "IPv4"
            org.kryptopass.peers.ConnectionFamily.IPV6 -> "IPv6"
            org.kryptopass.peers.ConnectionFamily.MIXED -> "IPv4 / IPv6"
            org.kryptopass.peers.ConnectionFamily.UNKNOWN -> null
        }
        return org.kryptopass.android.ui.DeviceConnectionDetails(route, family)
    }

    override fun createProfile() = owner.createProfile()

    override fun inspectInvitation(code: String): DeviceInvitationPreview? = owner.inspectInvitation(code)

    override fun connect(code: String, manualHost: String, expectedDeviceId: DeviceId?) {
        owner.connect(code, null, manualHost, expectedDeviceId)
    }

    override fun forgetDevice(deviceId: DeviceId) = owner.forgetDevice(deviceId)
    override fun resetProfile() = owner.resetProfile()
    override fun cancel() = owner.cancel()

    override fun disconnect() {
        owner.disconnect()
    }

    override fun disconnectDevice(deviceId: DeviceId): Boolean {
        return owner.disconnectDevice(deviceId)
    }

    override fun reconnectDevice(deviceId: DeviceId): Boolean = owner.reconnectDevice(deviceId)

    override fun lastReconnectFailure(): String? = owner.lastReconnectFailure

    override fun reconnectRequiresLanPermission(deviceId: DeviceId): Boolean =
        owner.reconnectRequiresLanPermission(deviceId)

    override fun resumeConnections() = owner.resumeConnections()

    override fun setHostingForeground(foreground: Boolean) = owner.setHostingForeground(foreground)
    override fun inviteDevice(onState: (org.kryptopass.android.ui.HostInvitationState) -> Unit) = owner.inviteDevice(onState)
    override fun hostsInBackground(): Boolean = HostingService.isEnabled(appContext)
    override fun setHostsInBackground(enabled: Boolean) = HostingService.setEnabled(appContext, enabled)

    override fun refreshProfileState() {
        owner.refreshProfileState()
    }

    override fun startDiscovery(
        onEndpointsChanged: (List<DiscoveredDesktop>) -> Unit,
        onError: () -> Unit,
    ): AutoCloseable {
        if (!owner.isLanAllowedByPolicy()) {
            onError()
            return AutoCloseable { }
        }
        val networkGeneration = owner.networkPrivacyState().generation
        val active = AtomicBoolean(true)
        val discovery = LanDiscovery(appContext, object : LanDiscovery.Listener {
            override fun onEndpointsChanged(endpoints: List<LanPeerEndpoint>) {
                if (active.get() && owner.networkPrivacyState().generation == networkGeneration &&
                    owner.isLanAllowedByPolicy()
                ) {
                    onEndpointsChanged(endpoints.map { DiscoveredDesktop(it.serviceName, it.host, it.port) })
                }
            }

            override fun onError() {
                if (active.get()) onError()
            }
        })
        val policyLease = owner.observeNetworkPrivacy { state ->
            if (state.generation != networkGeneration && active.compareAndSet(true, false)) {
                discovery.close()
                onEndpointsChanged(emptyList())
                onError()
            }
        }
        discovery.start()
        return AutoCloseable {
            if (active.compareAndSet(true, false)) discovery.close()
            policyLease.close()
        }
    }
}
