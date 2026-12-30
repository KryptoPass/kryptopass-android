package org.kryptopass.connection

import android.util.Log
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.devices.DeviceId
import org.kryptopass.peers.Identities
import org.kryptopass.peers.OwnIdentity
import org.kryptopass.peers.TrustRepository
import org.kryptopass.peers.TrustStore
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.peers.Trusted

/** The trust for [Forgetting], with the identity of this phone. @param changed the list of who is trusted is another. */
internal class IdentityLeaving(
    private val trust: TrustStore,
    private val identities: Identities,
    private val changed: (TrustRepository) -> Unit,
) : Leaving {
    override fun leave(device: DeviceId) {
        val own = own() ?: throw TrustStoreException()
        trust.leave(own, device.asBytes())
        // It is already not trusted: a list on screen that lags does not undo that.
        runCatching { changed(trust.of(own)) }
            .onFailure { Log.w("KryptoPassPairing", "Device list not refreshed reason=${it.javaClass.simpleName}") }
    }

    override fun left(device: DeviceId) = trust.left(own() ?: throw TrustStoreException(), device.asBytes())

    override fun all(): Set<DeviceId>? {
        val own = when (val found = identities.read()) {
            OwnIdentity.None -> return emptySet()
            is OwnIdentity.Ready -> found.identity.use { it.publicIdentity().deviceId() }
            else -> return null
        }
        val known = trust.open(own) as? Trusted.Known ?: return null
        return known.leaving.mapTo(HashSet()) { DeviceId(it.toByteArray()) }
    }

    private fun own(): ByteArray? =
        (identities.read() as? OwnIdentity.Ready)?.identity?.use { it.publicIdentity().deviceId() }

    private fun DeviceId.asBytes(): ByteString = copyBytes().toByteString()
}
