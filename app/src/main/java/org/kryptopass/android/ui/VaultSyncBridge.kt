package org.kryptopass.android.ui

import android.content.Context
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.vault.SyncedVaultRepository
import org.kryptopass.devicecore.DeviceId

/** Public state of the user's vault Sync with one Desktop; never contains vault contents. */
data class VaultSyncStatus(
    val enabledFingerprint: String?,
    val phase: String,
)

/**
 * Sync of the user's vault with paired Desktops. Every callback runs on the main thread and
 * receives null when the action failed; failures never expose details.
 */
interface VaultSyncBridge {
    fun status(deviceId: DeviceId, callback: (VaultSyncStatus?) -> Unit)

    /** Returns the adapter for enabling [deviceId], before the opt-in is recorded. */
    fun prepare(deviceId: DeviceId, fingerprint: String, callback: (SyncedVaultRepository?) -> Unit)

    /** Records the opt-in and starts exchanging revisions, once the local vault is in the ledger. */
    fun activate(deviceId: DeviceId, fingerprint: String)

    fun disable(deviceId: DeviceId, callback: (Boolean?) -> Unit)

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
