package org.kryptopass.android.ui

import android.content.Context
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.vault.SyncedVaultRepository
import org.kryptopass.devicecore.DeviceId

/** Public state of the user's vault Sync with one Desktop; never contains vault contents. */
data class VaultSyncStatus(
    /** True while Sync is on for the Desktop, including while it waits for Desktop or is paused. */
    val enabled: Boolean,
    /** Only a binding that predates opaque vault IDs records a fingerprint. */
    val enabledFingerprint: String?,
    val phase: String,
)

/** Result of [VaultSyncBridge.prepare]; [repository] is null when Sync waits for Desktop's vault ID. */
class PreparedVaultSync(val repository: SyncedVaultRepository?)

/** Phase texts shared by the backend and the screens. */
object VaultSyncPhases {
    const val WAITING_DESKTOP = "Esperando a Desktop…"
    const val DESKTOP_NOT_ENABLED = "Desktop todavía no activó la sincronización para este teléfono."
    const val WAITING_RESPONSE = "Esperando la respuesta de Desktop…"
    const val PEER_CHANGED = "Desktop cambió su vínculo de Sync"
    const val PAUSED_NO_KEYS = "En pausa: este teléfono no tiene claves"
}

/**
 * Sync of the user's vault with paired Desktops. Every callback runs on the main thread and
 * receives null when the action failed; failures never expose details.
 */
interface VaultSyncBridge {
    fun status(deviceId: DeviceId, callback: (VaultSyncStatus?) -> Unit)

    /** Returns what enabling [deviceId] needs, before the opt-in is recorded; null on failure. */
    fun prepare(deviceId: DeviceId, fingerprint: String, callback: (PreparedVaultSync?) -> Unit)

    /** Records the opt-in and starts exchanging revisions, once the local vault is in the ledger. */
    fun activate(deviceId: DeviceId, fingerprint: String)

    fun disable(deviceId: DeviceId, callback: (Boolean?) -> Unit)

    /** Renegotiates the session now, without toggling Sync. */
    fun retry(deviceId: DeviceId, callback: (Boolean?) -> Unit)

    /** Re-adopts Desktop's vault link from scratch; the old ledger stays on disk. */
    fun resync(deviceId: DeviceId, callback: (Boolean?) -> Unit)

    /** Accepts the new vault link Desktop announced; the next session adopts it. */
    fun acceptVaultChange(deviceId: DeviceId, callback: (Boolean?) -> Unit)

    /** The adapter to bind when some trusted Desktop syncs [fingerprint], or null. */
    fun repository(fingerprint: String, callback: (SyncedVaultRepository?) -> Unit)
}

object VaultSyncBridgeProvider {
    fun get(context: Context): VaultSyncBridge? {
        if (!BuildConfig.DEBUG || android.os.Build.VERSION.SDK_INT < 28) return null
        return try {
            Class.forName("org.kryptopass.android.sync.DebugVaultSyncBridge")
                .getConstructor(Context::class.java).newInstance(context.applicationContext) as VaultSyncBridge
        } catch (_: Exception) { null }
    }
}
