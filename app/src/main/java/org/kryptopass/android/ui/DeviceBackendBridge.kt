package org.kryptopass.android.ui

import android.content.Context
import org.kryptopass.android.BuildConfig
import org.kryptopass.core.protocol.SasEmoji
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.devicecore.DeviceSnapshot

/** Stable state from the backend; UI must never infer state from translated text. */
data class DeviceBackendStatus(
    val code: String,
    val message: String,
    val busy: Boolean = false,
    val profileMissing: Boolean = false,
)

enum class DeviceSasDecision {
    ACCEPT,
    REJECT,
    CANCEL,
}

data class DiscoveredDesktop(
    val serviceName: String,
    val host: String,
    val port: Int,
)

/** Safe connection metadata derived from a locally parsed invitation. */
data class DeviceInvitationPreview(
    val host: String,
    val port: Int,
    val reconnect: Boolean,
    val relayOrigin: String? = null,
) {
    override fun toString(): String =
        "DeviceInvitationPreview(host=$host, port=$port, reconnect=$reconnect, relayOrigin=$relayOrigin)"
}

/** Volatile presentation metadata; neither field grants authorization. */
data class DeviceConnectionDetails(val transport: String, val addressFamily: String?)

interface DeviceBackendBridge {
    fun isAvailable(): Boolean
    fun attachUi(
        onStatus: (DeviceBackendStatus) -> Unit,
        requestSasApproval: (choices: List<SasEmoji>, onDecision: (DeviceSasDecision) -> Unit) -> Unit,
    ): AutoCloseable

    fun observeDevices(observer: (DeviceSnapshot?) -> Unit): AutoCloseable
    /** Actual selected carrier path; empty when not connected or not observed yet. */
    fun connectionLabel(deviceId: DeviceId): String? = connectionDetails(deviceId)?.transport
    fun connectionDetails(deviceId: DeviceId): DeviceConnectionDetails? = null

    fun createProfile()
    fun inspectInvitation(code: String): DeviceInvitationPreview?
    fun connect(code: String, manualHost: String = "", expectedDeviceId: DeviceId? = null)
    /** Reconnects only to a persisted authorized identity; false means no attempt was started. */
    fun reconnectDevice(deviceId: DeviceId): Boolean
    /** Internet routes use system-default egress and must not prompt for local-network access. */
    fun reconnectRequiresLanPermission(deviceId: DeviceId): Boolean = true
    /** Resumes enabled connections without requesting permission or creating an identity. */
    fun resumeConnections()
    fun forgetDevice(deviceId: DeviceId)
    fun resetProfile()
    fun cancel()
    fun disconnect()
    fun disconnectDevice(deviceId: DeviceId): Boolean
    fun refreshProfileState()
    fun startDiscovery(
        onEndpointsChanged: (List<DiscoveredDesktop>) -> Unit,
        onError: () -> Unit,
    ): AutoCloseable
}

object DeviceBackendBridgeProvider {
    fun get(context: Context): DeviceBackendBridge? {
        if (!BuildConfig.DEBUG || android.os.Build.VERSION.SDK_INT < 28) return null
        return try {
            val clazz = Class.forName("org.kryptopass.android.pairing.DebugDeviceBackendBridge")
            val ctor = clazz.getConstructor(Context::class.java)
            ctor.newInstance(context.applicationContext) as DeviceBackendBridge
        } catch (_: Exception) {
            null
        }
    }
}
