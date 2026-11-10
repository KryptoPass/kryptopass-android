package org.kryptopass.android.pairing

import org.kryptopass.devicecore.DeviceSnapshot

internal class DeviceObserverSlot(private val observer: (DeviceSnapshot?) -> Unit) {
    private var disposed = false
    private var deliveredReadySnapshot = false
    private var lastRevision = -1L
    private var deliveredLoadingSnapshot = false

    @Synchronized
    fun deliver(value: DeviceSnapshot?) {
        if (disposed) return
        if (value == null) {
            if (deliveredReadySnapshot || deliveredLoadingSnapshot) return
            deliveredLoadingSnapshot = true
            invoke(value)
            return
        }
        if (value.revision <= lastRevision) return
        deliveredReadySnapshot = true
        lastRevision = value.revision
        invoke(value)
    }

    /**
     * A replaced directory restarts its revisions; forget the old ones so the screen
     * shows the new directory, or its absence, without having to resubscribe.
     */
    @Synchronized
    fun restart() {
        lastRevision = -1L
        deliveredReadySnapshot = false
        deliveredLoadingSnapshot = false
    }

    @Synchronized
    fun dispose(): Boolean {
        if (disposed) return false
        disposed = true
        return true
    }

    private fun invoke(value: DeviceSnapshot?) {
        try {
            observer(value)
        } catch (_: Exception) {
            // One future UI observer cannot interrupt directory delivery.
        }
    }
}
