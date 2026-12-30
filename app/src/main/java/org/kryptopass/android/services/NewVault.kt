package org.kryptopass.android.services

import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.done
import org.kryptopass.settings.VaultDate
import org.kryptopass.store.NewVaultResult
import org.kryptopass.store.VaultFile
import org.kryptopass.store.VaultPlace

/**
 * Leaves a vault that the key about to be kept can open, or says why not. It never keeps the key.
 *
 * Only for entering the app when no key of the phone opens the vault, with the person in front.
 */
internal class NewVault(private val place: VaultPlace, private val date: VaultDate, private val change: VaultChange) {
    /** Only looks. @param fingerprint of the key that comes. Null: one that is made now. */
    suspend fun fits(fingerprint: String?): Outcome<Unit> = fits(place.look(), fingerprint)

    suspend fun before(fingerprint: String?): Outcome<Unit> {
        val found = place.look()
        val fits = fits(found, fingerprint)
        // Sync is not turned off where there is nothing to make.
        if (fits !is Outcome.Done || found != VaultFile.Absent) return fits
        return change { create(fingerprint) } ?: Outcome.Failed(NOT_CREATED)
    }

    private suspend fun create(fingerprint: String?): Outcome<Unit> {
        // Again: it may have arrived while the vault was being let go.
        val found = place.look()
        val fits = fits(found, fingerprint)
        if (fits !is Outcome.Done || found != VaultFile.Absent) return fits
        // The date of the last backup is of the vault that was here before.
        if (!date.forgetVault()) return Outcome.Failed(NOT_CREATED)
        return when (place.create(afterAnother = false)) {
            NewVaultResult.Done -> done
            NewVaultResult.WouldForget -> wouldForget(thereIsAVault = false)
            NewVaultResult.Failed -> Outcome.Failed(NOT_CREATED)
        }
    }

    private fun fits(found: VaultFile, fingerprint: String?): Outcome<Unit> = when (found) {
        VaultFile.Absent -> done
        is VaultFile.Present -> when {
            // Empty: what a cut between the vault and the key leaves.
            found.objects == 0 -> done
            fingerprint == null -> Outcome.Failed(textOf(R.string.app_vault_here_already))
            fingerprint.uppercase() in found.keys -> done
            else -> Outcome.Failed(textOf(R.string.app_vault_other_key))
        }
        VaultFile.Damaged, VaultFile.OtherVersion, VaultFile.Unreadable -> Outcome.Failed(textOf(R.string.app_vault_here_not_read))
    }

    private companion object { val NOT_CREATED get() = textOf(R.string.app_vault_not_created) }
}
