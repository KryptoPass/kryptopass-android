package org.kryptopass.android.pairing

import java.util.Locale

/** Pure, address-safe local SDP candidate filtering, also usable from JVM tests. */
internal object DebugInternetSdpPrivacy {
    private const val MAX_SDP_CHARS = 256 * 1024
    private const val MAX_CANDIDATE_CHARS = 1_024
    private const val MAX_UINT32 = 0xffff_ffffL
    private val FOUNDATION = Regex("[A-Za-z0-9+/_-]{1,32}")
    private val UFRAG = Regex("[A-Za-z0-9+/_-]{4,256}")

    /**
     * Sanitizes candidate lines in an already bounded SDP. Relay-only drops every direct
     * candidate and replaces relay related-address metadata with unspecified values.
     * Returns null if no safe candidate remains; callers must fail instead of fallback.
     */
    fun sanitize(
        sdp: String,
        relayOnly: Boolean,
        candidateValidator: (String) -> Boolean = ::isSafeInternetCandidate,
    ): String? {
        if (sdp.isEmpty() || sdp.length > MAX_SDP_CHARS || !sdp.endsWith("\r\n")) return null
        if (sdp.any { char -> char.code !in 0x20..0x7e && char != '\r' && char != '\n' }) return null
        for (index in sdp.indices) {
            when (sdp[index]) {
                '\r' -> if (index + 1 >= sdp.length || sdp[index + 1] != '\n') return null
                '\n' -> if (index == 0 || sdp[index - 1] != '\r') return null
            }
        }
        val inputLines = sdp.substring(0, sdp.length - 2).split("\r\n")
        val output = ArrayList<String>(inputLines.size)
        var candidates = 0
        for (line in inputLines) {
            when {
                line.startsWith("a=candidate:") -> {
                    val safe = sanitizeCandidateLine(line, relayOnly, candidateValidator) ?: continue
                    output += safe
                    candidates++
                }
                line.startsWith("a=candidate") -> Unit
                else -> output += line
            }
        }
        if (candidates == 0) return null
        return output.joinToString("\r\n", postfix = "\r\n")
    }

    fun sanitizeCandidateLine(
        line: String,
        relayOnly: Boolean,
        candidateValidator: (String) -> Boolean = ::isSafeInternetCandidate,
    ): String? {
        if (!line.startsWith("a=candidate:") || line.length > MAX_CANDIDATE_CHARS || !candidateValidator(line)) return null
        val fields = line.substring("a=candidate:".length).split(Regex("[ \\t]+"))
        if (fields.size < 8) return null
        val type = fields[7].lowercase(Locale.ROOT)
        if (relayOnly && type != "relay") return null
        if (!relayOnly) return line

        val extensions = fields.drop(8)
        if (extensions.size % 2 != 0) return null
        val result = fields.take(8).toMutableList()
        var relatedSeen = false
        var hasAddress = false
        var hasPort = false
        var index = 0
        while (index < extensions.size) {
            val name = extensions[index].lowercase(Locale.ROOT)
            val value = extensions[index + 1]
            when (name) {
                "raddr" -> { relatedSeen = true; hasAddress = true }
                "rport" -> { relatedSeen = true; hasPort = true }
                else -> {
                    result += name
                    result += value
                }
            }
            index += 2
        }
        if (relatedSeen) {
            if (!hasAddress || !hasPort) return null
            result += "raddr"
            result += "0.0.0.0"
            result += "rport"
            result += "0"
        }
        return "a=candidate:" + result.joinToString(" ")
    }

    private fun isSafeInternetCandidate(line: String): Boolean {
        if (!line.startsWith("a=candidate:") || line.length > MAX_CANDIDATE_CHARS) return false
        val fields = line.substring("a=candidate:".length).split(Regex("[ \\t]+"))
        if (fields.size < 8 || !FOUNDATION.matches(fields[0]) || fields[1] != "1") return false
        if (!fields[2].equals("udp", ignoreCase = true)) return false
        val priority = fields[3].toLongOrNull() ?: return false
        if (priority !in 0..MAX_UINT32) return false
        val type = fields[7].lowercase(Locale.ROOT)
        if (type !in setOf("host", "srflx", "prflx", "relay")) return false
        if (!DebugInternetAddress.isAllowed(fields[4], allowPrivateIpv4 = type == "host", allowPrivateIpv6 = type == "host")) return false
        val port = fields[5].toIntOrNull() ?: return false
        if (port !in 1..65535 || !fields[6].equals("typ", ignoreCase = true)) return false
        val extensions = fields.drop(8)
        if (extensions.size % 2 != 0) return false
        val names = HashSet<String>()
        var raddr = false
        var rport = false
        var index = 0
        while (index < extensions.size) {
            val name = extensions[index].lowercase(Locale.ROOT)
            val value = extensions[index + 1]
            if (!names.add(name) || value.isEmpty() || value.length > 256) return false
            when (name) {
                "generation", "network-id", "network-cost" -> {
                    val number = value.toLongOrNull() ?: return false
                    if (number !in 0..MAX_UINT32) return false
                }
                "ufrag" -> if (!UFRAG.matches(value)) return false
                "raddr" -> {
                    if (value.length !in 1..45 || !value.all { it.isLetterOrDigit() || it == '.' || it == ':' }) return false
                    raddr = true
                }
                "rport" -> {
                    if (value.toIntOrNull() !in 0..65535) return false
                    rport = true
                }
                else -> return false
            }
            index += 2
        }
        return raddr == rport && !(type == "host" && raddr)
    }
}
