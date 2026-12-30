package org.kryptopass.settings

import kotlinx.coroutines.flow.StateFlow

sealed interface SettingsState {
    /** What has to be obeyed now, in any state. The network needs more than this: it only starts with [Ready]. */
    val values: SettingsValues

    data object Loading : SettingsState {
        override val values get() = SettingsValues.Safest
    }

    data class Ready(override val values: SettingsValues) : SettingsState

    data class Unavailable(val why: Why) : SettingsState {
        override val values get() = SettingsValues.Safest
    }

    enum class Why { Damaged, Newer, Unreadable }
}

sealed interface Change {
    data class Saved(val values: SettingsValues) : Change
    data object NotSaved : Change
}

/**
 * The choices of the person. Changes are made one at a time, in order. Nothing throws but what [change] is given to edit
 * with, and cancellation: the failure is in the [Change] or in [state].
 */
interface SettingsStore {
    val state: StateFlow<SettingsState>

    /**
     * Waits while loading. When it answers [Change.Saved] it is on the disk and [state] says so; with [Change.NotSaved]
     * nothing changed. Cancelled while it waits, it is not done; once it started to save, it ends.
     *
     * @param edit pure, and given the last that was saved. What it throws comes out, and nothing changes.
     */
    suspend fun change(edit: (SettingsValues) -> SettingsValues): Change
}

/** For who tells the person what happened. */
interface SettingsRepair {
    /** Reads the disk again. */
    suspend fun reload()

    /**
     * Only the person decides it: sets a damaged file aside and starts with [SettingsValues.Safest]. In any state but
     * [SettingsState.Why.Damaged] it does nothing and answers [Change.NotSaved].
     */
    suspend fun startOver(): Change
}

/** The protections of an earlier version, read only while there is no file. Null: there was none. */
fun interface EarlierSettings {
    suspend fun read(): SettingsValues?
}
