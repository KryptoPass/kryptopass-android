package org.kryptopass.android.pairing

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.IpPrefix
import android.net.Network
import androidx.annotation.RequiresApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.ui.DeviceNetworkBlockReason
import org.kryptopass.android.ui.DeviceNetworkPrivacyMode
import org.kryptopass.android.ui.DeviceNetworkPrivacySettings
import java.net.InetAddress
import java.util.UUID

/** Uses an isolated preferences namespace and synthetic route snapshots. */
@RunWith(AndroidJUnit4::class)
class NetworkPrivacyPolicyTest {
    @Test
    fun networkPrivacySettingsPersistAcrossFreshStoreInstancesInIsolatedPreferencesNamespace() {
        val context = isolatedTestContext()
        clearSettings(context)
        try {
            val defaults = NetworkPrivacySettingsStore(context).readSettings()
            assertEquals(DeviceNetworkPrivacyMode.FOLLOW_SYSTEM, defaults.mode)
            assertFalse("the local LAN exception starts disabled", defaults.allowLanWhenVpnRequired)
            assertFalse("relay-only starts disabled", defaults.relayOnly)

            val expected = DeviceNetworkPrivacySettings(
                mode = DeviceNetworkPrivacyMode.REQUIRE_VPN,
                allowLanWhenVpnRequired = true,
                relayOnly = true,
            )
            assertTrue(NetworkPrivacySettingsStore(context).saveSettings(expected))

            val reopened = NetworkPrivacySettingsStore(context)
            assertEquals(expected, reopened.readSettings())
            assertTrue(reopened.healthy)
        } finally {
            clearSettings(context)
        }
    }

    @Test
    fun policyChangeInvalidatesOutstandingSyntheticRouteCapture() {
        val context = isolatedTestContext()
        clearSettings(context)
        val fakeNetwork = syntheticNetwork(0x6b700001)
        val sample = NetworkSample(
            snapshot = snapshot(route = NetworkRouteKind.WIFI),
            network = fakeNetwork,
        )
        val provider = NetworkSnapshotProvider { sample }
        val controller = NetworkPrivacyController(context, {}, provider)
        try {
            assertTrue(controller.updateSettings(DeviceNetworkPrivacySettings()))
            assertTrue("Follow System allows the local LAN route", controller.isLanAllowed())
            val capture = controller.captureInternet()
            assertNotNull("a synthetic known route can be captured", capture)
            val captured = checkNotNull(capture)
            assertTrue(controller.isCurrent(captured))

            assertTrue(
                controller.updateSettings(
                    DeviceNetworkPrivacySettings(mode = DeviceNetworkPrivacyMode.REQUIRE_VPN),
                ),
            )
            assertFalse("strict VPN mode disables LAN unless explicitly allowed", controller.isLanAllowed())
            assertFalse("strict VPN mode still cannot start Internet use", controller.currentState().internetAllowed)

            val lanExceptionSettings = DeviceNetworkPrivacySettings(
                mode = DeviceNetworkPrivacyMode.REQUIRE_VPN,
                allowLanWhenVpnRequired = true,
            )
            assertTrue(controller.updateSettings(lanExceptionSettings))

            val lanExceptionState = controller.currentState()
            assertEquals(lanExceptionSettings, lanExceptionState.settings)
            assertTrue("policy changes advance the cancellation generation", lanExceptionState.generation > captured.generation)
            assertFalse("a previous in-flight route capture is cancelled", controller.isCurrent(captured))
            assertFalse(lanExceptionState.internetAllowed)
            assertTrue("an explicit exception enables local LAN use only", controller.isLanAllowed())
            assertNull(
                "a synthetic Network handle is not a native route that can be captured",
                controller.captureLan(),
            )
            assertEquals(DeviceNetworkBlockReason.VPN_REQUIRED, lanExceptionState.blockReason)

            val relayOnlySettings = lanExceptionSettings.copy(relayOnly = true)
            assertTrue(controller.updateSettings(relayOnlySettings))
            val relayOnlyState = controller.currentState()
            assertEquals(relayOnlySettings, relayOnlyState.settings)
            assertTrue("relay-only changes advance the cancellation generation", relayOnlyState.generation > lanExceptionState.generation)
            assertFalse("relay-only disables LAN even when its VPN exception is set", controller.isLanAllowed())
            assertEquals("relay-only does not unblock Internet under strict VPN policy", null, controller.captureInternet())
            assertEquals("relay-only cannot create a direct LAN capture", null, controller.captureLan())
        } finally {
            controller.close()
            clearSettings(context)
        }
    }

