package org.kryptopass.android.pairing

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test
import org.kryptopass.android.pairing.VpnCandidateCheck.Verdict

class VpnCandidateCheckTest {
    private val vpn = setOf(InetAddress.getByName("10.8.0.2"), InetAddress.getByName("fd00::2"))

    @Test
    fun withoutVpnEveryCandidatePasses() {
        assertEquals(Verdict.OK, VpnCandidateCheck.classify(host("192.168.1.83"), null))
    }

    @Test
    fun hostCandidatesMustCarryAVpnAddress() {
        assertEquals(Verdict.OK, VpnCandidateCheck.classify(host("10.8.0.2"), vpn))
        assertEquals(Verdict.OK, VpnCandidateCheck.classify(host("fd00:0:0:0:0:0:0:2"), vpn))
        assertEquals(Verdict.OFF_VPN_INTERFACE, VpnCandidateCheck.classify(host("192.168.1.83"), vpn))
        assertEquals(Verdict.UNVERIFIABLE, VpnCandidateCheck.classify(host("6f1c2a.local"), vpn))
    }

    @Test
    fun reflexiveCandidatesMustBeGatheredOnTheVpn() {
        assertEquals(Verdict.OK, VpnCandidateCheck.classify(srflx("203.0.113.9", "10.8.0.2"), vpn))
        assertEquals(Verdict.OFF_VPN_INTERFACE, VpnCandidateCheck.classify(srflx("198.51.100.4", "192.168.1.83"), vpn))
        assertEquals(Verdict.UNVERIFIABLE, VpnCandidateCheck.classify(srflx("203.0.113.9", "0.0.0.0"), vpn))
    }

    @Test
    fun relayCandidatesPass() {
        assertEquals(
            Verdict.OK,
            VpnCandidateCheck.classify("a=candidate:3 1 udp 41885439 192.0.2.7 3478 typ relay raddr 203.0.113.9 rport 4000", vpn),
        )
    }

    private fun host(address: String) = "a=candidate:1 1 udp 2122260223 $address 50000 typ host generation 0"
    private fun srflx(address: String, base: String) =
        "a=candidate:2 1 udp 1686052607 $address 50001 typ srflx raddr $base rport 50000 generation 0"
}
