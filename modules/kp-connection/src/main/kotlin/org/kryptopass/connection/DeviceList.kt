package org.kryptopass.connection

import java.security.MessageDigest
import org.kryptopass.devices.AuthorizedDeviceIdentity
import org.kryptopass.devices.DeviceDirectory
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.PublicIdentity
import org.kryptopass.peers.TrustRepository
import org.kryptopass.peers.TrustStoreException

// The list of devices that comes out of the stored trust.

internal fun Controller.prepareTrust(identity: DeviceIdentity): PairingStatus = try {
    refreshDeviceDirectory(trustRepository(identity))
    PairingStatus.PROFILE_READY
} catch (_: TrustStoreException) {
    PairingStatus.TRUST_ERROR
}

internal fun Controller.refreshDeviceDirectory(trust: TrustRepository): DeviceDirectory {
    val localId = trust.localDeviceId()
    try {
        val identities = trustStore.peers(localId).map { peer -> directoryIdentity(peer) }
        val directory: DeviceDirectory
        var created = false
        synchronized(operationLock) {
            val current = deviceDirectory
            if (current == null) {
                directory = DeviceDirectory(localId)
                deviceDirectory = directory
                created = true
            } else {
                val currentLocalId = current.snapshot().localDeviceId.copyBytes()
                try {
                    if (!MessageDigest.isEqual(currentLocalId, localId)) throw TrustStoreException()
                } finally {
                    currentLocalId.fill(0)
                }
                directory = current
            }
        }
        directory.replaceTrusted(identities)
        if (created) {
            android.util.Log.i("KryptoPassPairing", "Device directory created peers=${identities.size}")
            val subscription = directory.subscribe { publishDevices(directory, it) }
            synchronized(operationLock) {
                if (deviceDirectory === directory) deviceDirectorySubscription = subscription
                else subscription.close()
            }
        }
        return directory
    } finally {
        localId.fill(0)
    }
}

private fun directoryIdentity(peer: PublicIdentity): AuthorizedDeviceIdentity {
    val id = peer.deviceId()
    val signing = peer.signingPublicKey()
    val static = peer.staticPublicKey()
    return try {
        AuthorizedDeviceIdentity(id, signing, static)
    } finally {
        id.fill(0)
        signing.fill(0)
        static.fill(0)
    }
}
