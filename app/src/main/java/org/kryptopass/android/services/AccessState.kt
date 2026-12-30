package org.kryptopass.android.services

import org.kryptopass.android.start.Start
import org.kryptopass.screens.api.Access

/** What the screens show for what there is. @param open the key of the vault is not locked. */
internal fun accessState(start: Start, open: Boolean): Access.State = when (start) {
    Start.Reading -> Access.State.Loading
    is Start.Empty -> Access.State.Missing
    is Start.Ready -> if (open) Access.State.Open else Access.State.Closed
    is Start.KeyMissing -> Access.State.KeyMissing
    Start.VaultMissing -> Access.State.VaultMissing
    Start.KeysDamaged -> Access.State.Damaged
    is Start.VaultUnreadable -> when (start.why) {
        Start.Why.Damaged -> Access.State.VaultDamaged
        Start.Why.OtherVersion -> Access.State.VaultOtherVersion
        Start.Why.Unreadable -> Access.State.VaultUnreadable
    }
}
