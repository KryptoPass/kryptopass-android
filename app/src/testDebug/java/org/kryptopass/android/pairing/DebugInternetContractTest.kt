package org.kryptopass.android.pairing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugInternetContractTest {
    @Test
    fun relayOriginRequiresWssExceptExplicitLoopbackTestOverride() {
        for (origin in listOf(
            "wss://signal.kryptopass.org",
            "wss://signal.kryptopass.org:8443/",
            "wss://8.8.8.8",
            "wss://[2606:4700:4700::1111]:8443",
        )) {
            assertTrue("expected valid relay origin: $origin", DebugInternetTransportConfig.isValidRelayOrigin(origin))
        }

        val localOrigin = "ws://127.0.0.1:8787"
        assertFalse(DebugInternetTransportConfig.isValidRelayOrigin(localOrigin))
        assertTrue(DebugInternetTransportConfig.isValidRelayOrigin(localOrigin, allowLocalWsForTests = true))
        assertFalse(
            DebugInternetTransportConfig.isValidRelayOrigin(
                "ws://signal.kryptopass.org",
                allowLocalWsForTests = true,
            ),
        )
    }

    @Test
    fun relayOriginRejectsCredentialsNonRootPathsQueriesFragmentsAndInvalidPorts() {
        for (origin in listOf(
            "http://signal.kryptopass.org",
            "wss://user:password@signal.kryptopass.org",
            "wss://signal.kryptopass.org/relay",
            "wss://signal.kryptopass.org?room=abc",
            "wss://signal.kryptopass.org#fragment",
            "wss://signal.kryptopass.org:0",
            "wss://signal.kryptopass.org:65536",
            "ws://192.168.1.25",
        )) {
            assertFalse("expected invalid relay origin: $origin", DebugInternetTransportConfig.isValidRelayOrigin(origin))
        }
        assertFalse(
            DebugInternetTransportConfig.isValidRelayOrigin(
                "ws://192.168.1.25",
                allowLocalWsForTests = true,
            ),
        )
    }

    @Test
    fun turnConfigurationAcceptsStandardOpaqueUrlsAndRejectsMalformedInputs() {
        DebugInternetTransportConfig.clearTurn()
        try {
            assertTrue(
                DebugInternetTransportConfig.configureTurn(
                    listOf(
                        "turn:turn.example.org:3478?transport=udp",
                        "turns:[2606:4700:4700::1111]:5349?transport=tcp",
                    ),
                    username = "local-user",
                    password = "local-password",
                ),
            )

            for (url in listOf(
                "TURN:turn.example.org:3478",
                "turn:user@turn.example.org:3478",
                "turn:turn.example.org:3478/path",
                "turn:turn.example.org:3478?transport=udp&extra=1",
                "turn:turn.example.org:0",
                "turn:turn.example.org:65536",
                "turn:2606:4700::1111:3478",
            )) {
                assertFalse(
                    "expected invalid TURN URL: $url",
                    DebugInternetTransportConfig.configureTurn(listOf(url), "local-user", "local-password"),
                )
            }
            assertFalse(
                DebugInternetTransportConfig.configureTurn(
                    listOf("turn:turn.example.org:3478"),
                    username = "",
                    password = "local-password",
                ),
            )
            assertFalse(
                DebugInternetTransportConfig.configureTurn(
                    listOf("turn:turn.example.org:3478"),
                    username = "local-user",
                    password = "invalid\npassword",
                ),
            )
            assertFalse(
                DebugInternetTransportConfig.configureTurn(
                    List(5) { "turn:turn.example.org:3478" },
                    username = "local-user",
                    password = "local-password",
                ),
            )
        } finally {
            DebugInternetTransportConfig.clearTurn()
        }
    }

    @Test
    fun internetAddressPolicySeparatesGlobalPrivateAndReservedAddresses() {
        assertTrue(DebugInternetAddress.isAllowed("8.8.8.8"))
        assertTrue(DebugInternetAddress.isAllowed("2606:4700:4700::1111"))

        assertTrue(DebugInternetAddress.isAllowed("192.168.1.23", allowPrivateIpv4 = true))
        assertFalse(DebugInternetAddress.isAllowed("192.168.1.23"))
        assertTrue(DebugInternetAddress.isAllowed("10.2.3.4", allowPrivateIpv4 = true))
        assertFalse(DebugInternetAddress.isAllowed("10.2.3.4"))

        for (address in listOf(
            "0.0.0.0",
            "127.0.0.1",
            "100.64.0.1",
            "169.254.1.2",
            "192.0.2.1",
            "198.51.100.1",
            "203.0.113.1",
            "224.0.0.1",
            "2001:db8::1",
            "fe80::1",
            "ff02::1",
            "fe80::1%wlan0",
        )) {
            assertFalse("expected non-routable ICE address: $address", DebugInternetAddress.isAllowed(address))
        }
    }

    @Test
    fun lanAddressPolicyStillAcceptsLocalAddressesAndRejectsPublicAddresses() {
        for (address in listOf(
            "192.168.1.23",
            "10.0.0.5",
            "172.16.0.5",
            "169.254.1.5",
            "127.0.0.1",
            "fd12:3456::5",
            "::1",
        )) {
            assertTrue("expected LAN address to remain allowed: $address", DebugLanAddress.isAllowed(address))
        }

        for (address in listOf("8.8.8.8", "2606:4700:4700::1111", "192.0.2.1")) {
            assertFalse("expected non-LAN address to remain rejected: $address", DebugLanAddress.isAllowed(address))
        }
    }
}
