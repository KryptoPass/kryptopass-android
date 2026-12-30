package org.kryptopass.net

import android.net.RouteInfo
import android.os.Build
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities

/** Only translates what Android says: every decision is taken from the look. */
class AndroidNetworkEyes(private val manager: ConnectivityManager?) : NetworkEyes {
    override fun look(): NetworkLook {
        val manager = manager ?: return NetworkLook(WayOut.Unknown, null)
        val asked = runCatching { manager.activeNetwork }
        val wayOut = if (asked.isFailure) {
            WayOut.Unknown
        } else {
            asked.getOrNull()?.let { WayOut.By(seen(manager, it)) } ?: WayOut.None
        }
        // Obsolete, but the only reading of all of them at once.
        @Suppress("DEPRECATION")
        val all = runCatching { manager.allNetworks.map { seen(manager, it) } }.getOrNull()
        return NetworkLook(wayOut, all)
    }

    private fun seen(manager: ConnectivityManager, network: Network): SeenNetwork {
        val capabilities = runCatching { manager.getNetworkCapabilities(network) }.getOrNull()
        return SeenNetwork(
            handle = network.networkHandle,
            kind = capabilities?.let { kindOf(transportsOf(it)) },
            hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
            link = runCatching { manager.getLinkProperties(network)?.let(::linkOf) }.getOrNull(),
        )
    }

    private fun transportsOf(capabilities: NetworkCapabilities): Set<Transport> =
        TRANSPORTS.filterKeys(capabilities::hasTransport).values.toSet()

    private fun linkOf(properties: LinkProperties) = SeenLink(
        interfaceName = properties.interfaceName,
        addresses = properties.linkAddresses.map { Prefix(it.address, it.prefixLength) },
        routes = properties.routes.map {
            Route(Prefix(it.destination.address, it.destination.prefixLength), it.gateway, it.`interface`, endOf(it))
        },
        dns = properties.dnsServers,
        domains = properties.domains,
        privateDns = properties.isPrivateDnsActive,
        privateDnsName = properties.privateDnsServerName,
    )

    private fun endOf(route: RouteInfo): RouteEnd = when {
        // The type is only told since Android 13. Before it there were no exclusions, and a route of length zero that is
        // not a default one leads nowhere.
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ->
            if (route.destination.prefixLength == 0 && !route.isDefaultRoute) RouteEnd.Blocks else RouteEnd.Goes
        route.type == RouteInfo.RTN_THROW -> RouteEnd.Leaves
        route.type == RouteInfo.RTN_UNREACHABLE -> RouteEnd.Blocks
        else -> RouteEnd.Goes
    }

    private companion object {
        val TRANSPORTS = mapOf(
            NetworkCapabilities.TRANSPORT_WIFI to Transport.Wifi,
            NetworkCapabilities.TRANSPORT_CELLULAR to Transport.Cellular,
            NetworkCapabilities.TRANSPORT_ETHERNET to Transport.Ethernet,
            NetworkCapabilities.TRANSPORT_VPN to Transport.Vpn,
            NetworkCapabilities.TRANSPORT_BLUETOOTH to Transport.Other,
            NetworkCapabilities.TRANSPORT_WIFI_AWARE to Transport.Other,
            NetworkCapabilities.TRANSPORT_LOWPAN to Transport.Other,
            NetworkCapabilities.TRANSPORT_USB to Transport.Other,
            NetworkCapabilities.TRANSPORT_THREAD to Transport.Other,
            NetworkCapabilities.TRANSPORT_SATELLITE to Transport.Other,
        )
    }
}
