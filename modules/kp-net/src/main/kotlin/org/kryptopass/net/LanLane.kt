package org.kryptopass.net

import java.net.Inet4Address
import java.net.InetAddress
import org.kryptopass.core.ffi.RouteKind

internal sealed interface Lane {
    class By(val network: SeenNetwork, val socketsBy: Long, val end: LanEnd) : Lane
    class No(val why: Refusal) : Lane
}

/**
 * Which network a destination of the LAN goes by; [to] null to listen.
 *
 * @param chosen the interface that the person keeps the LAN to, or null.
 */
internal fun laneOf(look: NetworkLook, chosen: String?, to: InetAddress?): Lane {
    val all = look.networks
    if (all == null || all.any { it.kind == null || it.kind == RouteKind.OTHER }) return Lane.No(Refusal.Unclear)
    val wayOut = (look.wayOut as? WayOut.By)?.network
    val vpn = wayOut?.takeIf { it.kind == RouteKind.VPN }
    // With the way out unknown only the Wi-Fi or Ethernet of the list can carry the LAN, and the rule only allows that
    // with «LAN with a VPN». Whether it should is a question for the person; to close it, answer WayOutUnknown here.
    val fromAll = look.wayOutUnknown || vpn != null || chosen != null && wayOut?.link?.interfaceName != chosen
    val from = if (fromAll) all.filter { chosen == null || it.link?.interfaceName == chosen } else listOfNotNull(wayOut)
    val physical = from.filter { it.kind == RouteKind.WIFI || it.kind == RouteKind.ETHERNET }
    if (physical.isEmpty()) return Lane.No(Refusal.NoNetwork)
    val serving = if (to == null) physical else physical.filter { it.reachesBesidesByDefault(to) }
    if (serving.isEmpty()) return Lane.No(Refusal.NotReachable)
    val network = serving.singleOrNull() ?: return Lane.No(Refusal.SeveralServe)
    // The mask of WebRTC cannot tell two of the same kind apart.
    if (all.any { it.kind == network.kind && it.handle != network.handle }) return Lane.No(Refusal.SeveralOfAKind)
    if (to == null) {
        val at = network.listeningAddress() ?: return Lane.No(Refusal.NoNetwork)
        return Lane.By(network, network.handle, LanEnd.ListenAt(at))
    }
    // Binding to the Wi-Fi under a VPN that leaves it out is forbidden (EPERM): the sockets go by the VPN.
    val socketsBy = if (vpn != null && vpn.leavesOut(to)) vpn.handle else network.handle
    return Lane.By(network, socketsBy, LanEnd.To(to))
}

/** A default gateway does not prove that a local address is reachable. */
private fun SeenNetwork.reachesBesidesByDefault(to: InetAddress): Boolean =
    link?.routes.orEmpty().any { it.end == RouteEnd.Goes && it.to.length > 0 && it.to.covers(to) }

/** No route of it covers [to], or the most specific ones that do are all exclusions. Not known: it does not. */
private fun SeenNetwork.leavesOut(to: InetAddress): Boolean {
    val covering = link?.routes?.filter { it.to.covers(to) } ?: return false
    val most = covering.maxOfOrNull { it.to.length } ?: return true
    return covering.filter { it.to.length == most }.all { it.end == RouteEnd.Leaves }
}

/** The same family, and the first bits of the prefix equal. */
private fun Prefix.covers(destination: InetAddress): Boolean {
    val network = address.address
    val other = destination.address
    if (network.size != other.size || length > network.size * 8) return false
    return (0 until length).all { bit ->
        val mask = 0x80 ushr (bit % 8)
        network[bit / 8].toInt() and mask == other[bit / 8].toInt() and mask
    }
}

/** The first private IPv4 of the network, in a fixed order. */
private fun SeenNetwork.listeningAddress(): InetAddress? = link?.addresses.orEmpty()
    .map { it.address }
    .filter { it is Inet4Address && it.isSiteLocalAddress }
    .minByOrNull { it.address.joinToString(".") { byte -> "%03d".format(byte.toInt() and 0xff) } }
