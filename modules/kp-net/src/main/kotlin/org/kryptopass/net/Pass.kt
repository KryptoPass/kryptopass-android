package org.kryptopass.net

import java.net.InetAddress
import org.kryptopass.core.ffi.BlockReason

/** The permission to open a connection, and by which network. Whoever has none opens nothing. */
sealed interface Pass {
    val edition: Long
}

/** @param vpnAddresses with a VPN, the only ones that a local candidate can use; null without one. */
class InternetPass(override val edition: Long, val network: SeenNetwork, val vpnAddresses: Set<InetAddress>?) : Pass {
    override fun toString(): String = "InternetPass([redacted])"
}

/**
 * @param network the Wi-Fi or Ethernet.
 * @param socketsBy the handle to open sockets with: [network], or the VPN that leaves the LAN out.
 * @param end what it is for, and nothing else.
 */
class LanPass(override val edition: Long, val network: SeenNetwork, val socketsBy: Long, val end: LanEnd) : Pass {
    override fun toString(): String = "LanPass([redacted])"
}

sealed interface LanEnd {
    class To(val address: InetAddress) : LanEnd

    /** @param at the address of [LanPass.network] to listen on. */
    class ListenAt(val at: InetAddress) : LanEnd
}

/** Whether a socket opened with this pass can connect to [address]. One to listen connects to none. */
fun LanPass.reaches(address: InetAddress): Boolean = (end as? LanEnd.To)?.address == address

sealed interface PassAnswer<out P : Pass> {
    class Given<P : Pass>(val pass: P) : PassAnswer<P>
    data class Refused(val why: Refusal) : PassAnswer<Nothing>
}

sealed interface Refusal {
    data class Rule(val reason: BlockReason) : Refusal

    /** The settings are not known. */
    data object NotKnown : Refusal

    /** LAN only, if the person answers that an unknown way out closes it. */
    data object WayOutUnknown : Refusal

    /** Android 17 asks the person for it. */
    data object NoPermission : Refusal

    /** The address is not of a local network. */
    data object NotLan : Refusal

    /** The list of networks does not say what they are. */
    data object Unclear : Refusal

    /** No Wi-Fi or Ethernet to use. */
    data object NoNetwork : Refusal
    data object NotReachable : Refusal
    data object SeveralServe : Refusal
    data object SeveralOfAKind : Refusal
}
