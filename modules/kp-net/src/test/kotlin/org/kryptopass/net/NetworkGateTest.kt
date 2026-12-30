package org.kryptopass.net

import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.core.ffi.BlockReason
import org.kryptopass.core.ffi.NetworkFacts
import org.kryptopass.core.ffi.RouteKind

/** The real rule of the core, with invented choices and an invented network. */
class NetworkGateTest {
    private val open = NetworkRules(vpnOnly = false, lanWithVpn = true, lanInterface = null)
    private val onlyVpn = open.copy(vpnOnly = true)

    private fun facts(route: RouteKind? = RouteKind.WIFI, vpn: Boolean = false) =
        NetworkFacts(route, true, vpn, 1u, false, true, true)

    @Volatile private var chosen: NetworkRules? = null
    @Volatile private var network = NetworkReading(facts(), "wifi", "wifi")
    private val gate = NetworkGate({ chosen }) { network }

    @Test
    fun withoutChoicesNothingIsAllowedOnAnyNetwork() {
        for (kind in RouteKind.entries + null) {
            network = NetworkReading(facts(kind), kind, "way")
            val state = gate.now()
            assertNull(state.verdict)
            assertNull(state.way)
            assertFalse(state.lanAllowed)
            assertFalse(state.internetAllowed)
            assertFalse(gate.holds(state.edition))
        }
    }

    @Test
    fun withChoicesTheRuleDecidesAndWithoutThemAgainWhatWasGivenEnds() {
        val before = gate.now()
        chosen = open
        val given = gate.now()
        assertTrue(given.edition > before.edition)
        assertTrue(given.lanAllowed && given.internetAllowed)
        assertEquals("wifi", given.way)
        assertTrue(gate.holds(given.edition))

        chosen = null
        assertFalse(gate.holds(given.edition))
        assertFalse(gate.now().internetAllowed)
    }

    @Test
    fun aRuleChosenIsObeyedEvenIfNobodySaysSo() {
        chosen = open
        val given = gate.now()
        assertTrue(given.internetAllowed)

        chosen = onlyVpn

        assertFalse(gate.holds(given.edition))
        assertEquals(InternetVerdict.Blocked(BlockReason.VPN_REQUIRED), gate.now().verdict?.internet)
    }

    @Test
    fun theEditionOnlyGoesUpWhenSomethingChanges() {
        chosen = open
        val first = gate.now()
        chosen = open.copy()
        assertEquals(first.edition, gate.now().edition)
        network = NetworkReading(facts(), "another", "wifi")
        assertTrue(gate.now().edition > first.edition)
        val moved = gate.now().edition
        chosen = open.copy(lanInterface = "wlan1")
        assertTrue(gate.now().edition > moved)
    }

    @Test
    fun changesFromTwoThreadsEndWithTheLastOne() {
        chosen = open
        val start = gate.now().edition
        val seen = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val readers = List(2) { thread { repeat(500) { seen += gate.now().edition } } }
        repeat(10) { chosen = if (it % 2 == 0) onlyVpn else open; gate.now() }
        readers.forEach { it.join() }
        val last = gate.now()
        assertEquals(open, last.rules)
        assertTrue(last.edition > start)
        assertTrue(seen.all { it <= last.edition })
    }

    @Test
    fun nothingShowsTheWayOutOrTheInterface() {
        chosen = open.copy(lanInterface = "secret-interface")
        network = NetworkReading(facts(), "secret-path", "secret-way")
        for (said in listOf(chosen.toString(), network.toString(), gate.now().toString())) {
            assertFalse(said, said.contains("secret"))
        }
    }

    @Test
    fun theWayIsOfTheLookThatGaveTheVerdict() {
        // The VPN drops and comes back at every question: whoever is allowed gets the way of that same look.
        val vpn = NetworkReading(facts(RouteKind.VPN, vpn = true), "vpn", "vpn")
        val wifi = NetworkReading(facts(), "wifi", "wifi")
        var asked = 0
        val flapping = NetworkGate({ onlyVpn }) { if (asked++ % 2 == 0) vpn else wifi }

        val allowed = flapping.now()
        assertEquals(1, asked)
        assertTrue(allowed.internetAllowed)
        assertEquals("vpn", allowed.way)
        val refused = flapping.now()
        assertFalse(refused.internetAllowed)
        assertEquals("wifi", refused.way)
    }

    @Test
    fun theLogTellsNotReadFromNoChoices() {
        assertEquals("rule=not_read", NetworkState<Unit>(null, null, 0, null).describeRule())
        assertEquals("rule=no_choices", gate.now().describeRule())
        chosen = open
        assertNotEquals("rule=no_choices", gate.now().describeRule())
    }
}
