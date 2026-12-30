package org.kryptopass.connection

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.kryptopass.net.NetworkRules

/** What every [ConnectionChoices] owes to the connection: the fake one and the one of the app run it. */
abstract class ConnectionChoicesContract {
    /** Whoever keeps the choices. */
    interface Owner {
        val choices: ConnectionChoices

        /** Returns when the owner says that it is saved. */
        suspend fun save(value: Choices)

        /** What is kept cannot be read from now on. */
        suspend fun spoil()
    }

    /** @param scope lives as long as the test, for whatever the owner runs. */
    abstract fun owner(scope: kotlinx.coroutines.CoroutineScope): Owner

    private val strict = Choices(NetworkRules(vpnOnly = true, lanWithVpn = false, lanInterface = null), null, false)
    private val loose = Choices(NetworkRules(vpnOnly = false, lanWithVpn = true, lanInterface = "wlan0"), "wss://example.org", true)

    private fun test(body: suspend kotlinx.coroutines.CoroutineScope.(Owner) -> Unit) = runBlocking {
        val scope = kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        try { body(owner(scope)) } finally { scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
    }

    @Test fun whatWasSavedIsCurrentAtOnce() = test { owner ->
        for (value in listOf(strict, loose, strict)) {
            owner.save(value)
            assertEquals(value, owner.choices.current())
        }
    }

    @Test fun whatCannotBeReadIsNotKnown() = test { owner ->
        owner.save(loose)
        owner.spoil()
        assertNull(owner.choices.current())
    }

    @Test fun aNoticeComesAfterAChange() = test { owner ->
        owner.save(loose)
        val told = launch(start = CoroutineStart.UNDISPATCHED) { owner.choices.changes.first { owner.choices.current() == strict } }
        owner.save(strict)
        withTimeout(5_000) { told.join() }
    }
}
