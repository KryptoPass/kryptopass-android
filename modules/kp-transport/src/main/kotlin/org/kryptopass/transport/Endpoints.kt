package org.kryptopass.transport

/** One address the offering device listens on, already checked as a LAN literal. */
data class LanEndpoint(val host: String, val port: Int) {
    override fun toString(): String = "LanEndpoint(family=${if (':' in host) "ipv6" else "ipv4"}, port=$port)"
}

/** Where an already trusted device was last reached: a LAN listener, or a relay room. */
data class RecoveryEndpoint(
    val host: String,
    val port: Int,
    val relayOrigin: String? = null,
    val roomHex: String? = null,
) {
    val isInternetMode: Boolean
        get() = relayOrigin != null || roomHex != null

    override fun toString(): String = "RecoveryEndpoint(internet=$isInternetMode)"
}
