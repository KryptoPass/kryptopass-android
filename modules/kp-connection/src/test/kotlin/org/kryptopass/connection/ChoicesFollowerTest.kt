package org.kryptopass.connection

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kryptopass.net.NetworkRules

class ChoicesFollowerTest {
    private var looks = 0
    private var left = 0
    private val follower = ChoicesFollower({ looks++ }, { left++ })
    private val rules = NetworkRules(vpnOnly = false, lanWithVpn = true, lanInterface = null)
    private val chosen = Choices(rules, "wss://one.example.org", false)

    @Test fun theFirstOnesAreLookedAtAndNoRoomIsLeft() {
        follower.apply(chosen)
        assertEquals(1, looks)
        assertEquals(0, left)
    }

    @Test fun anotherServerLeavesTheRoomsOnce() {
        follower.apply(chosen)
        follower.apply(chosen.copy(server = "wss://two.example.org"))
        follower.apply(chosen.copy(server = "wss://two.example.org"))
        assertEquals(1, left)
        assertEquals("the network has nothing to do with it", 1, looks)
    }

    @Test fun anythingElseLeavesNone() {
        follower.apply(chosen)
        follower.apply(chosen.copy(background = true))
        follower.apply(chosen.copy(rules = rules.copy(vpnOnly = true)))
        assertEquals(0, left)
        assertEquals(2, looks)
    }

    @Test fun noServerAnyMoreLeavesTheRooms() {
        follower.apply(chosen)
        follower.apply(chosen.copy(server = null))
        assertEquals(1, left)
    }

    @Test fun notKnowingIsLookedAtButIsNoChangeOfServer() {
        follower.apply(chosen)
        follower.apply(null)
        assertEquals(2, looks)
        assertEquals(0, left)
        follower.apply(chosen)
        assertEquals(0, left)
        follower.apply(null)
        follower.apply(chosen.copy(server = "wss://two.example.org"))
        assertEquals(1, left)
    }
}
