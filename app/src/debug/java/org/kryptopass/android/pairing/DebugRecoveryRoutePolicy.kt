package org.kryptopass.android.pairing

/** Transport preference for an already authorized peer; hints still require a fresh Noise check. */
internal object DebugRecoveryRoutePolicy {
    enum class Selection { LAN, INTERNET, NONE }

    fun select(
        cachedInternet: Boolean,
        lanAvailable: Boolean,
        lanAllowed: Boolean,
        internetAllowed: Boolean,
        relayOnly: Boolean,
    ): Selection = when {
        lanAvailable && lanAllowed && !relayOnly -> Selection.LAN
        cachedInternet && internetAllowed -> Selection.INTERNET
        else -> Selection.NONE
    }

    fun preferLan(cachedInternet: Boolean, lanAvailable: Boolean, lanAllowed: Boolean, relayOnly: Boolean): Boolean =
        select(cachedInternet, lanAvailable, lanAllowed, internetAllowed = true, relayOnly) == Selection.LAN
}
