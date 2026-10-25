package org.kryptopass.android.pairing

import org.webrtc.PeerConnection
import java.net.URI

/** Safe-to-log/test ICE metadata. It deliberately contains no address, URL or credential. */
internal data class DebugInternetIceMetadata(
    val brokerConfigured: Boolean,
    val brokerAvailable: Boolean,
    val relayOnly: Boolean,
    val turnServerCount: Int,
)

/** Local-only ICE configuration. TURN credentials are kept in memory and never enter a QR or preference. */
internal object DebugInternetTransportConfig {
    const val DEFAULT_STUN_URL = "stun:stun.cloudflare.com:3478"

    private val lock = Any()
    private var turnCredentials: TurnCredentials? = null

    fun isValidRelayOrigin(value: String, allowLocalWsForTests: Boolean = false): Boolean {
        if (value.length !in 6..512 || value.any { it.code <= 0x20 || it.code >= 0x7f }) return false
        return try {
            val uri = URI(value)
            val secure = uri.scheme == "wss"
            val localTest = allowLocalWsForTests && uri.scheme == "ws" &&
                (uri.host.equals("localhost", ignoreCase = true) ||
                    uri.host == "127.0.0.1" || uri.host == "[::1]" || uri.host == "::1")
            val host = uri.host ?: return false
            val unwrappedHost = host.removePrefix("[").removeSuffix("]")
            val authority = uri.rawAuthority ?: return false
            val validDns = DNS_HOST.matches(host) && host == host.lowercase()
            val ipv6 = host.startsWith("[") && host.endsWith("]") &&
                DebugInternetAddress.isIpv6Literal(unwrappedHost)
            val ipv4 = IPv4_HOST.matches(host) && host.split('.').all { it.toIntOrNull() in 0..255 }
            (secure || localTest) && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null &&
                (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.port in -1..65535 &&
                uri.port != 0 && authority.isNotEmpty() && (validDns || ipv6 || ipv4) &&
                (uri.rawAuthority == host || uri.rawAuthority == "$host:${uri.port}")
        } catch (_: Exception) {
            false
        }
    }

    /** Supplies TURN credentials from an explicitly local configuration surface. */
    fun configureTurn(urls: List<String>, username: String, password: String): Boolean = synchronized(lock) {
        if (urls.isEmpty() || urls.size > MAX_TURN_URLS || !isSafeCredential(username) || !isSafeCredential(password)) {
            return@synchronized false
        }
        val checkedUrls = urls.map { it.trim() }
        if (checkedUrls.any { !isTurnUrl(it) }) return@synchronized false
        turnCredentials = TurnCredentials(checkedUrls.toList(), username, password)
        true
    }

    fun clearTurn() = synchronized(lock) {
        turnCredentials = null
    }

    /** A product bundle, when present, overrides the legacy per-process manual test setting. */
    fun iceServers(
        productBundle: DebugInternetIceBundle? = null,
        forceRelayOnly: Boolean = productBundle?.relayOnly == true,
    ): List<PeerConnection.IceServer> {
        val configured: List<TurnCredentialSnapshot> = if (productBundle == null) {
            synchronized(lock) { turnCredentials?.let { listOf(it.toSnapshot()) } ?: emptyList() }
        } else {
            productBundle.servers.map { server ->
                TurnCredentialSnapshot(server.urls, server.username, server.credential)
            }
        }
        if (forceRelayOnly && configured.isEmpty()) {
            throw IllegalStateException("TURN credentials required for relay-only mode")
        }
        return buildList {
            if (!forceRelayOnly) add(PeerConnection.IceServer.builder(DEFAULT_STUN_URL).createIceServer())
            configured.forEach { credentials ->
                credentials.urls.forEach { url ->
                    add(
                        PeerConnection.IceServer.builder(url)
                            .setUsername(credentials.username)
                            .setPassword(credentials.password)
                            .createIceServer(),
                    )
                }
            }
        }
    }

    internal fun manualTurnServerCount(): Int = synchronized(lock) {
        turnCredentials?.urls?.size ?: 0
    }

    private fun isTurnUrl(value: String): Boolean {
        if (value.length !in 8..MAX_TURN_URL_CHARS || value.any { it.code <= 0x20 || it.code >= 0x7f }) return false
        val match = TURN_URL.matchEntire(value) ?: return false
        val authority = match.groupValues[2]
        val host: String
        val port: String?
        if (authority.startsWith("[")) {
            val closing = authority.indexOf(']')
            if (closing <= 1) return false
            host = authority.substring(1, closing)
            val suffix = authority.substring(closing + 1)
            if (suffix.isNotEmpty() && !suffix.startsWith(':')) return false
            port = suffix.takeIf { it.isNotEmpty() }?.drop(1)
            if (!DebugInternetAddress.isIpv6Literal(host)) return false
        } else {
            val separator = authority.lastIndexOf(':')
            val possiblePort = authority.substring(separator + 1)
            val hasPort = separator > 0 && possiblePort.matches(Regex("[0-9]+"))
            host = if (hasPort) authority.substring(0, separator) else authority
            port = if (hasPort) possiblePort else null
            val validDns = DNS_HOST.matches(host) && host == host.lowercase()
            val validIpv4 = IPv4_HOST.matches(host) && host.split('.').all { it.toIntOrNull() in 0..255 }
            if (!validDns && !validIpv4) return false
        }
        if (port != null && (port.toIntOrNull() !in 1..65535 || !port.matches(Regex("[1-9][0-9]{0,4}")))) {
            return false
        }
        return true
    }

    private fun isSafeCredential(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_CREDENTIAL_CHARS && value.none { it.isISOControl() }

    private class TurnCredentials(
        val urls: List<String>,
        val username: String,
        val password: String,
    ) {
        fun toSnapshot() = TurnCredentialSnapshot(urls.toList(), username, password)

        override fun toString(): String = "TurnCredentials([redacted])"
    }

    private class TurnCredentialSnapshot(
        val urls: List<String>,
        val username: String,
        val password: String,
    )

    private const val MAX_TURN_URLS = 4
    private const val MAX_TURN_URL_CHARS = 512
    private const val MAX_CREDENTIAL_CHARS = 256
    private val DNS_HOST = Regex("(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)(?:\\.(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?))*")
    private val IPv4_HOST = Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
    private val TURN_URL = Regex("(turn|turns):([^/?#]+)(?:\\?transport=(udp|tcp))?")
}
