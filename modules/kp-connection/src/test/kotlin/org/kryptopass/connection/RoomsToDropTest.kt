package org.kryptopass.connection

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kryptopass.net.NetworkRules

class RoomsToDropTest {
    private val one = HostedRoom("aa", "wss://one.example.org", "11")
    private val two = HostedRoom("bb", "wss://two.example.org", "22")
    private val rooms = listOf(one, two)

    private fun chosen(server: String?) =
        Choices(NetworkRules(vpnOnly = false, lanWithVpn = true, lanInterface = null), server, background = false)

    @Test fun aRoomOfTheChosenServerStays() {
        assertEquals(listOf(two), roomsToDrop(rooms, chosen(one.relayOrigin)))
        assertEquals(emptyList<HostedRoom>(), roomsToDrop(listOf(two), chosen(two.relayOrigin)))
    }

    @Test fun withNoServerThatCanBeUsedAllAreDropped() {
        assertEquals(rooms, roomsToDrop(rooms, chosen(null)))
    }

    @Test fun notKnowingDropsNone() {
        assertEquals(emptyList<HostedRoom>(), roomsToDrop(rooms, null))
    }
}
