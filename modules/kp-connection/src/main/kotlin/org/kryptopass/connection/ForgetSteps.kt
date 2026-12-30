package org.kryptopass.connection

import org.kryptopass.devices.DeviceCards
import org.kryptopass.devices.DeviceId
import org.kryptopass.devices.forgotten

// What is kept about a device, each cleaned by who keeps it.

/** Its permission to ask for remembered passphrases. The passphrases belong to the keys and stay. */
internal class PassphraseForgetting(private val approvals: () -> Approvals?) : ForgetStep {
    override suspend fun forget(device: DeviceId) {
        // Starting, there may be nobody to ask yet: it is not clean, and it is tried again before linking.
        checkNotNull(approvals()) { "approvals_not_ready" }.forgotten(deviceIdHex(device))
    }
}

internal class RoomForgetting(private val hosting: () -> DeviceHosting) : ForgetStep {
    override suspend fun forget(device: DeviceId) = check(hosting().forgetRooms(deviceIdHex(device))) { "room_not_removed" }
}

internal class SyncForgetting(private val vaultSync: VaultSync) : ForgetStep {
    override suspend fun forget(device: DeviceId) = vaultSync.disable(device)
}

internal class RouteForgetting(private val routes: RecoveryMetadataStore) : ForgetStep {
    override suspend fun forget(device: DeviceId) = check(routes.remove(device)) { "route_not_removed" }
}

/** The name stays: the history still says who wrote what. */
internal class CardForgetting(private val cards: DeviceCards) : ForgetStep {
    override suspend fun forget(device: DeviceId) = check(cards.change { it.forgotten(device) }) { "card_not_saved" }
}
