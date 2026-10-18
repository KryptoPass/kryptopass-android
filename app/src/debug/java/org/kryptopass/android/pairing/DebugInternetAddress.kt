package org.kryptopass.android.pairing

/** Strict literal address checks for Internet ICE candidates. This parser never resolves DNS. */
internal object DebugInternetAddress {
    private val ipv4Pattern = Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")

    /** Private IPv4 and IPv6 are admitted only when the caller identifies host/related metadata. */
    fun isAllowed(
        value: String,
        allowPrivateIpv4: Boolean = false,
        allowPrivateIpv6: Boolean = false,
    ): Boolean {
        if (value.length !in 1..45 || value.any { it == '%' || it == '[' || it == ']' }) return false
        if (ipv4Pattern.matches(value)) return isAllowedIpv4(value, allowPrivateIpv4)
        return isAllowedIpv6(value, allowPrivateIpv6)
    }

    fun isIpv6Literal(value: String): Boolean = parseIpv6(value) != null

    private fun isAllowedIpv4(value: String, allowPrivate: Boolean): Boolean {
        val octets = value.split('.').map { it.toIntOrNull() ?: return false }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        val c = octets[2]
        val private = a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        if (private) return allowPrivate
        if (a == 0 || a == 127 || a >= 224 || (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) || (a == 192 && b == 0) ||
            (a == 192 && b == 2) || (a == 192 && b == 88 && c == 99) ||
            (a == 198 && b in 18..19) || (a == 198 && b == 51 && c == 100) ||
            (a == 203 && b == 0 && c == 113) || (a == 192 && b == 175 && c == 48)
        ) return false
        return true
    }

    private fun isAllowedIpv6(value: String, allowPrivate: Boolean): Boolean {
        val groups = parseIpv6(value) ?: return false
        val first = groups[0]
        // Unique-local addresses are accepted only for a LAN-reachable host candidate or
        // redacted related-address metadata when the caller explicitly opts in.
        if (first in 0xfc00..0xfdff) return allowPrivate
        // Global unicast allocations are in 2000::/3. This excludes unspecified, loopback,
        // link-local, unique-local, multicast, IPv4-mapped, and other special-use space.
        if (first !in 0x2000..0x3fff) return false
        val second = groups[1]
        if ((first == 0x2001 && second <= 0x01ff) ||
            (first == 0x2001 && second == 0x0db8) ||
            first == 0x2002 ||
            (first == 0x3fff && second ushr 4 == 0)
        ) return false
        return true
    }

    private fun parseIpv6(value: String): List<Int>? {
        if (':' !in value || value.length > 39 || value.any { it != ':' && !it.isAsciiHexDigit() }) return null
        val compression = value.indexOf("::")
        val groups = if (compression >= 0) {
            if (value.indexOf("::", compression + 2) >= 0) return null
            val left = parseGroups(value.substring(0, compression)) ?: return null
            val right = parseGroups(value.substring(compression + 2)) ?: return null
            val missing = 8 - left.size - right.size
            if (missing < 1) return null
            left + List(missing) { 0 } + right
        } else {
            parseGroups(value) ?: return null
        }
        return groups.takeIf { it.size == 8 }
    }

    private fun parseGroups(value: String): List<Int>? {
        if (value.isEmpty()) return emptyList()
        if (value.startsWith(':') || value.endsWith(':')) return null
        val parts = value.split(':')
        if (parts.any { part -> part.length !in 1..4 || part.any { !it.isAsciiHexDigit() } }) return null
        return parts.map { it.toIntOrNull(16) ?: return null }
    }

    private fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
