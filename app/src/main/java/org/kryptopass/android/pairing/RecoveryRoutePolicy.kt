package org.kryptopass.android.pairing

/** The one LAN reconnect route: a resume session scoped to the dialing device's DeviceId. */
internal fun lanResumeUrl(host: String, port: Int, localDeviceIdHex: String): String {
    val urlHost = if (':' in host) "[$host]" else host
    return "ws://$urlHost:$port/kp/lan/v1/resume/$localDeviceIdHex"
}

/** Transport preference for an already authorized peer; hints still require a fresh Noise check. */
internal object RecoveryRoutePolicy {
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

    /**
     * The route to keep after an authenticated hello: the one this handshake resumed through, or
     * else the LAN host it paired on with the listener port the peer announced.
     */
    fun authenticated(handshake: RecoveryEndpoint?, lanHost: String?, announcedPort: Int): RecoveryEndpoint? =
        handshake ?: lanHost?.takeIf { announcedPort in 1..65535 }?.let { RecoveryEndpoint(it, announcedPort) }

    fun preferLan(cachedInternet: Boolean, lanAvailable: Boolean, lanAllowed: Boolean, relayOnly: Boolean): Boolean =
        select(cachedInternet, lanAvailable, lanAllowed, internetAllowed = true, relayOnly) == Selection.LAN
}
