package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.android.ui.DeviceNetworkBlockReason
import org.kryptopass.android.ui.DeviceNetworkPrivacyMode
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings

class DebugNetworkPrivacyResolverTest {
    @Test
    fun followSystemAllowsOneKnownEffectivePhysicalRoute() {
        val decision = DebugNetworkPrivacyResolver.resolve(
            DeviceNetworkPrivacySettings(),
            snapshot(route = DebugNetworkRouteKind.WIFI),
        )

        assertTrue("one known default Wi-Fi route is permitted", decision is DebugNetworkPrivacyDecision.Allowed)
        assertTrue(
            "the allowed adapter mask keeps the effective route while excluding other adapters",
            (decision as DebugNetworkPrivacyDecision.Allowed).networkIgnoreMask != 0,
        )
    }

    @Test
    fun requireVpnBlocksBeforeNetworkUseWhenVpnIsAbsentOrCoverageCannotBeProved() {
        val settings = DeviceNetworkPrivacySettings(mode = DeviceNetworkPrivacyMode.REQUIRE_VPN)
        val noVpn = DebugNetworkPrivacyResolver.resolve(settings, snapshot())
        val detectedVpn = DebugNetworkPrivacyResolver.resolve(
            settings,
            snapshot(route = DebugNetworkRouteKind.VPN, isVpn = true),
        )

        assertEquals(
            DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_REQUIRED),
            noVpn,
        )
        assertEquals(
            "an observed VPN still blocks when complete native coverage is unverifiable",
            DebugNetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE),
            detectedVpn,
        )
    }

    @Test
    fun followSystemFailsClosedForVpnAmbiguousOrUnverifiableInventory() {
        val cases = listOf(
            snapshot(route = DebugNetworkRouteKind.VPN, isVpn = true) to
                DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE,
            snapshot(sameRouteInternetNetworks = 2) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(unknownInternetNetworkPresent = true) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(linkPropertiesKnown = false) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(inventoryKnown = false) to DeviceNetworkBlockReason.NETWORK_INVENTORY_UNAVAILABLE,
            snapshot(route = DebugNetworkRouteKind.UNKNOWN) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(defaultPresent = false) to DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE,
            snapshot(hasInternet = false) to DeviceNetworkBlockReason.INTERNET_UNAVAILABLE,
        )

        cases.forEach { (network, expectedReason) ->
            assertEquals(
                "network snapshot $network must not silently select a route",
                DebugNetworkPrivacyDecision.Blocked(expectedReason),
                DebugNetworkPrivacyResolver.resolve(DeviceNetworkPrivacySettings(), network),
            )
        }
    }

    private fun snapshot(
        defaultPresent: Boolean = true,
        hasInternet: Boolean = true,
        route: DebugNetworkRouteKind = DebugNetworkRouteKind.CELLULAR,
        isVpn: Boolean = false,
        sameRouteInternetNetworks: Int = 1,
        unknownInternetNetworkPresent: Boolean = false,
        inventoryKnown: Boolean = true,
        linkPropertiesKnown: Boolean = true,
    ) = DebugEffectiveNetworkSnapshot(
        defaultPresent = defaultPresent,
        hasInternet = hasInternet,
        route = route,
        isVpn = isVpn,
        sameRouteInternetNetworks = sameRouteInternetNetworks,
        unknownInternetNetworkPresent = unknownInternetNetworkPresent,
        inventoryKnown = inventoryKnown,
        linkPropertiesKnown = linkPropertiesKnown,
    )
}
