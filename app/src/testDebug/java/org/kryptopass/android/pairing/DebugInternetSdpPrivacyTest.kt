package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DebugInternetSdpPrivacyTest {
    @Test
    fun relayOnlySdpPublishesRelayCandidateWithRedactedRelatedAndNoDirectAddresses() {
        val sdp = localOffer(
            listOf(
                "a=candidate:host1 1 udp 2130706431 192.168.1.25 5000 typ host",
                "a=candidate:srflx1 1 udp 1694498815 1.1.1.1 5001 typ srflx raddr 10.0.0.8 rport 5000",
                "a=candidate:relay1 1 udp 1677734911 8.8.4.4 5002 typ relay raddr 10.0.0.9 rport 5003",
            ),
        )

        val sanitized = DebugInternetSdpPrivacy.sanitize(sdp, relayOnly = true)

        assertNotNull("a usable relay candidate remains", sanitized)
        val output = checkNotNull(sanitized)
        val candidates = output.lineSequence().filter { it.startsWith("a=candidate:") }.toList()
        assertEquals(1, candidates.size)
        assertTrue(candidates.single().contains(" typ relay"))
        assertTrue(candidates.single().contains("raddr 0.0.0.0"))
        assertTrue(candidates.single().contains("rport 0"))
        assertFalse(output.contains("192.168.1.25"))
        assertFalse(output.contains("1.1.1.1"))
        assertFalse(output.contains("10.0.0.8"))
        assertFalse(output.contains("10.0.0.9"))
    }

    @Test
    fun relayOnlySdpFailsClosedWhenNoRelayCandidateExists() {
        val sdp = localOffer(
            listOf(
                "a=candidate:host1 1 udp 2130706431 192.168.1.25 5000 typ host",
                "a=candidate:srflx1 1 udp 1694498815 1.1.1.1 5001 typ srflx raddr 10.0.0.8 rport 5000",
            ),
        )

        assertNull("relay-only mode cannot fall back to host or server-reflexive candidates", DebugInternetSdpPrivacy.sanitize(sdp, relayOnly = true))
    }

    @Test
    fun relayOnlySdpRejectsMalformedOrEmptyDescriptions() {
        assertNull(DebugInternetSdpPrivacy.sanitize("", relayOnly = true))
        assertNull(
            DebugInternetSdpPrivacy.sanitize(
                localOffer(listOf("a=candidate:relay1 1 udp 1677734911 8.8.4.4 0 typ relay")),
                relayOnly = true,
            ),
        )
    }

    private fun localOffer(candidates: List<String>) = listOf(
        "v=0",
        "o=- 123456 2 IN IP4 100.64.0.9",
        "s=-",
        "t=0 0",
        "c=IN IP4 127.0.0.1",
        "m=application 9 UDP/DTLS/SCTP webrtc-datachannel",
        "a=ice-ufrag:SyntheticUfrag123",
        "a=ice-pwd:SyntheticPassword123456789012",
    ).plus(candidates).joinToString(separator = "\r\n", postfix = "\r\n")
}
