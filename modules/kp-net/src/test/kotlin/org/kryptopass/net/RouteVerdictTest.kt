package org.kryptopass.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.kryptopass.core.ffi.BlockReason
import org.kryptopass.core.ffi.NetworkFacts
import org.kryptopass.core.ffi.NetworkSettings
import org.kryptopass.core.ffi.RouteDecision
import org.kryptopass.core.ffi.RouteKind

/** Runs the real rule of the core. */
class RouteVerdictTest {
    private val followSystem = NetworkSettings(vpnOnly = false, lanWithVpn = true)
    private val vpnOnly = NetworkSettings(vpnOnly = true, lanWithVpn = true)
    private val noLanWithVpn = NetworkSettings(vpnOnly = false, lanWithVpn = false)
    private val everySettings = listOf(false, true).flatMap { only -> listOf(false, true).map { NetworkSettings(only, it) } }

    private fun facts(
        route: RouteKind? = RouteKind.WIFI,
        hasInternet: Boolean = true,
        vpn: Boolean = false,
        sameKind: UInt = 1u,
        unknownNetwork: Boolean = false,
        inventoryKnown: Boolean = true,
        addressesKnown: Boolean = true,
    ) = NetworkFacts(route, hasInternet, vpn, sameKind, unknownNetwork, inventoryKnown, addressesKnown)

    private val vpn = facts(route = RouteKind.VPN, vpn = true)

    private fun internet(route: RouteKind) = InternetVerdict.Allowed(route)
    private fun noInternet(reason: BlockReason) = InternetVerdict.Blocked(reason)
    private fun noLan(reason: BlockReason) = LanVerdict.Blocked(reason)

    @Test
    fun withoutVpnEveryPhysicalRouteIsUsed() {
        for (kind in listOf(RouteKind.WIFI, RouteKind.CELLULAR, RouteKind.ETHERNET)) {
            val verdict = decide(followSystem, facts(route = kind))
            assertEquals(internet(kind), verdict.internet)
            assertEquals(LanVerdict.Allowed, verdict.lan)
        }
    }

    @Test
    fun aVerifiableVpnCarriesTheInternet() {
        assertEquals(RouteVerdict(LanVerdict.Allowed, internet(RouteKind.VPN)), decide(vpnOnly, vpn))
    }

    @Test
    fun vpnOnlyWithoutVpnBlocksTheInternetAndKeepsTheLan() {
        assertEquals(RouteVerdict(LanVerdict.Allowed, noInternet(BlockReason.VPN_REQUIRED)), decide(vpnOnly, facts()))
    }

    @Test
    fun lanOffWithAVpnSaysSoAndNotThatTheRouteIsAmbiguous() {
        assertEquals(noLan(BlockReason.LAN_OFF_WITH_VPN), decide(noLanWithVpn, vpn).lan)
    }

    @Test
    fun aVpnWithoutAddressesCannotBeChecked() {
        assertEquals(noInternet(BlockReason.VPN_UNVERIFIABLE), decide(followSystem, vpn.copy(addressesKnown = false)).internet)
    }

    @Test
    fun twoNetworksOfTheSameKindAreAmbiguous() {
        assertEquals(noInternet(BlockReason.AMBIGUOUS_ROUTE), decide(followSystem, facts(sameKind = 2u)).internet)
    }

    @Test
    fun anUnreadableInventoryBlocksTheInternet() {
        assertEquals(noInternet(BlockReason.INVENTORY_UNAVAILABLE), decide(followSystem, facts(inventoryKnown = false)).internet)
    }

    @Test
    fun noRouteAndNoInternetAreToldApart() {
        assertEquals(noInternet(BlockReason.NO_ROUTE), decide(followSystem, facts(route = null)).internet)
        assertEquals(noInternet(BlockReason.NO_INTERNET), decide(followSystem, facts(hasInternet = false)).internet)
    }

    @Test
    fun unreadableFactsNeverAllowTheInternet() {
        for (settings in everySettings) {
            val verdict = decide(settings, UNREADABLE_FACTS)
            assertNotEquals(InternetVerdict.Allowed::class, verdict.internet::class)
            assertEquals("lan with $settings", settings.lanWithVpn, verdict.lan == LanVerdict.Allowed)
        }
    }

    @Test
    fun unreadableFactsCannotBeChangedByWhoeverGetsThem() {
        UNREADABLE_FACTS.vpn = false
        assertEquals(true, UNREADABLE_FACTS.vpn)
    }

    @Test
    fun aContradictoryAnswerIsBlocked() {
        val ambiguous = noInternet(BlockReason.AMBIGUOUS_ROUTE)
        assertEquals(ambiguous, closed(RouteDecision(null, null, null)).internet)
        assertEquals(ambiguous, closed(RouteDecision(null, RouteKind.WIFI, BlockReason.VPN_REQUIRED)).internet)
        assertEquals(ambiguous, closed(RouteDecision(null, RouteKind.OTHER, null)).internet)
    }
}
