package org.kryptopass.net

import org.kryptopass.core.ffi.NetworkSettings

/** What the person chose. Without default values: only the owner of the settings knows them. */
data class NetworkRules(
    /** Internet only through a VPN. */
    val vpnOnly: Boolean,
    /** The local network also while a VPN is on, if the VPN allows it. */
    val lanWithVpn: Boolean,
    /** The only Wi-Fi or Ethernet interface the local network may use. Null: the one that the system uses. */
    val lanInterface: String?,
) {
    /** The part that the rule of the core looks at. */
    val settings: NetworkSettings get() = NetworkSettings(vpnOnly, lanWithVpn)

    override fun toString(): String = "NetworkRules(vpnOnly=$vpnOnly, lanWithVpn=$lanWithVpn)"
}
