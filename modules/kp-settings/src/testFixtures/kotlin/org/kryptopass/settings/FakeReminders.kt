package org.kryptopass.settings

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The reminders without a disk. [put] says what the "disk" holds and shows it at once: [RemindersState.Loading] keeps
 * everybody waiting until another is put.
 */
class FakeReminders(initial: RemindersState = RemindersState.Known(Reminders())) : RemindersStore, VaultDate {
    private val mutable = MutableStateFlow(initial)
    override val state: StateFlow<RemindersState> = mutable.asStateFlow()

    private val turn = Mutex()

    /** Saving fails while true. */
    var failing = false

    /** What happens while it saves, to make it slow. */
    var whileSaving: suspend () -> Unit = {}

    fun put(found: RemindersState) { mutable.value = found }

    override suspend fun change(edit: (Reminders) -> Reminders): Boolean = inTurn {
        val now = mutable.value as? RemindersState.Known ?: return@inTurn false
        val next = edit(now.reminders)
        next == now.reminders || save(next)
    }

    override suspend fun forgetVault(): Boolean = inTurn {
        val now = (mutable.value as? RemindersState.Known)?.reminders
        when {
            now == null -> save(Reminders())
            now.vaultSaved == null -> true
            else -> save(now.copy(vaultSaved = null))
        }
    }

    private suspend fun save(next: Reminders): Boolean {
        whileSaving()
        if (failing) return false
        put(RemindersState.Known(next))
        return true
    }

    private suspend fun <T> inTurn(work: suspend () -> T): T = turn.withLock {
        mutable.first { it != RemindersState.Loading }
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) { work() }
    }
}
