package org.kryptopass.android.ui

import android.content.Context
import org.kryptopass.android.vault.AuthenticateVault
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

/** Why a "show my code" invitation ended without pairing. */
enum class HostInvitationFailure {
    /** Another pairing operation owns the controller. */
    BUSY,
    /** Neither the local network nor the relay could be reached. */
    NO_NETWORK,
    PROFILE,
    TRUST,
    CONNECTION,
    REJECTED,
    UNAVAILABLE,
}

/**
 * Lifecycle of one "show my code" invitation. Delivered on the main thread, in order, and
 * always ending in exactly one terminal state; nothing is delivered after it.
 */
sealed interface HostInvitationState {
    val terminal: Boolean get() = false

    data object Preparing : HostInvitationState
    /** [code] is the QR text; it is a secret and must never be logged. */
    data class Ready(val code: String, val expiresAtMillis: Long, val relayLost: Boolean = false) : HostInvitationState {
        override fun toString() = "Ready(expiresAtMillis=$expiresAtMillis, relayLost=$relayLost)"
    }
    /** A device answered the invitation; the code is spent. */
    data object Connecting : HostInvitationState
    /** Both sides compare emojis; the SAS dialog owns the screen. */
    data object Verifying : HostInvitationState
    data object Paired : HostInvitationState { override val terminal get() = true }
    data object Expired : HostInvitationState { override val terminal get() = true }
    data object Cancelled : HostInvitationState { override val terminal get() = true }
    data class Failed(val reason: HostInvitationFailure) : HostInvitationState {
        override val terminal get() = true
    }
}

/** Handle for one invitation. Cancelling is idempotent and never touches other sessions. */
fun interface HostInvitation : AutoCloseable {
    fun cancel()
    override fun close() = cancel()
}

enum class SyntheticKeyTransferPhase {
    OFFERED,
    RECEIVING,
    IMPORT_READY,
    IMPORTING,
    COMPLETE,
    REJECTED,
    FAILED,
    UNCERTAIN;

    val finished: Boolean get() = this == COMPLETE || this == REJECTED || this == FAILED || this == UNCERTAIN
}

/** Public presentation state only. Secret-key and challenge bytes never enter this type. */
data class SyntheticKeyTransferSnapshot(
    val transferId: String,
    val phase: SyntheticKeyTransferPhase,
    val fingerprint: String,
    val totalSize: Int,
    val senderLabel: String,
    val message: String? = null,
    /** True when the offer is the sender's vault identity, not the synthetic fixture. */
    val vaultIdentity: Boolean = false,
    /** Hex id of the sending device, to show the name the person knows it by. */
    val senderDeviceId: String = "",
    /** Sync was turned on together with this key. */
    val syncEnabled: Boolean = false,
) {
    override fun toString(): String =
        "SyntheticKeyTransferSnapshot(transferId=<redacted>, phase=$phase, fingerprint=<redacted>, totalSize=$totalSize)"
}

/** Local-only explanation for whether this debug build can receive its synthetic fixture. */
data class SyntheticKeyTransferAvailability(val ready: Boolean, val reason: String?)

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

/** The two network settings, persisted locally and never supplied by a QR or remote peer. */
data class DeviceNetworkPrivacySettings(
    /** Internet only through a VPN. */
    val vpnOnly: Boolean = false,
    /** The local network also while a VPN is on, if the VPN allows it. */
    val lanWithVpn: Boolean = true,
    /** Debug builds only: every Internet path through TURN. */
    val relayOnly: Boolean = false,
)

enum class DeviceNetworkRoute {
    NONE,
    WIFI,
    MOBILE,
    ETHERNET,
    VPN,
    OTHER,
    UNKNOWN,
}

enum class DeviceNetworkBlockReason {
    NONE,
    DEFAULT_ROUTE_UNAVAILABLE,
    INTERNET_UNAVAILABLE,
    VPN_REQUIRED,
    VPN_COVERAGE_UNVERIFIABLE,
    AMBIGUOUS_ROUTE,
    NETWORK_INVENTORY_UNAVAILABLE,
    SETTINGS_STORAGE_UNAVAILABLE,
}

