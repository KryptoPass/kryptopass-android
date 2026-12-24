package org.kryptopass.android.sync

import android.content.Context
import org.kryptopass.android.pairing.ConnectionOwner
import org.kryptopass.android.ui.VaultSyncBridge
import org.kryptopass.android.ui.VaultSyncStatus
import org.kryptopass.android.vault.VaultRepository
import org.kryptopass.devicecore.DeviceId

class PairingVaultSyncBridge(context: Context) : VaultSyncBridge {
    private val owner = ConnectionOwner.get(context.applicationContext)

    override val authority: DeviceAuthority get() = owner.deviceAuthority

    override fun status(deviceId: DeviceId, callback: (VaultSyncStatus?) -> Unit) =
        owner.vaultSyncStatus(deviceId, callback)

    override fun activate(deviceId: DeviceId) = owner.activateVaultSync(deviceId)

    override fun disable(deviceId: DeviceId, callback: (Boolean?) -> Unit) =
        owner.disableVaultSync(deviceId, callback)

    override fun retry(deviceId: DeviceId, callback: (Boolean?) -> Unit) = owner.retryVaultSync(deviceId, callback)

    override fun repository(callback: (VaultRepository?) -> Unit) = owner.vaultRepository(callback)
}