    @Test
    fun syntheticVpnRouteChangeInvalidatesCaptureAndAllowsFreshCaptureOnlyAfterPhysicalRouteReturns() {
        val context = isolatedTestContext()
        clearSettings(context)
        val wifiNetwork = syntheticNetwork(0x6b700002)
        var sample = NetworkSample(
            snapshot = snapshot(route = NetworkRouteKind.WIFI),
            network = wifiNetwork,
        )
        val controller = NetworkPrivacyController(
            context,
            {},
            NetworkSnapshotProvider { sample },
        )
        try {
            assertTrue(controller.updateSettings(DeviceNetworkPrivacySettings()))
            val initial = checkNotNull(controller.captureInternet())
            val stableGeneration = initial.generation

            repeat(3) {
                assertEquals(stableGeneration, controller.currentState().generation)
                assertEquals(stableGeneration, controller.captureInternet()?.generation)
            }
            assertTrue("unchanged route queries preserve the current capture", controller.isCurrent(initial))

            sample = NetworkSample(
                snapshot = snapshot(route = NetworkRouteKind.VPN).copy(isVpn = true),
                network = syntheticNetwork(0x6b700003),
            )
            val vpnState = controller.currentState()
            assertTrue("an observed VPN transition advances the route generation", vpnState.generation > stableGeneration)
            assertFalse("Follow System blocks an unverifiable VPN route", vpnState.internetAllowed)
            assertFalse("the old physical-route lease is stale", controller.isCurrent(initial))
            assertEquals("blocked route changes cannot capture an Internet session", null, controller.captureInternet())

            sample = NetworkSample(
                snapshot = snapshot(route = NetworkRouteKind.CELLULAR),
                network = syntheticNetwork(0x6b700004),
            )
            val physicalState = controller.currentState()
            assertTrue("the selected Follow System physical route is allowed", physicalState.internetAllowed)
            assertTrue("VPN-off route change advances the generation again", physicalState.generation > vpnState.generation)
            val resumed = checkNotNull(controller.captureInternet())
            assertTrue("a new capture belongs to the allowed generation", resumed.generation == physicalState.generation)
            assertTrue(controller.isCurrent(resumed))
            assertFalse("route recovery never revives the earlier lease", controller.isCurrent(initial))
        } finally {
            controller.close()
            clearSettings(context)
        }
    }

    @Test
    fun canonicalFingerprintIgnoresSignalAndBandwidthButInvalidatesOnRouteIpDnsAndVpnChanges() {
        val context = isolatedTestContext()
        clearSettings(context)
        var capabilities = SyntheticCapabilities(
            networkHandle = syntheticNetworkHandle(0x6b700005),
            route = NetworkRouteKind.WIFI,
            hasInternet = true,
            isVpn = false,
            signalStrengthDbm = -62,
            downstreamBandwidthKbps = 48_000,
            upstreamBandwidthKbps = 12_000,
        )
        var linkProperties = linkProperties(
            interfaceName = "test-wlan",
            address = "192.0.2.21/24",
            route = "0.0.0.0/0|192.0.2.1|test-wlan|true|true",
            dnsServer = "192.0.2.53",
        )
        var sample = networkSample(capabilities, linkProperties)
        val controller = NetworkPrivacyController(
            context,
            {},
            NetworkSnapshotProvider { sample },
        )
        try {
            assertTrue(controller.updateSettings(DeviceNetworkPrivacySettings()))
            val initial = checkNotNull(controller.captureInternet())
            val initialSample = sample
            val initialGeneration = initial.generation

            // These mutable NetworkCapabilities measurements are deliberately absent from the
            // canonical fingerprint input, so an RSSI/bandwidth refresh must preserve the lease.
            capabilities = capabilities.copy(
                signalStrengthDbm = -37,
                downstreamBandwidthKbps = 210_000,
                upstreamBandwidthKbps = 52_000,
            )
            sample = networkSample(capabilities, linkProperties)
            assertEquals(initialSample.inventoryFingerprint, sample.inventoryFingerprint)
            assertEquals(initialGeneration, controller.currentState().generation)
            assertTrue("transient signal and bandwidth changes keep the capture current", controller.isCurrent(initial))

            capabilities = capabilities.copy(
                networkHandle = syntheticNetworkHandle(0x6b700006),
                route = NetworkRouteKind.CELLULAR,
            )
            sample = networkSample(capabilities, linkProperties)
            val routeState = controller.currentState()
            assertTrue("a selected transport change advances the generation", routeState.generation > initialGeneration)
            assertFalse(controller.isCurrent(initial))
            var current = checkNotNull(controller.captureInternet())

            linkProperties = linkProperties.copy(addresses = listOf("192.0.2.31/24"))
            sample = networkSample(capabilities, linkProperties)
            val addressState = controller.currentState()
            assertTrue("an IP/prefix change advances the generation", addressState.generation > routeState.generation)
            assertFalse(controller.isCurrent(current))
            current = checkNotNull(controller.captureInternet())

            linkProperties = linkProperties.copy(dnsServers = listOf("203.0.113.53"))
            sample = networkSample(capabilities, linkProperties)
            val dnsState = controller.currentState()
            assertTrue("a DNS change advances the generation", dnsState.generation > addressState.generation)
            assertFalse(controller.isCurrent(current))
            current = checkNotNull(controller.captureInternet())

            capabilities = capabilities.copy(
                networkHandle = syntheticNetworkHandle(0x6b700007),
                route = NetworkRouteKind.VPN,
                isVpn = true,
            )
            sample = networkSample(capabilities, linkProperties)
            val vpnState = controller.currentState()
            assertTrue("a VPN transport change advances the generation", vpnState.generation > dnsState.generation)
            assertFalse(vpnState.internetAllowed)
            assertFalse("the physical-route capture becomes stale", controller.isCurrent(current))
            assertEquals("the unverifiable VPN route cannot issue a fresh capture", null, controller.captureInternet())
        } finally {
            controller.close()
            clearSettings(context)
        }
    }

