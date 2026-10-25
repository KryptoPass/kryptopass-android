package org.kryptopass.android.sync

import okio.ByteString
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.TrustSource

/** Explicit per-peer opt-in. The controller borrows the ledger and never closes its store. */
class DebugSyncLedgerBinding(
    val ledger: SyncLedger,
    val trust: TrustSource,
    val openPgpFingerprint: ByteString,
    /** True when the peer's hello must carry exactly [openPgpFingerprint] (legacy bindings only). */
    val strictPeerFingerprint: Boolean = true,
    /** True for the user's real vault, whose Sync pauses while the phone holds no private key. */
    val realVault: Boolean = false,
) {
    override fun toString(): String = "DebugSyncLedgerBinding([redacted])"
}
