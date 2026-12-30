package org.kryptopass.net

import java.net.InetAddress
import org.kryptopass.core.ffi.RouteKind

/**
 * One look at the networks of the phone, without any type of Android.
 *
 * @param networks null: the list cannot be read.
 */
class NetworkLook(val wayOut: WayOut, val networks: List<SeenNetwork>?) {
    /** Whether nobody knows what the way out is: [WayOut.Unknown], or a network that does not say what it is. */
    val wayOutUnknown: Boolean get() = wayOut is WayOut.Unknown || wayOut is WayOut.By && wayOut.network.kind == null

    override fun toString(): String = "NetworkLook([redacted])"
}

sealed interface WayOut {
    /** Android does not say which one it is, or what it is. The rest of the look can still be good. */
    data object Unknown : WayOut

    data object None : WayOut

    /** Equal while the network and what matters of it are the same: this is the path of a reading. */
    class By(val network: SeenNetwork) : WayOut {
        override fun equals(other: Any?): Boolean = other is By && other.network == network
        override fun hashCode(): Int = network.hashCode()
        override fun toString(): String = "By([redacted])"
    }
}

/**
 * Signal, bandwidth and whether it is validated are not here: a change in them ends nothing.
 *
 * @param kind null: it does not say what it is.
 * @param link null: it cannot be read.
 */
class SeenNetwork(val handle: Long, val kind: RouteKind?, val hasInternet: Boolean, val link: SeenLink?) {
    override fun equals(other: Any?): Boolean = other is SeenNetwork && other.handle == handle && other.kind == kind &&
        other.hasInternet == hasInternet && other.link == link

    override fun hashCode(): Int = listOf(handle, kind, hasInternet, link).hashCode()
    override fun toString(): String = "SeenNetwork([redacted])"
}

/** Android gives the lists in any order, so the order does not count. */
class SeenLink(
    val interfaceName: String?,
    val addresses: List<Prefix>,
    val routes: List<Route>,
    val dns: List<InetAddress>,
    val domains: String?,
    val privateDns: Boolean,
    val privateDnsName: String?,
) {
    private val compared: List<Any?>
        get() = listOf(interfaceName, addresses.toSet(), routes.toSet(), dns.toSet(), domains, privateDns, privateDnsName)

    override fun equals(other: Any?): Boolean = other is SeenLink && other.compared == compared
    override fun hashCode(): Int = compared.hashCode()
    override fun toString(): String = "SeenLink([redacted])"
}

/** @param length bits. */
data class Prefix(val address: InetAddress, val length: Int) {
    override fun toString(): String = "Prefix([redacted])"
}

/** What a route does with what it covers: [Leaves] takes it out of its network, [Blocks] lets nothing through. */
enum class RouteEnd { Goes, Leaves, Blocks }

data class Route(val to: Prefix, val gateway: InetAddress?, val interfaceName: String?, val end: RouteEnd) {
    override fun toString(): String = "Route([redacted])"
}

fun interface NetworkEyes {
    /** Never throws. Not for the main thread. */
    fun look(): NetworkLook
}
