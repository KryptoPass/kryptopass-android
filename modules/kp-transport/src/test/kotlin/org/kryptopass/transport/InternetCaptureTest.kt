package org.kryptopass.transport

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.kryptopass.core.ffi.RouteKind
import org.kryptopass.net.InternetVerdict
import org.kryptopass.net.LanVerdict
import org.kryptopass.net.NetworkState
import org.kryptopass.net.RouteVerdict

class InternetCaptureTest {
    private data class Way(override val network: String?, override val behindVpn: Boolean, override val addresses: Set<InetAddress>) : SocketWay<String>
    private data class Capture(val edition: Long, val network: String, val vpnAddresses: Set<InetAddress>?)

    private val address = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 2))
    private val vpn = Way("vpn", true, setOf(address))

    private fun state(way: Way?, route: RouteKind = RouteKind.VPN, verdict: RouteVerdict? = RouteVerdict(LanVerdict.Allowed, InternetVerdict.Allowed(route))) =
        NetworkState<SocketWay<String>>(null, verdict, 7, way)

    private fun capture(state: NetworkState<SocketWay<String>>) =
        internetCapture(state) { edition, network, _, addresses -> Capture(edition, network, addresses) }

    @Test
    fun theSocketGoesByTheNetworkOfThePermission() {
        // Whatever Android says by now: only the look that was allowed is used.
        assertEquals(Capture(7, "vpn", setOf(address)), capture(state(vpn)))
    }

    @Test
    fun withoutVerdictOrWayThereIsNoCapture() {
        assertNull(capture(state(vpn, verdict = null)))
        assertNull(capture(state(null)))
        assertNull(capture(state(Way(null, false, emptySet()), RouteKind.WIFI)))
    }

    @Test
    fun aVpnWithoutAddressesIsNotCaptured() {
        assertNull(capture(state(Way("vpn", true, emptySet()))))
    }

    @Test
    fun withoutVpnNoAddressesAreAskedFor() {
        assertEquals(Capture(7, "wifi", null), capture(state(Way("wifi", false, setOf(address)), RouteKind.WIFI)))
    }
}
