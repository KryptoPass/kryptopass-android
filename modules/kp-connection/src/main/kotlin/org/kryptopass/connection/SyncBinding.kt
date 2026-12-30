package org.kryptopass.connection

import okio.ByteString
import org.kryptopass.sync.KeyTrust
import org.kryptopass.sync.SyncStore
import org.kryptopass.sync.TrustSource

/** What one peer's session syncs: this device's store and the keys routed to that peer. */
internal class SyncBinding(
    val store: SyncStore,
    val trust: TrustSource,
    val keyTrust: KeyTrust,
    val keys: List<ByteString>,
) {
    override fun toString(): String = "SyncBinding([redacted])"
}
