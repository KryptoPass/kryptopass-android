package org.kryptopass.connection

import kotlinx.coroutines.runBlocking
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.PublicIdentity
import org.kryptopass.peers.TrustRepository
import org.kryptopass.peers.TrustStore
import org.kryptopass.peers.TrustStoreException
import org.kryptopass.peers.Trusted

/** The trusted ones; the list is made, empty, if missing. @throws TrustStoreException if it cannot be said who they are */
internal fun TrustStore.peers(own: ByteArray): List<PublicIdentity> =
    (open(own) as? Trusted.Known)?.peers ?: throw TrustStoreException()

/** The trust as the core asks it, for this identity. */
internal fun Controller.trustRepository(identity: DeviceIdentity): TrustRepository {
    val local = identity.publicIdentity().deviceId()
    return try {
        trustStore.of(local)
    } finally {
        local.fill(0)
    }
}

/**
 * Ends the forgetting that was cut or failed, before linking and before looking for anybody. It blocks the worker.
 * @throws TrustStoreException if the list cannot be read: then nobody is linked or looked for.
 */
internal fun Controller.finishForgetting() {
    runBlocking { forgetting.finish() } ?: throw TrustStoreException()
}
