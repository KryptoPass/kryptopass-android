package org.kryptopass.android.pairing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recovery route preference must honor local network policy before switching carriers. */
class RecoveryRoutePolicyTest {
    @Test
    fun matchingTrustedLanRouteIsPreferredOverCachedInternetWhenLanIsAllowed() {
        assertTrue(
            RecoveryRoutePolicy.preferLan(
                cachedInternet = true,
                lanAvailable = true,
                lanAllowed = true,
                relayOnly = false,
            ),
        )
        assertEquals(
            RecoveryRoutePolicy.Selection.LAN,
            RecoveryRoutePolicy.select(
                cachedInternet = true,
                lanAvailable = true,
                lanAllowed = true,
                internetAllowed = true,
                relayOnly = false,
            ),
        )
    }

    @Test
    fun requireVpnWithoutExplicitLanExceptionNeverFallsBackToMatchingLanRoute() {
        assertFalse(
            RecoveryRoutePolicy.preferLan(
                cachedInternet = true,
                lanAvailable = true,
                lanAllowed = false,
                relayOnly = false,
            ),
        )
        assertEquals(
            "without the VPN exception the controller has no allowed fallback route",
            RecoveryRoutePolicy.Selection.NONE,
            RecoveryRoutePolicy.select(
                cachedInternet = true,
                lanAvailable = true,
                lanAllowed = false,
                internetAllowed = false,
                relayOnly = false,
            ),
        )
    }

    @Test
    fun explicitLanExceptionAllowsMatchingLanWhenStrictVpnBlocksInternet() {
        assertEquals(
            RecoveryRoutePolicy.Selection.LAN,
            RecoveryRoutePolicy.select(
                cachedInternet = true,
                lanAvailable = true,
                lanAllowed = true,
                internetAllowed = false,
                relayOnly = false,
            ),
        )
    }

    @Test
    fun noMatchingLanRouteOrDisallowedLanDoesNotReplaceCachedInternetRoute() {
        assertFalse(
            RecoveryRoutePolicy.preferLan(
                cachedInternet = true,
                lanAvailable = false,
                lanAllowed = true,
                relayOnly = false,
            ),
        )
        assertFalse(
            RecoveryRoutePolicy.preferLan(
                cachedInternet = true,
                lanAvailable = true,
                lanAllowed = false,
                relayOnly = false,
            ),
        )
    }
}
