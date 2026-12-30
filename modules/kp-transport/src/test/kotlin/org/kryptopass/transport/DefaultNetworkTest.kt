package org.kryptopass.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DefaultNetworkTest {
    private fun read(network: () -> String?, capabilities: (String) -> String? = { "caps of $it" }) =
        readDefaultNetwork(network, capabilities)

    @Test
    fun aWayOutComesWithWhatItCanDo() {
        assertEquals("wlan" to "caps of wlan", read({ "wlan" }))
    }

    @Test
    fun noWayOutIsAnAnswer() {
        assertEquals(null to null, read({ null }))
    }

    @Test
    fun askingThatThrowsIsNotTheSameAsNoWayOut() {
        assertNull(read({ throw SecurityException() }))
    }

    @Test
    fun aWayOutThatDoesNotSayWhatItIsCannotBeLookedAt() {
        assertNull(read({ "wlan" }) { null })
        assertNull(read({ "wlan" }) { throw SecurityException() })
    }
}
