package org.kryptopass.transport

import org.kryptopass.net.LanAddress

/**
 * Which of the addresses of one device to try first: home and office subnets (192.168.x.x, 10.x.x.x) before container bridges
 * (172.16.x.x - 172.31.x.x), link-local and loopback. -1 for an address that is not of a local network.
 */
internal fun lanPriority(host: String): Int {
    if (!LanAddress.isAllowed(host)) return -1
    if (host.startsWith("192.168.")) return 100
    if (host.startsWith("10.")) return 80
    if (':' in host && !host.startsWith("::1")) return 60
    val octets = host.split('.')
    if (octets.size == 4 && octets[0] == "172") return 40
    if (host.startsWith("169.254.")) return 20
    return 10
}