    @Test
    fun relayOnlyPreferenceChangePublishesStateAndInvalidatesCaptureWithoutRouteChange() {
        val context = isolatedTestContext()
        clearSettings(context)
        val sample = NetworkSample(
            snapshot = snapshot(route = NetworkRouteKind.CELLULAR),
            network = syntheticNetwork(0x6b700008),
        )
        val controller = NetworkPrivacyController(
            context,
            {},
            NetworkSnapshotProvider { sample },
        )
        try {
            assertTrue(controller.updateSettings(DeviceNetworkPrivacySettings()))
            val capture = checkNotNull(controller.captureInternet())
            val previousGeneration = capture.generation

            assertTrue(
                controller.updateSettings(DeviceNetworkPrivacySettings(relayOnly = true)),
            )

            val state = controller.currentState()
            assertTrue(state.settings.relayOnly)
            assertTrue(state.generation > previousGeneration)
            assertFalse(controller.isCurrent(capture))
            assertTrue(state.internetAllowed)
        } finally {
            controller.close()
            clearSettings(context)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun defaultRoutesDoNotProveLanReachabilityButMatchingIpv4AndIpv6PrefixesDo() {
        val ipv4Default = routePrefix("0.0.0.0/0")
        assertFalse(
            "a default Internet route cannot prove reachability to an address exposed by a VPN",
            LanRouteReachability.matches(
                listOf(ipv4Default),
                address("10.2.0.2"),
            ),
        )

        val ipv4Lan = routePrefix("192.168.1.0/24")
        assertTrue(
            "a specific LAN prefix reaches a neighboring host",
            LanRouteReachability.matches(listOf(ipv4Lan), address("192.168.1.59")),
        )
        assertFalse(
            "a specific LAN prefix does not reach another subnet",
            LanRouteReachability.matches(listOf(ipv4Lan), address("192.168.2.59")),
        )

        val ipv6Default = routePrefix("::/0")
        assertFalse(
            "an IPv6 default route cannot prove reachability to a ULA destination",
            LanRouteReachability.matches(
                listOf(ipv6Default),
                address("fd12:3456:789a::2"),
            ),
        )

        val ipv6Lan = routePrefix("fd12:3456:789a::/64")
        assertTrue(
            "a matching ULA prefix reaches its neighboring host",
            LanRouteReachability.matches(listOf(ipv6Lan), address("fd12:3456:789a::20")),
        )
        assertFalse(
            "a ULA prefix does not reach a different /64",
            LanRouteReachability.matches(listOf(ipv6Lan), address("fd12:3456:789b::20")),
        )
    }

    @Test
    fun relayOnlyIceConfigurationContainsOnlyConfiguredTurnUrlsAndNeverDefaultStun() {
        val turnUrl = "turn:relay.example.org:3478?transport=udp"
        val bundle = InternetIceBundle.credentials(
            servers = listOf(
                TurnIceServer(
                    urls = listOf(turnUrl),
                    username = "synthetic-user",
                    credential = "synthetic-credential",
                ),
            ),
            relayOnly = true,
            expiresAtEpochSeconds = 1_900_000_000L,
        )

        val configured = InternetTransportConfig.iceServers(bundle, forceRelayOnly = true)
        val urls = configured.flatMap { it.urls }

        assertEquals(listOf(turnUrl), urls)
        assertFalse(urls.any { it.startsWith("stun:") })
        assertTrue(
            "missing TURN credentials cannot be replaced by a direct/STUN fallback",
            runCatching {
                InternetTransportConfig.iceServers(
                    InternetIceBundle.unavailable(),
                    forceRelayOnly = true,
                )
            }.isFailure,
        )
    }

    private fun isolatedTestContext(): Context =
        IsolatedPreferencesContext(InstrumentationRegistry.getInstrumentation().targetContext)

    private fun clearSettings(context: Context) {
        context.getSharedPreferences("kp_network_privacy_v1", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    private fun snapshot(route: NetworkRouteKind) = EffectiveNetworkSnapshot(
        defaultPresent = true,
        hasInternet = true,
        route = route,
        isVpn = false,
        sameRouteInternetNetworks = 1,
        unknownInternetNetworkPresent = false,
        inventoryKnown = true,
    )

    private fun networkSample(
        capabilities: SyntheticCapabilities,
        linkProperties: LinkPropertiesFingerprintInput,
    ): NetworkSample {
        val entry = NetworkFingerprintEntry(
            networkHandle = capabilities.networkHandle,
            route = capabilities.route,
            hasInternet = capabilities.hasInternet,
            linkProperties = linkProperties,
        )
        return NetworkSample(
            snapshot = EffectiveNetworkSnapshot(
                defaultPresent = true,
                hasInternet = capabilities.hasInternet,
                route = capabilities.route,
                isVpn = capabilities.isVpn,
                sameRouteInternetNetworks = 1,
                unknownInternetNetworkPresent = false,
                inventoryKnown = true,
                linkPropertiesKnown = true,
            ),
            network = Network.fromNetworkHandle(capabilities.networkHandle),
            linkPropertiesFingerprint = NetworkInventoryFingerprint.fingerprintLink(linkProperties),
            inventoryFingerprint = NetworkInventoryFingerprint.compute(
                defaultNetworkHandle = capabilities.networkHandle,
                entries = listOf(entry),
            ),
        )
    }

    private fun linkProperties(
        interfaceName: String,
        address: String,
        route: String,
        dnsServer: String,
    ) = LinkPropertiesFingerprintInput(
        interfaceName = interfaceName,
        addresses = listOf(address),
        routes = listOf(route),
        dnsServers = listOf(dnsServer),
        domains = null,
        privateDnsActive = false,
        privateDnsServerName = null,
        stackedLinks = emptyList(),
    )

    @RequiresApi(33)
    private fun routePrefix(prefix: String): IpPrefix {
        val (addressLiteral, prefixLength) = prefix.split("/", limit = 2)
        return IpPrefix(InetAddress.getByName(addressLiteral), prefixLength.toInt())
    }

    private fun address(value: String): InetAddress = InetAddress.getByName(value)

    private fun syntheticNetwork(netId: Int): Network = Network.fromNetworkHandle(syntheticNetworkHandle(netId))

    private fun syntheticNetworkHandle(netId: Int): Long =
        (netId.toLong() shl 32) or NETWORK_HANDLE_MAGIC

    private class IsolatedPreferencesContext(base: Context) : ContextWrapper(base) {
        private val namespace = "kp_policy_test_${UUID.randomUUID()}_"

        override fun getApplicationContext(): Context = this

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            super.getSharedPreferences(namespace + name, mode)
    }

    private data class SyntheticCapabilities(
        val networkHandle: Long,
        val route: NetworkRouteKind,
        val hasInternet: Boolean,
        val isVpn: Boolean,
        val signalStrengthDbm: Int,
        val downstreamBandwidthKbps: Int,
        val upstreamBandwidthKbps: Int,
    )

    private companion object {
        const val NETWORK_HANDLE_MAGIC = 0xcafed00dL
    }
}
