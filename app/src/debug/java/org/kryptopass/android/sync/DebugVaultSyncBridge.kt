package org.kryptopass.android.sync

import android.content.Context
import org.kryptopass.android.pairing.DebugConnectionOwner
import org.kryptopass.android.ui.VaultSyncBridge
import org.kryptopass.android.ui.VaultSyncStatus
import org.kryptopass.android.vault.SyncedVaultRepository
import org.kryptopass.devicecore.DeviceId

class DebugVaultSyncBridge(context: Context) : VaultSyncBridge {
    private val owner = DebugConnectionOwner.get(context.applicationContext)

    override fun status(deviceId: DeviceId, callback: (VaultSyncStatus?) -> Unit) =
        owner.vaultSyncStatus(deviceId, callback)

    override fun prepare(deviceId: DeviceId, fingerprint: String, callback: (org.kryptopass.android.ui.PreparedVaultSync?) -> Unit) =
        owner.prepareVaultSync(deviceId, fingerprint, callback)

    override fun activate(deviceId: DeviceId, fingerprint: String) = owner.activateVaultSync(deviceId, fingerprint)

    override fun disable(deviceId: DeviceId, callback: (Boolean?) -> Unit) =
        owner.disableVaultSync(deviceId, callback)

    override fun retry(deviceId: DeviceId, callback: (Boolean?) -> Unit) = owner.retryVaultSync(deviceId, callback)

    override fun resync(deviceId: DeviceId, callback: (Boolean?) -> Unit) =
        owner.acceptVaultChange(deviceId, callback, requireOffer = false)

    override fun acceptVaultChange(deviceId: DeviceId, callback: (Boolean?) -> Unit) =
        owner.acceptVaultChange(deviceId, callback)

    override fun repository(fingerprint: String, callback: (SyncedVaultRepository?) -> Unit) =
        owner.vaultSyncRepository(fingerprint, callback)
}
