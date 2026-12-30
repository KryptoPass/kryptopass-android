package org.kryptopass.net

import org.kryptopass.core.ffi.NetworkFacts
import org.kryptopass.core.ffi.RouteKind

/** What the rule and the gate need of one look. */
fun readingOf(look: NetworkLook): NetworkReading<NetworkLook> = NetworkReading(factsOf(look), look.wayOut, look)

private fun factsOf(look: NetworkLook): NetworkFacts {
    if (look.wayOutUnknown) return UNREADABLE_FACTS
    val way = (look.wayOut as? WayOut.By)?.network
    val kind = way?.kind
    val seen = look.networks
    // The way out and the list are asked apart: if they do not agree, it changed in between and none counts.
    val listed = way != null && seen.orEmpty().any { it.handle == way.handle && it.kind == kind }
    return NetworkFacts(
        route = kind,
        hasInternet = way?.hasInternet == true,
        vpn = kind == RouteKind.VPN,
        // Networks without Internet count too: WebRTC can still probe through them.
        sameKindNetworks = (if (listed) seen.orEmpty().count { it.kind == kind } else 0).toUInt(),
        unknownNetworkPresent = seen == null || seen.any { it.kind == RouteKind.OTHER },
        inventoryKnown = seen != null && seen.all { it.kind != null },
        // Stricter than the core asks: a VPN without addresses leaves nothing to check the candidates against.
        addressesKnown = seen != null && seen.all { it.link != null } &&
            (way == null || way.link?.addresses?.isNotEmpty() == true),
    )
}

internal enum class Transport { Wifi, Cellular, Ethernet, Vpn, Other }

/** The kind of a network that says it goes by all of [transports]. */
internal fun kindOf(transports: Set<Transport>): RouteKind {
    if (Transport.Vpn in transports) return RouteKind.VPN
    return when (transports.singleOrNull()) {
        Transport.Wifi -> RouteKind.WIFI
        Transport.Cellular -> RouteKind.CELLULAR
        Transport.Ethernet -> RouteKind.ETHERNET
        else -> RouteKind.OTHER
    }
}
