package org.kryptopass.android.ui

import android.content.Context
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.devicecore.DeviceId

/** Foreground-only projections for the explicitly selected PUBLIC synthetic vault. */
class SyntheticSyncSnapshot(
    val enabled: Boolean,
    val revisionCount: Int = 0,
    val phase: String = "Pendiente de activar",
    val entries: List<LocalVaultEntry> = emptyList(),
    val automaticRounds: Boolean = false,
) {
    override fun toString(): String = "SyntheticSyncSnapshot([redacted])"
}

interface SyntheticSyncBridge {
    /** Fixed actions only; this surface cannot import user keys or accept arbitrary plaintext. */
    fun run(deviceId: DeviceId, action: String, recordId: String?, callback: (SyntheticSyncSnapshot?, String?) -> Unit)
}

object SyntheticSyncBridgeProvider {
    fun get(context: Context): SyntheticSyncBridge? {
        if (!BuildConfig.DEBUG || android.os.Build.VERSION.SDK_INT < 28) return null
        return try {
            Class.forName("org.kryptopass.android.sync.DebugSyntheticSyncBridge")
                .getConstructor(Context::class.java).newInstance(context.applicationContext) as SyntheticSyncBridge
        } catch (_: Exception) { null }
    }
}
