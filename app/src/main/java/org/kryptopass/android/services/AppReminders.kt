package org.kryptopass.android.services

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.kryptopass.settings.Gestures
import org.kryptopass.settings.Reminders
import org.kryptopass.settings.RemindersState
import org.kryptopass.settings.RemindersStore

/** When each backup of a key was made. */
internal interface KeyDates {
    val changes: Flow<Unit>
    fun of(fingerprint: String): Long?
    suspend fun saved(fingerprint: String, at: Long): Boolean
    suspend fun forgotten(fingerprint: String): Boolean
}

/** When the last backup of the vault was made. */
internal interface VaultDates {
    val changes: Flow<Unit>
    fun current(): Long?
    /** False if it cannot be said whether there was one: it is not the same as never. */
    fun known(): Boolean
    suspend fun saved(at: Long): Boolean
}

/** How many times each gesture of the list was made. */
internal interface GestureMemory {
    val changes: Flow<Unit>
    fun current(): Gestures
    suspend fun change(edit: (Gestures) -> Gestures): Boolean
}

/** The last language that was chosen for each kind of secret, by its id in the core. */
internal interface LanguageMemory {
    fun of(kind: String): String?
    suspend fun used(kind: String, language: String): Boolean
}

private fun RemindersStore.known(): Reminders = (state.value as? RemindersState.Known)?.reminders ?: Reminders()

internal class KeptKeyDates(private val store: RemindersStore) : KeyDates {
    // Only when the dates change: who listens reads every key again, and a gesture is not a reason.
    override val changes: Flow<Unit> = store.state.map { store.known().keysSaved }.distinctUntilChanged().map {}
    override fun of(fingerprint: String) = store.known().keysSaved[fingerprint]
    override suspend fun saved(fingerprint: String, at: Long) = store.change { it.copy(keysSaved = it.keysSaved + (fingerprint to at)) }
    override suspend fun forgotten(fingerprint: String) = store.change { it.copy(keysSaved = it.keysSaved - fingerprint) }
}

internal class KeptVaultDate(private val store: RemindersStore) : VaultDates {
    override val changes: Flow<Unit> = store.state.map {}
    override fun current() = store.known().vaultSaved
    override fun known() = store.state.value != RemindersState.Unknown
    override suspend fun saved(at: Long) = store.change { it.copy(vaultSaved = at) }
}

internal class KeptGestures(private val store: RemindersStore) : GestureMemory {
    override val changes: Flow<Unit> = store.state.map {}
    override fun current() = store.known().gestures
    override suspend fun change(edit: (Gestures) -> Gestures) = store.change { it.copy(gestures = edit(it.gestures)) }
}

internal class KeptLanguages(private val store: RemindersStore) : LanguageMemory {
    override fun of(kind: String) = store.known().languages[kind]
    override suspend fun used(kind: String, language: String) = store.change { it.copy(languages = it.languages + (kind to language)) }
}
