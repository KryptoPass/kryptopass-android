package org.kryptopass.settings

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** One implementation under test, and what can be done to what is behind it. */
internal interface Subject {
    val store: SettingsStore
    val repair: SettingsRepair

    /** The disk stops and starts accepting writes. */
    fun failSaves(on: Boolean)

    /** What is kept turns into something that reads as [why], without telling anybody. */
    fun spoil(why: SettingsState.Why)

    /** Saving stops at the middle until the answer is completed; the first one completes when it got there. */
    fun holdSaves(): Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>

    /** One that has not ended loading, and how to let it end. */
    fun loading(): Pair<Subject, () -> Unit>
}

private val VPN_ONLY: (SettingsValues) -> SettingsValues = { it.copy(network = it.network.copy(vpnOnly = true)) }
private val SHOW_LOGOS: (SettingsValues) -> SettingsValues = { it.copy(looks = it.looks.copy(siteLogos = true)) }

/** What every [SettingsStore] with its [SettingsRepair] does. */
internal abstract class SettingsContract {
    protected abstract fun subject(): Subject

    private fun contract(test: suspend Subject.() -> Unit) = runBlocking {
        withTimeout(20_000) { subject().test() }
    }

    private suspend fun Subject.ready(): SettingsValues = (store.state.first { it != SettingsState.Loading } as SettingsState.Ready).values

    @Test fun `a new one holds the factory choices`() = contract {
        assertEquals(SettingsValues.Factory, ready())
    }

    @Test fun `saved means that the state says it`() = contract {
        val expected = VPN_ONLY(ready())
        assertEquals(Change.Saved(expected), store.change(VPN_ONLY))
        assertEquals(SettingsState.Ready(expected), store.state.value)
        repair.reload()
        assertEquals(SettingsState.Ready(expected), store.state.value)
    }

    @Test fun `every change counts`() = contract {
        ready()
        coroutineScope {
            (1..100).map { n -> async { store.change { it.copy(privacy = it.privacy.copy(clearAfter = it.privacy.clearAfter!! + 1)) } } }.awaitAll()
        }
        assertEquals(130, store.state.value.values.privacy.clearAfter)
    }

    @Test fun `changes are made in the order asked`() = contract {
        ready()
        coroutineScope {
            (1..20).forEach { n -> launch(start = CoroutineStart.UNDISPATCHED) { store.change { it.copy(privacy = it.privacy.copy(clearAfter = n)) } } }
        }
        assertEquals(20, store.state.value.values.privacy.clearAfter)
    }

    @Test fun `what the edit throws comes out and nothing changes`() = contract {
        val before = ready()
        for (wrong in listOf(0, -1, 86_401)) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { store.change { it.copy(privacy = it.privacy.copy(clearAfter = wrong)) } }
            }
        }
        assertEquals(SettingsState.Ready(before), store.state.value)
        repair.reload()
        assertEquals(SettingsState.Ready(before), store.state.value)
        assertEquals(Change.Saved(VPN_ONLY(before)), store.change(VPN_ONLY))
    }

    @Test fun `a failed save changes nothing, and can be repeated`() = contract {
        val before = ready()
        failSaves(true)
        assertEquals(Change.NotSaved, store.change(VPN_ONLY))
        assertEquals(SettingsState.Ready(before), store.state.value)
        repair.reload()
        assertEquals(SettingsState.Ready(before), store.state.value)
        failSaves(false)
        assertEquals(Change.Saved(VPN_ONLY(before)), store.change(VPN_ONLY))
        repair.reload()
        assertEquals(SettingsState.Ready(VPN_ONLY(before)), store.state.value)
    }

    @Test fun `while loading everything waits`() = contract {
        val (slow, release) = loading()
        assertEquals(SettingsState.Loading, slow.store.state.value)
        assertEquals(SettingsValues.Safest, slow.store.state.value.values)
        coroutineScope {
            val change = async(start = CoroutineStart.UNDISPATCHED) { slow.store.change(VPN_ONLY) }
            val over = async(start = CoroutineStart.UNDISPATCHED) { slow.repair.startOver() }
            assertEquals(false, change.isCompleted || over.isCompleted)
            release()
            assertEquals(Change.Saved(VPN_ONLY(SettingsValues.Factory)), change.await())
            assertEquals(Change.NotSaved, over.await())
        }
    }

    @Test fun `a change cancelled while it waits is not done`() = contract {
        ready()
        val (reached, release) = holdSaves()
        coroutineScope {
            val first = async { store.change(VPN_ONLY) }
            reached.await()
            val second = launch(start = CoroutineStart.UNDISPATCHED) { store.change(SHOW_LOGOS) }
            second.cancel()
            release.complete(Unit)
            first.await()
            second.join()
        }
        repair.reload()
        assertEquals(SettingsState.Ready(VPN_ONLY(SettingsValues.Factory)), store.state.value)
    }

    @Test fun `a change cancelled while it saves ends`() = contract {
        ready()
        val (reached, release) = holdSaves()
        coroutineScope {
            val change = launch { store.change(VPN_ONLY) }
            reached.await()
            change.cancel()
            release.complete(Unit)
            change.join()
        }
        assertEquals(SettingsState.Ready(VPN_ONLY(SettingsValues.Factory)), store.state.value)
        repair.reload()
        assertEquals(SettingsState.Ready(VPN_ONLY(SettingsValues.Factory)), store.state.value)
    }

    @Test fun `in what cannot be used nothing changes`() = contract {
        ready()
        for (why in SettingsState.Why.entries) {
            spoil(why)
            repair.reload()
            assertEquals(SettingsState.Unavailable(why), store.state.value)
            assertEquals(SettingsValues.Safest, store.state.value.values)
            assertEquals(Change.NotSaved, store.change(VPN_ONLY))
            if (why != SettingsState.Why.Damaged) assertEquals(Change.NotSaved, repair.startOver())
            assertEquals(SettingsState.Unavailable(why), store.state.value)
        }
    }

    @Test fun `start over only from damaged, and it starts with the safest`() = contract {
        val before = ready()
        assertEquals(Change.NotSaved, repair.startOver())
        assertEquals(SettingsState.Ready(before), store.state.value)
        spoil(SettingsState.Why.Damaged)
        repair.reload()
        assertEquals(Change.Saved(SettingsValues.Safest), repair.startOver())
        assertEquals(SettingsState.Ready(SettingsValues.Safest), store.state.value)
        // The second touch of the button.
        assertEquals(Change.NotSaved, repair.startOver())
        repair.reload()
        assertEquals(SettingsState.Ready(SettingsValues.Safest), store.state.value)
    }
}
