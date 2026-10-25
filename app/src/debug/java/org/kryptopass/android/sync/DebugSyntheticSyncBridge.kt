package org.kryptopass.android.sync

import android.content.Context
import org.kryptopass.android.pairing.DebugConnectionOwner
import org.kryptopass.android.ui.SyntheticSyncBridge
import org.kryptopass.android.ui.SyntheticSyncSnapshot
import org.kryptopass.devicecore.DeviceId

class DebugSyntheticSyncBridge(context: Context) : SyntheticSyncBridge {
    private val owner = DebugConnectionOwner.get(context.applicationContext)
    override fun run(deviceId: DeviceId, action: String, recordId: String?, callback: (SyntheticSyncSnapshot?, String?) -> Unit) =
        owner.runSyntheticSync(deviceId, action, recordId, callback)
}
