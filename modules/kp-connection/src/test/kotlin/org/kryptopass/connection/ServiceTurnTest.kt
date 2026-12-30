package org.kryptopass.connection

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kryptopass.net.NetworkRules

class ServiceTurnTest {
    private val chosen = Choices(NetworkRules(vpnOnly = false, lanWithVpn = true, lanInterface = null), null, background = true)

    @Test fun itWaitsWhileNothingIsKnownAndThenDoesWhatWasChosen() {
        assertEquals(ServiceTurn.Wait, serviceTurn(null))
        assertEquals(ServiceTurn.Stay, serviceTurn(chosen))
        assertEquals(ServiceTurn.Stop, serviceTurn(chosen.copy(background = false)))
    }
}
