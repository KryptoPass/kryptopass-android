package org.kryptopass.transport

import org.junit.Assert.assertEquals
import org.junit.Test
import org.kryptopass.core.ffi.RouteKind

/** The bits are the ones of the native `AdapterType` of WebRTC. */
class AdapterMaskTest {
    private val ethernet = 1
    private val wifi = 2
    private val cellular = 4
    private val vpn = 8
    private val cellularSubtypes = 64 or 128 or 256 or 512
    private val known = ethernet or wifi or cellular or vpn or 16 or 32 or cellularSubtypes

    private fun left(route: RouteKind) = known and adapterMask(route).inv()

    @Test
    fun onlyTheKindOfTheRouteIsLeft() {
        assertEquals(wifi, left(RouteKind.WIFI))
        assertEquals(ethernet, left(RouteKind.ETHERNET))
        assertEquals(vpn, left(RouteKind.VPN))
    }

    @Test
    fun mobileIsLeftWithEveryGeneration() {
        assertEquals(cellular or cellularSubtypes, left(RouteKind.CELLULAR))
    }

    @Test
    fun anUnknownKindLeavesNoKnownAdapter() {
        assertEquals(known, adapterMask(RouteKind.OTHER))
    }
}
