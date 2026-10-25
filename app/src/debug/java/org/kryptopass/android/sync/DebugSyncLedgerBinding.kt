package org.kryptopass.android.sync

import okio.ByteString
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.TrustSource

/** Explicit per-peer opt-in. The controller borrows the ledger and never closes its store. */
class DebugSyncLedgerBinding(
    val ledger: SyncLedger,
    val trust: TrustSource,
    val openPgpFingerprint: ByteString,
) {
    override fun toString(): String = "DebugSyncLedgerBinding([redacted])"
}
