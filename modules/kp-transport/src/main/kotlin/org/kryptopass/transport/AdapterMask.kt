package org.kryptopass.transport

import org.kryptopass.core.ffi.RouteKind
import org.webrtc.PeerConnection.AdapterType
import org.webrtc.PeerConnectionFactory.Options

// The Java `Options` wrapper of this WebRTC leaves these out; the native enum ignores by them too.
private val CELLULAR_SUBTYPES = listOf(
    AdapterType.CELLULAR_2G, AdapterType.CELLULAR_3G, AdapterType.CELLULAR_4G, AdapterType.CELLULAR_5G,
).fold(0) { mask, type -> mask or type.bitMask }

private val KNOWN_TYPES = Options.ADAPTER_TYPE_ETHERNET or Options.ADAPTER_TYPE_WIFI or Options.ADAPTER_TYPE_CELLULAR or
    Options.ADAPTER_TYPE_VPN or Options.ADAPTER_TYPE_LOOPBACK or Options.ADAPTER_TYPE_ANY or CELLULAR_SUBTYPES

/** The adapter types WebRTC must not use, so that only [route] is left. An unknown adapter is 0 in WebRTC: no mask can ignore it. */
internal fun adapterMask(route: RouteKind): Int {
    val kept = when (route) {
        RouteKind.WIFI -> Options.ADAPTER_TYPE_WIFI
        RouteKind.CELLULAR -> Options.ADAPTER_TYPE_CELLULAR or CELLULAR_SUBTYPES
        RouteKind.ETHERNET -> Options.ADAPTER_TYPE_ETHERNET
        RouteKind.VPN -> Options.ADAPTER_TYPE_VPN
        RouteKind.OTHER -> 0
    }
    return KNOWN_TYPES and kept.inv()
}
