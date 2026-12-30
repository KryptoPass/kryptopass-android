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
 * The settings without a disk. [put] says what the "disk" holds and shows it at once: [SettingsState.Loading] keeps
 * everybody waiting until another is put.
 */
class FakeSettings(initial: SettingsState = SettingsState.Ready(SettingsValues.Factory)) : SettingsStore, SettingsRepair {
    private val mutable = MutableStateFlow(initial)
    override val state: StateFlow<SettingsState> = mutable.asStateFlow()

    private val turn = Mutex()
    private var disk = initial

    /** Saving fails while true. */
    var failing = false

    /** What happens while it saves, to make it slow. */
    var whileSaving: suspend () -> Unit = {}

    fun put(found: SettingsState) {
        disk = found
        mutable.value = found
    }

    /** What the disk holds now changes, and nobody is told until [reload]. */
    fun spoil(found: SettingsState) { disk = found }

    override suspend fun change(edit: (SettingsValues) -> SettingsValues): Change = inTurn {
        val now = mutable.value as? SettingsState.Ready ?: return@inTurn Change.NotSaved
        save(edit(now.values))
    }

    override suspend fun reload() = inTurn { mutable.value = disk }

    override suspend fun startOver(): Change = inTurn {
        if (mutable.value == DAMAGED) mutable.value = disk
        if (mutable.value != DAMAGED) return@inTurn Change.NotSaved
        save(SettingsValues.Safest)
    }

    private suspend fun save(values: SettingsValues): Change {
        whileSaving()
        if (failing) return Change.NotSaved
        put(SettingsState.Ready(values))
        return Change.Saved(values)
    }

    private suspend fun <T> inTurn(work: suspend () -> T): T = turn.withLock {
        mutable.first { it != SettingsState.Loading }
        currentCoroutineContext().ensureActive()
        withContext(NonCancellable) { work() }
    }

    private companion object { val DAMAGED = SettingsState.Unavailable(SettingsState.Why.Damaged) }
}
