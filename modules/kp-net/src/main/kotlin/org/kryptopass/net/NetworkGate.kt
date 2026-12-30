package org.kryptopass.net

import org.kryptopass.core.ffi.NetworkFacts

/**
 * One look at the system.
 *
 * @param path equal to the last one while the way out is the same.
 * @param way what a socket needs from this same look: the network and its addresses.
 */
class NetworkReading<out W>(val facts: NetworkFacts, val path: Any?, val way: W?) {
    override fun toString(): String = "NetworkReading([redacted])"
}

/**
 * What is allowed now.
 *
 * @param rules null: what the person chose is not known.
 * @param verdict null: not known, so nothing is allowed.
 * @param edition goes up with every change. Zero before the first look.
 * @param way of the same look that gave [verdict]. Null without one.
 */
class NetworkState<out W>(val rules: NetworkRules?, val verdict: RouteVerdict?, val edition: Long, val way: W?) {
    val lanAllowed: Boolean get() = verdict?.lan == LanVerdict.Allowed
    val internetAllowed: Boolean get() = verdict?.internet is InternetVerdict.Allowed

    /** For the log: what the rule said, without addresses. */
    fun describeRule(): String {
        val said = verdict ?: return if (edition == 0L) "rule=not_read" else "rule=no_choices"
        val lan = when (val it = said.lan) {
            LanVerdict.Allowed -> "allowed"
            is LanVerdict.Blocked -> it.reason.name
        }
        val internet = when (val it = said.internet) {
            is InternetVerdict.Allowed -> "allowed:${it.route.name}"
            is InternetVerdict.Blocked -> it.reason.name
        }
        return "rule_lan=$lan rule_internet=$internet"
    }

    override fun toString(): String = "NetworkState(edition=$edition, ${describeRule()})"
}

/**
 * The one that says what is allowed now, and since when. Every question reads what the person chose and the network again: a
 * notice that is lost or late never leaves something allowed.
 *
 * @param rules what holds at this moment; null if it is not known. It does not block and does not throw.
 * @param read one look at the system. It does not throw.
 */
class NetworkGate<W>(private val rules: () -> NetworkRules?, private val read: () -> NetworkReading<W>) {
    private var edition = 0L
    private var seen: Seen? = null

    private data class Seen(val rules: NetworkRules?, val facts: NetworkFacts, val path: Any?)

    /** Reads both again. The edition goes up if the rules, the facts or the path changed. */
    @Synchronized
    fun now(): NetworkState<W> {
        val chosen = rules()
        val look = read()
        val key = Seen(chosen, look.facts, look.path)
        if (key != seen) {
            seen = key
            edition++
        }
        val verdict = chosen?.let { decide(it.settings, look.facts) }
        return NetworkState(chosen, verdict, edition, look.way.takeIf { verdict != null })
    }

    /** Whether what was allowed in [edition] still is. */
    fun holds(edition: Long): Boolean = now().let { it.edition == edition && it.verdict != null }
}
