package org.kryptopass.android.services

import java.io.IOException
import java.time.LocalDate
import org.kryptopass.android.R
import org.kryptopass.android.platform.Confirm
import org.kryptopass.android.platform.Windows
import org.kryptopass.android.platform.textOf
import org.kryptopass.screens.api.Outcome
import org.kryptopass.screens.api.done
import org.kryptopass.vault.VaultRepository

/** Saving a backup of the vault to a file and bringing one back. */
internal class VaultCopies(private val confirm: Confirm, private val vault: () -> VaultRepository, private val dates: VaultDates) {
    suspend fun backUp(): Outcome<Unit> {
        when (val owner = confirm.owner(textOf(R.string.app_vault_back_up))) { is Outcome.Done -> Unit; is Outcome.Failed -> return owner; Outcome.Cancelled -> return Outcome.Cancelled }
        // Before choosing where: there would be an empty file left if it could not be done.
        val copy = when (val made = vault().backUp().outcome()) { is Outcome.Done -> made.value; is Outcome.Failed -> return made; Outcome.Cancelled -> return Outcome.Cancelled }
        val file = Windows.saveFile("KryptoPass ${LocalDate.now()}.kpb") ?: return Outcome.Cancelled
        try { file.write(copy) } catch (_: IOException) { return Outcome.Failed(textOf(R.string.app_backup_not_saved)) }
        // The copy is fine even if its date cannot be kept.
        dates.saved(System.currentTimeMillis())
        return done
    }

    suspend fun restore(): Outcome<Unit> {
        val file = Windows.openFile() ?: return Outcome.Cancelled
        val copy = try { file.read(MAX_BACKUP_BYTES) } catch (_: IOException) { return Outcome.Failed(textOf(R.string.app_file_not_read)) }
            ?: return Outcome.Failed(textOf(R.string.app_not_a_backup))
        return vault().restore(copy).outcome().map { }
    }

    /** What :kp-openpgp takes: 128 MiB and what encrypting them adds. */
    private companion object { const val MAX_BACKUP_BYTES = 128 * 1024 * 1024 + 256 * 1024 }
}
