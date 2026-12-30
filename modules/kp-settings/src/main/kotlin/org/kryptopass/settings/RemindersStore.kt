package org.kryptopass.settings

import kotlinx.coroutines.flow.StateFlow

/**
 * What happened and is only shown.
 *
 * @param vaultSaved of the vault that there is now. @param keysSaved by fingerprint.
 * @param languages the last one chosen in the generator, by kind of secret. */
data class Reminders(
    val vaultSaved: Long? = null, val keysSaved: Map<String, Long> = emptyMap(), val gestures: Gestures = Gestures(),
    val languages: Map<String, String> = emptyMap(),
) {
    // The fingerprints say whose the keys are.
    override fun toString() = "Reminders(vaultSaved=$vaultSaved, keys=${keysSaved.size}, gestures=$gestures)"
}

/** Times that each gesture of the list was used. */
data class Gestures(val toEnd: Int = 0, val toStart: Int = 0)

sealed interface RemindersState {
    data object Loading : RemindersState
    data class Known(val reminders: Reminders) : RemindersState
    /** There is a file and it says nothing that can be trusted. It is not «never». */
    data object Unknown : RemindersState
}

/** Changes are made one at a time, in order. Nothing throws but what [change] is given to edit with, and cancellation. */
interface RemindersStore {
    val state: StateFlow<RemindersState>

    /**
     * Waits while loading. When it answers true it is on the disk and [state] says so; with false nothing changed.
     * Cancelled while it waits, it is not done; once it started to save, it ends.
     *
     * @param edit pure, and given the last that was saved. What it throws comes out, and nothing changes.
     */
    suspend fun change(edit: (Reminders) -> Reminders): Boolean
}

/** For who is about to create a vault or to set one aside. */
interface VaultDate {
    /**
     * Forgets [Reminders.vaultSaved]. In [RemindersState.Unknown] it sets the file aside and starts empty.
     *
     * @return false if nothing could be written: then the vault must not change either.
     */
    suspend fun forgetVault(): Boolean
}
