package org.kryptopass.settings

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import org.kryptopass.sealedfile.DisposableFile
import org.kryptopass.sealedfile.Kept

/** The only owner of [file]. There can be only one for a file while its [scope] lives, and it starts to read at once. */
class FileReminders(file: File, scope: CoroutineScope) : RemindersStore, VaultDate {
    // Losing them protects nothing, so a damaged file is replaced and nobody is asked.
    private val disk = DisposableFile(file, scope, RemindersCodec.FORMAT, empty = KeptReminders(), show = ::shownAs)
    override val state: StateFlow<RemindersState> = disk.state

    override suspend fun change(edit: (Reminders) -> Reminders): Boolean = disk.change { it.copy(reminders = edit(it.reminders)) }

    override suspend fun forgetVault(): Boolean = disk.changeAnyway { it.copy(reminders = it.reminders.copy(vaultSaved = null)) }
}

private fun shownAs(kept: Kept<KeptReminders>): RemindersState = when (kept) {
    Kept.Loading -> RemindersState.Loading
    is Kept.Known -> RemindersState.Known(kept.value.reminders)
    Kept.Unknown -> RemindersState.Unknown
}
