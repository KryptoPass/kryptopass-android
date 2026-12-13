package org.kryptopass.android.pairing

/** Literal LAN address allowlist for debug discovery and bootstrap parsing. */
object LanAddress {
    private val ipv4Pattern = Regex(
        "(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}",
    )

    /**
     * Accepts only canonical IPv4 literals in private, shared (100.64/10), link-local, or loopback ranges,
     * and IPv6 literals in ULA or loopback ranges. IPv6 link-local scope handling is
     * intentionally pending; scoped addresses are rejected.
     */
    fun isAllowed(host: String): Boolean {
        if (host.length !in 1..45) return false
        return isAllowedIpv4(host) || isAllowedIpv6(host)
    }

    /**
     * Scores allowed IP addresses so that Wi-Fi / standard home and office LAN subnets (192.168.x.x, 10.x.x.x)
     * are prioritized over container/bridge interfaces (e.g. Docker 172.17.x.x - 172.31.x.x), link-local, or loopback.
     */
    fun priority(host: String): Int {
        if (!isAllowed(host)) return -1
        if (host.startsWith("192.168.")) return 100
        if (host.startsWith("10.")) return 80
        if (isAllowedIpv6(host) && !host.startsWith("::1")) return 60
        val octets = host.split('.')
        if (octets.size == 4 && octets[0] == "172") return 40
        if (host.startsWith("169.254.")) return 20
        return 10
    }


    private fun isAllowedIpv4(host: String): Boolean {
        if (!ipv4Pattern.matches(host)) return false
        val octets = host.split('.')
        if (octets.size != 4) return false
        val a = octets[0].toIntOrNull() ?: return false
        val b = octets[1].toIntOrNull() ?: return false
        val c = octets[2].toIntOrNull() ?: return false
        val d = octets[3].toIntOrNull() ?: return false
        if (listOf(a, b, c, d).any { it !in 0..255 }) return false

        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            // 100.64.0.0/10: mesh VPNs such as Tailscale, as in kp-net.
            (a == 100 && b in 64..127) ||
            a == 127
    }

    private fun isAllowedIpv6(host: String): Boolean {
        val bytes = parseIpv6(host) ?: return false
        val ula = (bytes[0].toInt() and 0xfe) == 0xfc
        val loopback = bytes.take(15).all { it == 0.toByte() } && bytes[15] == 1.toByte()
        return ula || loopback
    }

    /** Parses only hexadecimal IPv6 syntax; it never invokes DNS or platform name resolution. */
    private fun parseIpv6(host: String): ByteArray? {
        if (':' !in host || host.any { it != ':' && !it.isAsciiHexDigit() }) return null

        val compression = host.indexOf("::")
        val groups = if (compression >= 0) {
            if (host.indexOf("::", compression + 2) >= 0) return null
            val left = parseGroups(host.substring(0, compression)) ?: return null
            val right = parseGroups(host.substring(compression + 2)) ?: return null
            val missing = 8 - left.size - right.size
            if (missing < 1) return null
            left + List(missing) { 0 } + right
        } else {
            parseGroups(host) ?: return null
        }
        if (groups.size != 8) return null

        return ByteArray(16).also { bytes ->
            groups.forEachIndexed { index, group ->
                bytes[index * 2] = (group ushr 8).toByte()
                bytes[index * 2 + 1] = group.toByte()
            }
        }
    }

    private fun parseGroups(value: String): List<Int>? {
        if (value.isEmpty()) return emptyList()
        if (value.startsWith(':') || value.endsWith(':')) return null
        val groups = value.split(':')
        if (groups.any { it.length !in 1..4 || it.any { char -> !char.isAsciiHexDigit() } }) {
            return null
        }
        return groups.map { it.toInt(16) }
    }

    private fun Char.isAsciiHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
