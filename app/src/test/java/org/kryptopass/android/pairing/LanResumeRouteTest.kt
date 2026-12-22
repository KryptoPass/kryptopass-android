package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A LAN route kept after a hello is always dialed as the device's own resume path. */
class LanResumeRouteTest {
    @Test
    fun theAnnouncedListenerPortOnThePairedHostIsDialedWithTheLocalDeviceId() {
        val route = RecoveryRoutePolicy.authenticated(handshake = null, lanHost = "192.168.1.20", announcedPort = 41_000)

        assertEquals(RecoveryEndpoint("192.168.1.20", 41_000), route)
        assertEquals(
            "ws://192.168.1.20:41000/kp/lan/v1/resume/$LOCAL_ID",
            lanResumeUrl(checkNotNull(route).host, route.port, LOCAL_ID),
        )
    }

    @Test
    fun anIpv6HostIsBracketed() {
        assertEquals("ws://[fd12::23]:41000/kp/lan/v1/resume/$LOCAL_ID", lanResumeUrl("fd12::23", 41_000, LOCAL_ID))
    }

    @Test
    fun theRouteTheHandshakeResumedThroughWinsOverTheAnnouncement() {
        val handshake = RecoveryEndpoint("192.168.1.21", 42_000)

        assertEquals(handshake, RecoveryRoutePolicy.authenticated(handshake, "192.168.1.20", 41_000))
    }

    @Test
    fun aPeerThatDoesNotListenLeavesNoLanRoute() {
        assertNull(RecoveryRoutePolicy.authenticated(null, "192.168.1.20", 0))
        assertNull(RecoveryRoutePolicy.authenticated(null, null, 41_000))
    }

    private companion object {
        val LOCAL_ID = "a".repeat(64)
    }
}
