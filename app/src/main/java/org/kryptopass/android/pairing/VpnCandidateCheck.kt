package org.kryptopass.android.pairing

import java.net.InetAddress
import java.util.Locale

/**
 * Checks a local ICE candidate against the VPN interface. With a VPN active, WebRTC is told to
 * ignore every other adapter; this is the proof that it did: a host candidate must carry a VPN
 * address, and a server-reflexive one must have been gathered from one.
 */
internal object VpnCandidateCheck {
    enum class Verdict {
        /** No VPN in force, or the candidate was gathered on the VPN interface. */
        OK,
        /** The candidate cannot be tied to an interface; drop it alone. */
        UNVERIFIABLE,
        /** Gathered on another interface: the whole offer must be refused. */
        OFF_VPN_INTERFACE,
    }

    fun classify(line: String, vpnAddresses: Set<InetAddress>?): Verdict {
        if (vpnAddresses == null) return Verdict.OK
        val fields = line.removePrefix("a=candidate:").split(Regex("[ \\t]+"))
        if (fields.size < 8) return Verdict.UNVERIFIABLE
        return when (fields[7].lowercase(Locale.ROOT)) {
            "host" -> against(fields[4], vpnAddresses)
            "srflx", "prflx" -> against(relatedAddress(fields), vpnAddresses)
            // A relay candidate's socket is the TURN allocation; its base is checked through
            // the host candidates gathered on the same interfaces.
            "relay" -> Verdict.OK
            else -> Verdict.UNVERIFIABLE
        }
    }

    private fun relatedAddress(fields: List<String>): String? {
        var index = 8
        while (index + 1 < fields.size) {
            if (fields[index].equals("raddr", ignoreCase = true)) return fields[index + 1]
            index += 2
        }
        return null
    }

    private fun against(address: String?, vpnAddresses: Set<InetAddress>): Verdict {
        // Names (mDNS) and hidden addresses cannot be tied to an interface. Only IP literals are
        // parsed, so this never resolves DNS.
        if (address == null || address == "0.0.0.0" || address == "::") return Verdict.UNVERIFIABLE
        if (!address.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == '.' || it == ':' }) {
            return Verdict.UNVERIFIABLE
        }
        val parsed = runCatching { InetAddress.getByName(address) }.getOrNull() ?: return Verdict.UNVERIFIABLE
        return if (vpnAddresses.any { it.address.contentEquals(parsed.address) }) Verdict.OK
        else Verdict.OFF_VPN_INTERFACE
    }
}
