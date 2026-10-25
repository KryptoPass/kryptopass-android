package org.kryptopass.android.sync

import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.pairinglab.LabPublicIdentity
import org.kryptopass.pairinglab.TrustRepository
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncPublicIdentity
import org.kryptopass.sync.TrustSource

/** Borrows an already unlocked identity. Ownership and closing stay with the pairing profile. */
class PairingSyncIdentity(private val identity: LabIdentity) : SyncIdentity {
    override val publicIdentity: SyncPublicIdentity = publicForSync(identity)

    override fun sign(message: ByteArray): ByteArray = try {
        identity.sign(message)
    } catch (_: Exception) {
        throw SyncException(SyncError.INVALID_SIGNATURE)
    }

    override fun toString(): String = "PairingSyncIdentity([redacted])"
}

/** Reuses explicit pairing trust; receiving a revision never inserts an author here. */
class PairingSyncTrustSource(
    local: SyncPublicIdentity,
    private val peers: TrustRepository,
) : TrustSource {
    private val localIdentity = local

    init {
        try {
            if (peers.localDeviceId().toByteString() != local.deviceId) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
        } catch (error: SyncException) {
            throw error
        } catch (_: Exception) {
            throw SyncException(SyncError.STORAGE)
        }
    }

    override fun lookup(deviceId: ByteString): SyncPublicIdentity? {
        if (deviceId.size != 32) throw SyncException(SyncError.INVALID_REVISION)
        if (deviceId == localIdentity.deviceId) return localIdentity
        return try {
            peers.lookupTrustedPeer(deviceId.toByteArray())?.let { peer ->
                publicForSync(peer).also {
                    if (it.deviceId != deviceId) throw SyncException(SyncError.INVALID_SIGNATURE)
                }
            }
        } catch (error: SyncException) {
            throw error
        } catch (_: Exception) {
            throw SyncException(SyncError.STORAGE)
        }
    }

    override fun toString(): String = "PairingSyncTrustSource([redacted])"
}

private fun publicForSync(identity: LabIdentity): SyncPublicIdentity = try {
    publicForSync(identity.publicIdentity())
} catch (_: Exception) {
    throw SyncException(SyncError.INVALID_SIGNATURE)
}

fun syncPublicIdentity(identity: LabPublicIdentity): SyncPublicIdentity = try {
    identity.validate()
    SyncPublicIdentity(
        identity.deviceId().toByteString(),
        identity.signingPublicKey().toByteString(),
        identity.staticPublicKey().toByteString(),
    )
} catch (_: Exception) {
    throw SyncException(SyncError.INVALID_SIGNATURE)
}

private fun publicForSync(identity: LabPublicIdentity): SyncPublicIdentity = syncPublicIdentity(identity)
