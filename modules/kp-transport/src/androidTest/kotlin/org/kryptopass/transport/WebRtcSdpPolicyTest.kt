package org.kryptopass.transport

import android.content.Context
import android.content.ContextWrapper
import android.net.Network
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises SDP filtering without opening a WebSocket or creating a peer connection. */
@RunWith(AndroidJUnit4::class)
class WebRtcSdpPolicyTest {
    @Test
    fun internetOfferDropsTcpAndUnsafeCandidatesAndNormalizesOriginAndConnectionMetadata() =
        withInternetTransport { transport ->
            val udp = candidate("udp", "udp", "1.1.1.1", 50_000, "host")
            val tcp = candidate("tcp", "tcp", "1.1.1.1", 50_001, "host", "tcptype active")
            val cgnat = candidate("cgnat", "udp", "100.64.0.7", 50_002, "host")
            val loopback = candidate("loopback", "udp", "127.0.0.1", 50_003, "host")

            val sanitized = sanitize(transport, localOffer(listOf(tcp, udp, cgnat, loopback)))

            assertNotNull("an offer with one allowed UDP candidate survives", sanitized)
            val output = checkNotNull(sanitized)
            assertTrue(output.contains("o=- 123456 2 IN IP4 0.0.0.0\r\n"))
            assertTrue(output.contains("c=IN IP4 0.0.0.0\r\n"))
            assertFalse(output.contains("100.64.0.7"))
            assertFalse(output.contains("127.0.0.1"))
            assertEquals(
                listOf(udp),
                output.lineSequence().filter { it.startsWith("a=candidate:") }.toList(),
            )
            assertTrue("the resulting local offer still passes the answer validator", isSafe(transport, output))
        }

    @Test
    fun internetOfferFailsWhenOnlyTcpOrOnlyProhibitedCandidatesRemain() =
        withInternetTransport { transport ->
            val tcp = candidate("tcp", "tcp", "1.1.1.1", 50_001, "host", "tcptype active")
            val reserved = candidate("reserved", "udp", "192.0.2.7", 50_002, "host")

            assertNull("TCP-only offer has no allowed ICE candidate", sanitize(transport, localOffer(listOf(tcp))))
            assertNull(
                "an offer with only a reserved-address candidate is rejected",
                sanitize(transport, localOffer(listOf(reserved))),
            )
        }

    private fun relayOnlyIce() = InternetIceBundle.credentials(
        servers = listOf(TurnIceServer(listOf("turn:relay.example.org:3478?transport=udp"), "synthetic-user", "synthetic-credential")),
        relayOnly = true,
        expiresAtEpochSeconds = 1_900_000_000L,
    )

    @Test
    fun relayOnlyOfferRedactsInterfaceAndRelatedAddressesAndDropsDirectCandidates() =
        withInternetTransport { transport ->
            val network = syntheticNetwork(0x6b700101)
            val capture = InternetNetworkCapture(
                generation = 7,
                network = network,
                networkIgnoreMask = 0,
            )
            transport.configureNetworkPolicy(capture) { it == capture }
            transport.setInternetIce(relayOnlyIce())

            val host = candidate("privatehost", "udp", "192.168.1.23", 50_100, "host")
            val srflx = candidate(
                "publicsrflx",
                "udp",
                "1.1.1.1",
                50_101,
                "srflx",
                "raddr 10.0.0.8 rport 50100",
            )
            val relay = candidate(
                "relay",
                "udp",
                "8.8.4.4",
                50_102,
                "relay",
                "raddr 10.0.0.9 rport 50101",
            )

            val sanitized = checkNotNull(sanitize(transport, localOffer(listOf(host, srflx, relay))))
            val candidates = sanitized.lineSequence().filter { it.startsWith("a=candidate:") }.toList()
            assertEquals(1, candidates.size)
            assertTrue(candidates.single().contains("typ relay"))
            assertTrue(candidates.single().contains("raddr 0.0.0.0 rport 0"))
            for (address in listOf("192.168.1.23", "1.1.1.1", "10.0.0.8", "10.0.0.9")) {
                assertFalse("the local SDP does not advertise $address", sanitized.contains(address))
            }
            assertTrue(sanitized.contains("o=- 123456 2 IN IP4 0.0.0.0\r\n"))
            assertTrue(sanitized.contains("c=IN IP4 0.0.0.0\r\n"))
            assertTrue("the sanitized relay-only offer remains valid", isSafe(transport, sanitized))
        }

    @Test
    fun relayOnlyOfferWithNoRelayCandidateFailsWithoutDirectFallback() =
        withInternetTransport { transport ->
            val capture = InternetNetworkCapture(
                generation = 8,
                network = syntheticNetwork(0x6b700102),
                networkIgnoreMask = 0,
            )
            transport.configureNetworkPolicy(capture) { it == capture }
            transport.setInternetIce(relayOnlyIce())

            val host = candidate("privatehost", "udp", "192.168.1.23", 50_100, "host")
            val srflx = candidate("publicsrflx", "udp", "1.1.1.1", 50_101, "srflx")
            assertNull(sanitize(transport, localOffer(listOf(host, srflx))))
        }