/** Safe, address-free view of the effective route and the applied local policy. */
data class DeviceNetworkPrivacyState(
    val settings: DeviceNetworkPrivacySettings,
    val route: DeviceNetworkRoute,
    val vpnDetected: Boolean,
    val lanAllowed: Boolean,
    val internetAllowed: Boolean,
    val blockReason: DeviceNetworkBlockReason,
    val generation: Long,
)

interface DeviceBackendBridge {
    fun isAvailable(): Boolean
    fun attachUi(
        onStatus: (DeviceBackendStatus) -> Unit,
        requestSasApproval: (choices: List<SasEmoji>, onDecision: (DeviceSasDecision) -> Unit) -> Unit,
    ): AutoCloseable

    fun observeDevices(observer: (DeviceSnapshot?) -> Unit): AutoCloseable
    fun observeSyntheticKeyTransfer(observer: (SyntheticKeyTransferSnapshot?) -> Unit): AutoCloseable =
        AutoCloseable { }
    fun syntheticKeyTransferAvailability(): SyntheticKeyTransferAvailability? = null
    /** Activity foreground signal gates local approval/import, never the authenticated session. */
    fun setSyntheticKeyTransferForeground(foreground: Boolean) = Unit
    fun decideSyntheticKeyTransfer(transferId: String, accept: Boolean): Boolean = false
    fun importSyntheticKeyTransfer(
        transferId: String,
        passphrase: CharArray,
        /** Also turns Sync on with the sender once the key is stored. */
        sync: Boolean,
        authenticate: AuthenticateVault,
    ) {
        passphrase.fill('\u0000')
    }
    fun cancelSyntheticKeyTransfer(transferId: String) = Unit
    fun cancelSyntheticKeyTransferForBackground() = Unit
    fun networkPrivacyState(): DeviceNetworkPrivacyState? = null
    fun observeNetworkPrivacy(observer: (DeviceNetworkPrivacyState) -> Unit): AutoCloseable = AutoCloseable { }
    fun updateNetworkPrivacy(settings: DeviceNetworkPrivacySettings): Boolean = false
    /** Actual selected carrier path; empty when not connected or not observed yet. */
    fun connectionLabel(deviceId: DeviceId): String? = connectionDetails(deviceId)?.transport
    fun connectionDetails(deviceId: DeviceId): DeviceConnectionDetails? = null

    fun createProfile()
    fun inspectInvitation(code: String): DeviceInvitationPreview?
    fun connect(code: String, expectedDeviceId: DeviceId? = null)
    /** Reconnects only to a persisted authorized identity; false means no attempt was started. */
    fun reconnectDevice(deviceId: DeviceId): Boolean
    /** Why the last [reconnectDevice] could not start, in one line for the user; null if unknown. */
    fun lastReconnectFailure(): String? = null
    /** Internet routes use system-default egress and must not prompt for local-network access. */
    fun reconnectRequiresLanPermission(deviceId: DeviceId): Boolean = true
    /** Resumes enabled connections without requesting permission or creating an identity. */
    fun resumeConnections()
    /** This device hosts known peers while the app is on screen. */
    fun setHostingForeground(foreground: Boolean) = Unit
    /** Issues an invitation for another device and reports its lifecycle through [onState]. */
    fun inviteDevice(onState: (HostInvitationState) -> Unit): HostInvitation {
        onState(HostInvitationState.Failed(HostInvitationFailure.UNAVAILABLE))
        return HostInvitation { }
    }
    /** The user's choice to keep accepting known peers with the app closed. */
    fun hostsInBackground(): Boolean = false
    fun setHostsInBackground(enabled: Boolean) = Unit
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
    fun get(context: Context): DeviceBackendBridge =
        org.kryptopass.android.pairing.PairingDeviceBackendBridge(context.applicationContext)
}
