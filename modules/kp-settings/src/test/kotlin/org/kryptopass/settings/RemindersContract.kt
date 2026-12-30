package org.kryptopass.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** One implementation under test, and what can be done to what is behind it. */
internal interface RemindersSubject {
    val store: RemindersStore
    val date: VaultDate

    /** The disk stops and starts accepting writes. */
    fun failSaves(on: Boolean)

    /** One that found something that it cannot trust. */
    fun unknown(): RemindersSubject

    /** Saving stops at the middle until the answer is completed; the first one completes when it got there. */
    fun holdSaves(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>

    /** One that has not ended loading, and how to let it end. */
    fun loading(): Pair<RemindersSubject, () -> Unit>
}

private val DATED = Reminders(vaultSaved = 1_000, keysSaved = mapOf("AB12" to 2_000L), gestures = Gestures(toEnd = 3, toStart = 4))

/** What every [RemindersStore] with its [VaultDate] does. */
internal abstract class RemindersContract {
    protected abstract fun subject(): RemindersSubject

    private fun contract(test: suspend RemindersSubject.() -> Unit) = runBlocking {
        withTimeout(20_000) { subject().test() }
    }

    private suspend fun RemindersSubject.loaded() = store.state.first { it != RemindersState.Loading }

    private fun known(reminders: Reminders) = RemindersState.Known(reminders)

    @Test fun `a new one remembers nothing`() = contract {
        assertEquals(known(Reminders()), loaded())
    }

    @Test fun `kept means that the state says it`() = contract {
        loaded()
        assertTrue(store.change { DATED })
        assertEquals(known(DATED), store.state.value)
    }

    @Test fun `every change counts`() = contract {
        loaded()
        coroutineScope {
            (1..100).map { async { store.change { it.copy(gestures = it.gestures.copy(toEnd = it.gestures.toEnd + 1)) } } }.awaitAll()
        }
        assertEquals(known(Reminders(gestures = Gestures(toEnd = 100))), store.state.value)
    }

    @Test fun `what the edit throws comes out and nothing changes`() = contract {
        loaded()
        store.change { DATED }
        assertThrows(IllegalStateException::class.java) { runBlocking { store.change { error("no") } } }
        assertEquals(known(DATED), store.state.value)
        assertTrue(store.change { it.copy(vaultSaved = 5) })
    }

    @Test fun `a failed save changes nothing, and can be repeated`() = contract {
        loaded()
        store.change { DATED }
        failSaves(true)
        assertFalse(store.change { it.copy(vaultSaved = 9) })
        assertFalse(date.forgetVault())
        assertEquals(known(DATED), store.state.value)
        // Nothing to change: there is nothing to write.
        assertTrue(store.change { it })
        failSaves(false)
        assertTrue(store.change { it.copy(vaultSaved = 9) })
        assertEquals(known(DATED.copy(vaultSaved = 9)), store.state.value)
    }

    @Test fun `forgetting the vault forgets only its date`() = contract {
        loaded()
        assertTrue(date.forgetVault())
        store.change { DATED }
        assertTrue(date.forgetVault())
        assertEquals(known(DATED.copy(vaultSaved = null)), store.state.value)
    }

    @Test fun `while loading everything waits`() = contract {
        val (slow, release) = loading()
        assertEquals(RemindersState.Loading, slow.store.state.value)
        coroutineScope {
            val change = async(start = CoroutineStart.UNDISPATCHED) { slow.store.change { DATED } }
            val forget = async(start = CoroutineStart.UNDISPATCHED) { slow.date.forgetVault() }
            assertFalse(change.isCompleted || forget.isCompleted)
            release()
            assertTrue(change.await())
            assertTrue(forget.await())
        }
        assertEquals(known(DATED.copy(vaultSaved = null)), slow.store.state.value)
    }

    @Test fun `a change cancelled while it waits is not done, and one that saves ends`() = contract {
        loaded()
        val (reached, release) = holdSaves()
        coroutineScope {
            val first = launch { store.change { it.copy(vaultSaved = 1) } }
            reached.await()
            val second = launch(start = CoroutineStart.UNDISPATCHED) { store.change { it.copy(gestures = Gestures(9, 9)) } }
            second.cancel()
            first.cancel()
            release.complete(Unit)
        }
        // It waits for its turn: what was cancelled would have gone first.
        assertTrue(store.change { it })
        assertEquals(known(Reminders(vaultSaved = 1)), store.state.value)
    }

    @Test fun `in unknown nothing changes until the vault is forgotten`() = contract {
        val lost = unknown()
        assertEquals(RemindersState.Unknown, lost.loaded())
        assertFalse(lost.store.change { it })
        assertFalse(lost.store.change { DATED })
        assertEquals(RemindersState.Unknown, lost.store.state.value)
        assertTrue(lost.date.forgetVault())
        assertEquals(known(Reminders()), lost.store.state.value)
        assertTrue(lost.store.change { DATED })
    }
}