    @Test
    fun answerContainingTcpCandidateFailsTheRemoteAnswerPolicy() = withInternetTransport { transport ->
        val udp = candidate("udp", "udp", "1.1.1.1", 50_000, "host")
        val tcp = candidate("tcp", "tcp", "1.1.1.1", 50_001, "host", "tcptype active")
        val validAnswer = localOffer(listOf(udp))
        val tcpAnswer = localOffer(listOf(udp, tcp))

        assertTrue("UDP-only answer is accepted by the shared answer validator", isSafe(transport, validAnswer))
        assertFalse(
            "a parsed answer that still advertises TCP is rejected before installation",
            isSafe(transport, parseAnswer(transport, tcpAnswer)),
        )
    }

    @Test
    fun internetAnswerAllowsUlaOnlyForHostAndRejectsOtherNonGlobalIpv6Destinations() =
        withInternetTransport { transport ->
            assertTrue(
                "a host UDP candidate may use a private ULA address",
                isSafe(transport, localOffer(listOf(candidate("ula-host", "udp", "fd12:3456::5", 50_010, "host")))),
            )

            for (type in listOf("srflx", "prflx", "relay")) {
                assertFalse(
                    "ULA is not a valid $type destination",
                    isSafe(
                        transport,
                        localOffer(listOf(candidate("ula-$type", "udp", "fd12:3456::5", 50_011, type))),
                    ),
                )
            }

            for (address in listOf("::1", "fe80::1")) {
                assertFalse(
                    "non-global IPv6 destination remains rejected: $address",
                    isSafe(
                        transport,
                        localOffer(listOf(candidate("blocked-v6", "udp", address, 50_012, "host"))),
                    ),
                )
            }
        }

    @Test
    fun lanPolicyStillAcceptsPrivateHostAndRejectsGlobalSrflxCandidate() = withLanTransport { transport ->
        assertTrue(
            allowedCandidate(transport, candidate("lanhost", "udp", "192.168.1.44", 41_000, "host")),
        )
        assertFalse(
            allowedCandidate(
                transport,
                candidate("global", "udp", "8.8.8.8", 41_001, "srflx", "raddr 192.168.1.44 rport 41000"),
            ),
        )
    }

    private fun withInternetTransport(block: (WebRtcTransport) -> Unit) {
        val roomId = ByteArray(32) { index -> (0x41 + index).toByte() }
        val localDeviceId = ByteArray(32) { index -> (0x61 + index).toByte() }
        val transport = try {
            WebRtcTransport.forInternetReconnect(
                testContext(),
                RELAY,
                roomId,
                localDeviceId,
            )
        } finally {
            roomId.fill(0)
            localDeviceId.fill(0)
        }
        try {
            block(transport)
        } finally {
            transport.close()
        }
    }

    private fun withLanTransport(block: (WebRtcTransport) -> Unit) {
        val sessionId = ByteArray(16) { index -> (0x21 + index).toByte() }
        val transport = try {
            WebRtcTransport(
                testContext(),
                "192.168.1.44",
                41_234,
                sessionId,
            )
        } finally {
            sessionId.fill(0)
        }
        try {
            block(transport)
        } finally {
            transport.close()
        }
    }

    private fun sanitize(transport: WebRtcTransport, sdp: String): String? =
        invokePrivate(transport, "sanitizeLocalOfferSdp", sdp) as? String

    private fun isSafe(transport: WebRtcTransport, sdp: String): Boolean =
        invokePrivate(transport, "isSafeDataOnlySdp", sdp) as Boolean

    private fun parseAnswer(transport: WebRtcTransport, sdp: String): String =
        checkNotNull(
            invokePrivate(
                transport,
                "parseAnswerSignal",
                JSONObject().put("v", 1).put("type", "answer").put("sdp", sdp).toString(),
            ) as? String,
        )

    private fun allowedCandidate(transport: WebRtcTransport, candidate: String): Boolean =
        invokePrivate(transport, "isAllowedCandidate", candidate) as Boolean

    private fun syntheticNetwork(netId: Int): Network =
        Network.fromNetworkHandle((netId.toLong() shl 32) or NETWORK_HANDLE_MAGIC)

    private fun testContext(): Context =
        TestApplicationContext(InstrumentationRegistry.getInstrumentation().context)

    private class TestApplicationContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
    }

    private fun invokePrivate(transport: WebRtcTransport, name: String, value: String): Any? {
        val method = transport.javaClass.getDeclaredMethod(name, String::class.java)
        method.isAccessible = true
        return method.invoke(transport, value)
    }

    private fun localOffer(candidates: List<String>): String = listOf(
        "v=0",
        "o=- 123456 2 IN IP4 100.64.0.9",
        "s=-",
        "t=0 0",
        "c=IN IP4 127.0.0.1",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel",
        "a=ice-ufrag:SyntheticUfrag123",
        "a=ice-pwd:SyntheticIcePassword987",
        "a=sctp-port:5000",
    ).plus(candidates).joinToString(separator = "\r\n", postfix = "\r\n")

    private fun candidate(
        foundation: String,
        protocol: String,
        address: String,
        port: Int,
        type: String,
        extensions: String = "",
    ): String =
        "a=candidate:$foundation 1 $protocol 2122260222 $address $port typ $type" +
            extensions.takeIf(String::isNotEmpty)?.let { " $it" }.orEmpty()

    private companion object {
        const val RELAY = "wss://signal.kryptopass.org"
        const val NETWORK_HANDLE_MAGIC = 0xcafed00dL
    }
}
