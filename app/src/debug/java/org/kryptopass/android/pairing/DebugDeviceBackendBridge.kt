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
import org.kryptopass.pairinglab.LocalDecision

/**
 * Adapter connecting the debug backend facade (DebugConnectionOwner and DebugLanDiscovery)
 * to the main UI contract (DeviceBackendBridge).
 */
class DebugDeviceBackendBridge(context: Context) : DeviceBackendBridge {
    private val appContext = context.applicationContext
    private val owner = DebugConnectionOwner.get(appContext)

    override fun isAvailable(): Boolean = true

    override fun attachUi(
        onStatus: (DeviceBackendStatus) -> Unit,
        requestSasApproval: (choices: List<SasEmoji>, onDecision: (DeviceSasDecision) -> Unit) -> Unit,
    ): AutoCloseable {
        val lease = owner.attachUi(object : DebugConnectionUi {
            override fun onStatus(status: PairingLabUiStatus) {
                val label = when (status) {
                    PairingLabUiStatus.NO_PROFILE -> "Crea un perfil de vinculación para empezar."
                    PairingLabUiStatus.PROFILE_READY -> "Perfil listo"
                    PairingLabUiStatus.PROFILE_ERROR -> "Error de perfil"
                    PairingLabUiStatus.TRUST_ERROR -> "Error de base de confianza"
                    PairingLabUiStatus.MAINTENANCE -> "Cerrando la sesión y eliminando los datos de vinculación…"
                    PairingLabUiStatus.LOADING_PROFILE -> "Cargando perfil..."
                    PairingLabUiStatus.CONNECTING -> "Conectando con Desktop..."
                    PairingLabUiStatus.HANDSHAKE -> "Estableciendo canal Noise..."
                    PairingLabUiStatus.VERIFYING_IDENTITY -> "Verificando identidad..."
                    PairingLabUiStatus.AWAITING_SAS -> "Esperando verificación de emojis..."
                    PairingLabUiStatus.CONFIRMING -> "Confirmando emparejamiento..."
                    PairingLabUiStatus.SAVING_TRUST -> "Guardando dispositivo confiable..."
                    PairingLabUiStatus.TRUSTED -> "¡Dispositivo vinculado y de confianza!"
                    PairingLabUiStatus.RECONNECTED -> "Reconectado exitosamente"
                    PairingLabUiStatus.REJECTED -> "Vinculación rechazada"
                    PairingLabUiStatus.EXPIRED -> "Código expirado"
                    PairingLabUiStatus.CANCELLED -> "Cancelado"
                    PairingLabUiStatus.TIMED_OUT -> "Tiempo de espera agotado"
                    PairingLabUiStatus.INVALID_CODE -> "Código no válido. Copia el código completo o escanea el QR de Desktop."
                    PairingLabUiStatus.NEEDS_PAIRING -> "No hay una vinculación guardada con este Desktop. En Desktop pulsa «Vincular dispositivo» y escanea el nuevo QR."
                    PairingLabUiStatus.WRONG_DEVICE -> "Este código no es la reconexión del dispositivo seleccionado. Genera uno nuevo en Desktop."
                    PairingLabUiStatus.FAILED -> "Error en la conexión"
                    PairingLabUiStatus.TURN_UNAVAILABLE -> "TURN no está configurado o no pudo entregar credenciales."
                    PairingLabUiStatus.CONNECTION_ERROR -> "Error de red"
                    PairingLabUiStatus.CLOSING -> "Cerrando conexión..."
                    PairingLabUiStatus.CLOSED -> "Conexión cerrada"
                }
                onStatus(DeviceBackendStatus(status.name.lowercase(), label, status in setOf(
                    PairingLabUiStatus.MAINTENANCE, PairingLabUiStatus.LOADING_PROFILE, PairingLabUiStatus.CONNECTING,
                    PairingLabUiStatus.HANDSHAKE, PairingLabUiStatus.VERIFYING_IDENTITY,
                    PairingLabUiStatus.AWAITING_SAS, PairingLabUiStatus.CONFIRMING,
                    PairingLabUiStatus.SAVING_TRUST, PairingLabUiStatus.CLOSING,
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
            org.kryptopass.pairinglab.LabConnectionRoute.LOCAL -> "LAN"
            org.kryptopass.pairinglab.LabConnectionRoute.DIRECT -> "Directo"
            org.kryptopass.pairinglab.LabConnectionRoute.TURN -> "TURN"
        }
        val family = when (info.family) {
            org.kryptopass.pairinglab.LabConnectionFamily.IPV4 -> "IPv4"
            org.kryptopass.pairinglab.LabConnectionFamily.IPV6 -> "IPv6"
            org.kryptopass.pairinglab.LabConnectionFamily.MIXED -> "IPv4 / IPv6"
            org.kryptopass.pairinglab.LabConnectionFamily.UNKNOWN -> null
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

    override fun reconnectRequiresLanPermission(deviceId: DeviceId): Boolean =
        owner.reconnectRequiresLanPermission(deviceId)

    override fun resumeConnections() = owner.resumeConnections()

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
        val discovery = DebugLanDiscovery(appContext, object : DebugLanDiscovery.Listener {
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
