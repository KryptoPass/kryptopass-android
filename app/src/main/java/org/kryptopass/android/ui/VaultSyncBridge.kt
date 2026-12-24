package org.kryptopass.android.ui

import android.content.Context
import org.kryptopass.android.vault.VaultRepository
import org.kryptopass.devicecore.DeviceId

/** Public state of the vault's Sync with one paired device; never contains vault contents. */
data class VaultSyncStatus(
    /** True while Sync is on for the device, including while it waits or is paused. */
    val enabled: Boolean,
    val phase: String,
    /** Held keys that still have to authorize this phone. */
    val uncertified: List<String> = emptyList(),
    /** Held keys that revoked this phone's access. */
    val revoked: List<String> = emptyList(),
    /** Held keys the other device proved it has. */
    val peerKeys: List<String> = emptyList(),
    /** Changes of the other device kept out of the vault for lack of authorization. */
    val setAside: Int = 0,
)

/** Phase texts shared by the backend and the screens. */
object VaultSyncPhases {
    const val WAITING_DESKTOP = "Esperando al otro dispositivo…"
    const val DESKTOP_NOT_ENABLED = "El otro dispositivo todavía no activó la sincronización con este teléfono."
    const val WAITING_RESPONSE = "Esperando la respuesta del otro dispositivo…"
    const val UNAUTHORIZED = "Este teléfono no está autorizado"
    const val WAITING_AUTHORIZATION = "Esperando la autorización del otro dispositivo"
    const val PAUSED_NO_KEYS = "En pausa: este teléfono no tiene claves"
}

/**
 * This device's vault and its Sync with paired devices. Every callback runs on the main thread and
 * receives null when the action failed; failures never expose details.
 */
interface VaultSyncBridge {
    /** Certifies and revokes devices; blocking, off the main thread. */
    val authority: org.kryptopass.android.sync.DeviceAuthority

    fun status(deviceId: DeviceId, callback: (VaultSyncStatus?) -> Unit)

    /** Starts syncing the held keys with [deviceId]. */
    fun activate(deviceId: DeviceId)

    fun disable(deviceId: DeviceId, callback: (Boolean?) -> Unit)

    /** Renegotiates the session now, without toggling Sync. */
    fun retry(deviceId: DeviceId, callback: (Boolean?) -> Unit)

    /** This device's vault, created if it is new; null only if its identity is unavailable. */
    fun repository(callback: (VaultRepository?) -> Unit)
}

object VaultSyncBridgeProvider {
    fun get(context: Context): VaultSyncBridge =
        org.kryptopass.android.sync.PairingVaultSyncBridge(context.applicationContext)
}
