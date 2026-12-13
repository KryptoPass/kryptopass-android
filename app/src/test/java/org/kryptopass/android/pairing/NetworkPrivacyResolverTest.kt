package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.android.ui.DeviceNetworkBlockReason
import org.kryptopass.android.ui.DeviceNetworkPrivacyMode
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings

class NetworkPrivacyResolverTest {
    @Test
    fun followSystemAllowsOneKnownEffectivePhysicalRoute() {
        val decision = NetworkPrivacyResolver.resolve(
            DeviceNetworkPrivacySettings(),
            snapshot(route = NetworkRouteKind.WIFI),
        )

        assertTrue("one known default Wi-Fi route is permitted", decision is NetworkPrivacyDecision.Allowed)
        assertTrue(
            "the allowed adapter mask keeps the effective route while excluding other adapters",
            (decision as NetworkPrivacyDecision.Allowed).networkIgnoreMask != 0,
        )
    }

    @Test
    fun requireVpnBlocksWithoutVpnAndAllowsThroughIt() {
        val settings = DeviceNetworkPrivacySettings(mode = DeviceNetworkPrivacyMode.REQUIRE_VPN)
        assertEquals(
            NetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_REQUIRED),
            NetworkPrivacyResolver.resolve(settings, snapshot()),
        )
        assertEquals(
            "with a VPN, Internet is allowed on the VPN adapter only",
            NetworkPrivacyDecision.Allowed(NetworkPrivacyResolver.networkIgnoreMaskFor(NetworkRouteKind.VPN)),
            NetworkPrivacyResolver.resolve(settings, vpnSnapshot()),
        )
    }

    @Test
    fun vpnMaskIgnoresEveryPhysicalAdapter() {
        val mask = NetworkPrivacyResolver.networkIgnoreMaskFor(NetworkRouteKind.VPN)
        val options = org.webrtc.PeerConnectionFactory.Options::class.java
        assertEquals(0, mask and org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_VPN)
        listOf(
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_WIFI,
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_CELLULAR,
            org.webrtc.PeerConnectionFactory.Options.ADAPTER_TYPE_ETHERNET,
        ).forEach { adapter -> assertTrue("$options adapter $adapter ignored", mask and adapter != 0) }
    }

    @Test
    fun followSystemUsesTheVpnWhenOneIsActive() {
        assertTrue(NetworkPrivacyResolver.resolve(DeviceNetworkPrivacySettings(), vpnSnapshot()) is NetworkPrivacyDecision.Allowed)
        listOf(vpnSnapshot(sameRouteInternetNetworks = 2), vpnSnapshot(linkPropertiesKnown = false)).forEach { network ->
            assertEquals(
                NetworkPrivacyDecision.Blocked(DeviceNetworkBlockReason.VPN_COVERAGE_UNVERIFIABLE),
                NetworkPrivacyResolver.resolve(DeviceNetworkPrivacySettings(), network),
            )
        }
    }

    @Test
    fun followSystemFailsClosedForAmbiguousOrUnverifiableInventory() {
        val cases = listOf(
            snapshot(sameRouteInternetNetworks = 2) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(unknownInternetNetworkPresent = true) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(linkPropertiesKnown = false) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(inventoryKnown = false) to DeviceNetworkBlockReason.NETWORK_INVENTORY_UNAVAILABLE,
            snapshot(route = NetworkRouteKind.UNKNOWN) to DeviceNetworkBlockReason.AMBIGUOUS_ROUTE,
            snapshot(defaultPresent = false) to DeviceNetworkBlockReason.DEFAULT_ROUTE_UNAVAILABLE,
            snapshot(hasInternet = false) to DeviceNetworkBlockReason.INTERNET_UNAVAILABLE,
        )

        cases.forEach { (network, expectedReason) ->
            assertEquals(
                "network snapshot $network must not silently select a route",
                NetworkPrivacyDecision.Blocked(expectedReason),
                NetworkPrivacyResolver.resolve(DeviceNetworkPrivacySettings(), network),
            )
        }
    }

    private fun vpnSnapshot(sameRouteInternetNetworks: Int = 1, linkPropertiesKnown: Boolean = true) = snapshot(
        route = NetworkRouteKind.VPN,
        isVpn = true,
        sameRouteInternetNetworks = sameRouteInternetNetworks,
        linkPropertiesKnown = linkPropertiesKnown,
    )

    private fun snapshot(
        defaultPresent: Boolean = true,
        hasInternet: Boolean = true,
        route: NetworkRouteKind = NetworkRouteKind.CELLULAR,
        isVpn: Boolean = false,
        sameRouteInternetNetworks: Int = 1,
        unknownInternetNetworkPresent: Boolean = false,
        inventoryKnown: Boolean = true,
        linkPropertiesKnown: Boolean = true,
    ) = EffectiveNetworkSnapshot(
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
