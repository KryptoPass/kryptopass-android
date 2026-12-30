package org.kryptopass.android.services

import org.kryptopass.android.R
import org.kryptopass.android.platform.textOf
import org.kryptopass.android.start.Start
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.done
import org.kryptopass.sealedfile.Turn
import org.kryptopass.settings.VaultDate
import org.kryptopass.store.NewVaultResult
import org.kryptopass.store.VaultFile
import org.kryptopass.store.VaultPlace

/** Changes the vault of the phone for an empty one. It deletes nothing. */
internal class OtherVault(
    private val place: VaultPlace, private val date: VaultDate, private val change: VaultChange, private val watch: StartWatch,
    private val thereAreKeys: suspend () -> Boolean,
) {
    /** Two taps go one at a time, and the second finds nothing left to do. What has begun ends. */
    private val turn = Turn()

    suspend fun setAside(): Outcome<Unit> = turn {
        val before = watch.look()
        if (!canSetAside(before)) return@turn nothingToSetAside(before)
        // Looked at again inside: waiting takes long, and meanwhile the key that opens it may arrive.
        change { watch.look().let { if (canSetAside(it)) leave() else nothingToSetAside(it) } } ?: Outcome.Failed(NOT_SET_ASIDE)
    }

    suspend fun startEmpty(): Outcome<Unit> = turn {
        val before = watch.look()
        if (before != Start.VaultMissing) return@turn nothingToStart(before)
        change { watch.look().let { if (it == Start.VaultMissing) begin() else nothingToStart(it) } } ?: Outcome.Failed(NOT_CREATED)
    }

    /** Never one that cannot be read right now: it may pass. */
    private fun canSetAside(start: Start): Boolean = start is Start.KeyMissing ||
        (start is Start.VaultUnreadable && start.why != Start.Why.Unreadable)

    private fun nothingToSetAside(start: Start): Outcome<Unit> = when (start) {
        is Start.Ready -> Outcome.Failed(textOf(R.string.app_vault_opens_now))
        is Start.Empty, Start.VaultMissing -> done
        else -> Outcome.Failed(NOT_SET_ASIDE)
    }

    private fun nothingToStart(start: Start): Outcome<Unit> = when (start) {
        is Start.Ready, is Start.Empty -> done
        else -> Outcome.Failed(NOT_CREATED)
    }

    /** What is answered is what there is after, not what each step said: it may have done it and failed to make sure of it. */
    private suspend fun leave(): Outcome<Unit> {
        if (!date.forgetVault()) return Outcome.Failed(NOT_SET_ASIDE)
        val aside = place.setAside()
        if (aside == NewVaultResult.WouldForget) return wouldForget(thereIsAVault = true)
        // Without publishing: with keys and no vault yet, the screens would show for a moment that it is missing.
        val gone = place.look() == VaultFile.Absent
        val lost = gone && thereAreKeys() && place.create(afterAnother = true) == NewVaultResult.WouldForget
        // From here on every way out has looked: the screens must not stay with the vault that was set aside.
        val now = watch.look()
        if (lost) return wouldForget(thereIsAVault = false)
        return when {
            now is Start.Empty -> done
            now == Start.VaultMissing -> Outcome.Failed(NOT_CREATED)
            now is Start.Ready && gone -> done
            else -> Outcome.Failed(NOT_SET_ASIDE)
        }
    }

    private suspend fun begin(): Outcome<Unit> {
        if (!date.forgetVault()) return Outcome.Failed(NOT_CREATED)
        if (place.create(afterAnother = true) == NewVaultResult.WouldForget) return wouldForget(thereIsAVault = false)
        return if (watch.look() is Start.Ready) done else Outcome.Failed(NOT_CREATED)
    }

    private companion object {
        val NOT_SET_ASIDE get() = textOf(R.string.app_vault_not_set_aside)
        val NOT_CREATED get() = textOf(R.string.app_vault_not_created)
    }
}
