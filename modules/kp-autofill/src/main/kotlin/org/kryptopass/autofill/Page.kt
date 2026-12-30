package org.kryptopass.autofill

import java.net.IDN

/** How close a saved address is to who asks. */
enum class Closeness {
    /** Another host of the same owner, or one that cannot be told for sure: the person has to see the saved address. */
    Related,
    /** The same scheme, host and port. */
    Exact,
}

/**
 * The page that asks for a login. The rule is the one of `kp-sites`, in ../kryptopass-core: a mistake here hands a
 * password to somebody else, so it is small and has no options.
 *
 * @param secure null if the browser does not say how it was loaded.
 */
class Page private constructor(val host: String, private val secure: Boolean?, private val port: Int?) {
    private val local = isThisMachine(host)

    /** How it is written for the person. */
    val address: String get() = if (port == null || port == usual(secure != false)) host else "$host:$port"

    /** Null if [saved] is of another site. */
    fun compare(saved: String): Closeness? {
        val place = Place.read(saved) ?: return null
        if (place.secure && secure == false && (place.withScheme || !local)) return null
        if (place.host != host) return if (sameOwner(place.host, host)) Closeness.Related else null
        if (secure == null) return Closeness.Related
        val here = port ?: usual(secure)
        val usualHere = here == usual(secure)
        val exact = if (place.withScheme) place.secure == secure && place.port == here || !place.secure && secure && place.usualPort && usualHere
        else place.port == here || local && place.usualPort && usualHere
        return if (exact) Closeness.Exact else Closeness.Related
    }

    /** To go through an Intent. */
    fun pack(): String = listOf(host, secure?.toString().orEmpty(), port?.toString().orEmpty()).joinToString(" ")

    override fun toString() = "Page(<redacted>)"

    companion object {
        /** @param scheme null if it is not known. @return null if it cannot receive a login: over http, only this same phone can. */
        fun of(host: String, scheme: String?, port: Int? = null): Page? {
            val secure = when (scheme?.lowercase()) { null, "" -> null; "https" -> true; "http" -> false; else -> return null }
            val name = hostOf(host) ?: return null
            return if (secure == false && !isThisMachine(name)) null else Page(name, secure, port)
        }

        /** What an address bar shows. It hides the scheme when it wants, and while it is being written it is no address. */
        fun shown(text: String): Page? {
            val place = Place.read(text) ?: return null
            if ('.' !in place.host && ':' !in place.host && !isThisMachine(place.host)) return null
            return of(place.host, if (place.withScheme) if (place.secure) "https" else "http" else null, place.port.takeIf { !place.usualPort })
        }

        fun unpack(text: String): Page? {
            val parts = text.split(' ')
            if (parts.size != 3) return null
            return of(parts[0], when (parts[1]) { "true" -> "https"; "false" -> "http"; else -> null }, parts[2].toIntOrNull())
        }

        /** The host of a saved address, with its port if it is not the usual one, to show it. */
        fun savedAddress(saved: String): String? = Place.read(saved)?.let { if (it.usualPort) it.host else "${it.host}:${it.port}" }
    }
}

/** An address as somebody wrote it down. Without a scheme it is https. */
private class Place(val withScheme: Boolean, val secure: Boolean, val host: String, val port: Int) {
    val usualPort get() = port == usual(secure)

    companion object {
        private val ADDRESS = Regex("^(?:([a-zA-Z][a-zA-Z0-9+.-]*)://)?([^/?#]+)(?:[/?#].*)?$")
        private val AUTHORITY = Regex("^(\\[[0-9a-fA-F:.]+]|[^:\\[\\]]+)(?::(\\d{1,5}))?$")

        /** Whatever a browser could read in another way, such as a backslash or a user before the host, is no address. */
        fun read(saved: String): Place? {
            val (scheme, authority) = (ADDRESS.find(saved.trim()) ?: return null).destructured
            val secure = when (scheme.lowercase()) { "", "https" -> true; "http" -> false; else -> return null }
            val (host, port) = (AUTHORITY.find(authority) ?: return null).destructured
            val number = if (port.isEmpty()) usual(secure) else port.toInt().takeIf { it in 1..65535 } ?: return null
            return Place(scheme.isNotEmpty(), secure, hostOf(host) ?: return null, number)
        }
    }
}

private fun usual(secure: Boolean) = if (secure) 443 else 80

/** Always written the same way, or null if it is not one that every browser reads alike. */
private fun hostOf(text: String): String? {
    val name = text.lowercase().removeSuffix(".")
    if (name.startsWith('[')) return name.takeIf(IPV6::matches)
    // java.net.IDN turns these into others, and a browser does not: they would be the domain of somebody else.
    if (name.any { it in "ßς\u200c\u200d" }) return null
    val ascii = if (name.all { it.code < 128 }) name else try { IDN.toASCII(name, IDN.USE_STD3_ASCII_RULES).lowercase() } catch (_: IllegalArgumentException) { return null }
    val labels = ascii.split('.')
    if (ascii.length > 253 || labels.any { !LABEL.matches(it) }) return null
    // A browser reads a name that ends in a number as an IPv4 address, in any of its ways of writing it.
    if (labels.last().first().isDigit()) return ascii.takeIf { labels.size == 4 && labels.all { it.length <= 3 && it.all(Char::isDigit) && it.toInt() < 256 && (it == "0" || !it.startsWith('0')) } }
    return ascii
}

private val LABEL = Regex("[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?")
private val IPV6 = Regex("\\[[0-9a-f:]+(\\.\\d+){0,3}]")

/** Where http never leaves the phone. */
private fun isThisMachine(host: String) = host == "localhost" || host.endsWith(".localhost") || host == "[::1]" || host.startsWith("127.") && host.all { it.isDigit() || it == '.' }

/** Domains of one owner that share its accounts and send the person from one to another to sign in. The same as in `kp-sites`. */
private val OWNERS = listOf(setOf("microsoftonline.com", "live.com", "microsoft.com", "office.com"))

private fun sameOwner(one: String, other: String): Boolean {
    val first = PublicSuffixes.registrable(one) ?: return false
    val second = PublicSuffixes.registrable(other) ?: return false
    return first == second || OWNERS.any { first in it && second in it }
}
