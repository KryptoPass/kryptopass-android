package org.kryptopass.connection

import java.net.URI
import org.kryptopass.transport.InternetTransportConfig

/** The server that puts two devices in touch over the Internet. It is not trusted: it only passes on the messages. */
object SignallingServer {
    const val DEFAULT = "wss://signal.kryptopass.org"

    /**
     * @param written by the person: `example.org`, `https://example.org` or `wss://example.org`. Blank is [DEFAULT].
     * @param debug allows one without TLS in this same phone.
     * @return its origin, or null if it is not one or it is not encrypted.
     */
    fun origin(written: String, debug: Boolean = false): String? {
        val text = written.trim().trimEnd('/')
        if (text.isEmpty()) return DEFAULT
        if (text.endsWith(':')) return null
        val withScheme = when {
            "://" !in text -> "wss://$text"
            text.startsWith("https://", ignoreCase = true) -> "wss://" + text.substring(8)
            text.startsWith("http://", ignoreCase = true) -> "ws://" + text.substring(7)
            else -> text
        }
        val uri = runCatching { URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val host = uri.host?.lowercase() ?: return null
        val origin = "$scheme://$host" + if (uri.port >= 0) ":${uri.port}" else ""
        if (uri.userInfo != null || !uri.path.isNullOrEmpty() || uri.query != null || uri.fragment != null) return null
        val loopback = debug && scheme == "ws" && host in LOOPBACK
        if (scheme != "wss" && !loopback) return null
        return origin.takeIf { InternetTransportConfig.isValidRelayOrigin(it, loopback) }
    }

    private val LOOPBACK = setOf("localhost", "127.0.0.1", "[::1]")
}
