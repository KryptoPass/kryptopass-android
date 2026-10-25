package org.kryptopass.android.pairing

import android.net.IpPrefix
import java.net.InetAddress

/** A default Internet gateway does not prove that a discovered LAN address is reachable. */
internal object DebugLanRouteReachability {
    fun matches(prefixes: List<IpPrefix>, destination: InetAddress): Boolean = prefixes.any { prefix ->
        runCatching {
            prefix.prefixLength > 0 && prefix.contains(destination)
        }.getOrDefault(false)
    }
}
