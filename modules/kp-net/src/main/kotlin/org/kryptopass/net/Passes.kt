package org.kryptopass.net

import java.net.InetAddress
import org.kryptopass.core.ffi.RouteKind

/** Whether Android lets the app use the local network. */
fun interface LanPermission {
    fun granted(): Boolean
}

/**
 * Gives the passes. It keeps nothing and does not wait: the order is the one of [NetworkGate]. A pass is not renewed: another
 * one is asked for.
 */
class Passes(private val gate: NetworkGate<NetworkLook>, private val permission: LanPermission) {
    fun internet(): PassAnswer<InternetPass> {
        val state = gate.now()
        val internet = state.verdict?.internet ?: return PassAnswer.Refused(Refusal.NotKnown)
        if (internet is InternetVerdict.Blocked) return PassAnswer.Refused(Refusal.Rule(internet.reason))
        val network = (state.way?.wayOut as? WayOut.By)?.network ?: return PassAnswer.Refused(Refusal.NoNetwork)
        val vpnAddresses = if (network.kind == RouteKind.VPN) {
            network.link?.addresses?.map { it.address }?.toSet()?.ifEmpty { null }
                ?: return PassAnswer.Refused(Refusal.Unclear)
        } else {
            null
        }
        return PassAnswer.Given(InternetPass(state.edition, network, vpnAddresses))
    }

    /** @param to a literal address; null to listen. It never resolves a name. */
    fun lan(to: String?): PassAnswer<LanPass> {
        val address = to?.let {
            if (!LanAddress.isAllowed(it)) return PassAnswer.Refused(Refusal.NotLan)
            InetAddress.getByName(it)
        }
        val state = gate.now()
        val lan = state.verdict?.lan ?: return PassAnswer.Refused(Refusal.NotKnown)
        if (lan is LanVerdict.Blocked) return PassAnswer.Refused(Refusal.Rule(lan.reason))
        if (!permission.granted()) return PassAnswer.Refused(Refusal.NoPermission)
        return when (val lane = laneNow(state, address)) {
            null -> PassAnswer.Refused(Refusal.NotKnown)
            is Lane.No -> PassAnswer.Refused(lane.why)
            is Lane.By -> PassAnswer.Given(LanPass(state.edition, lane.network, lane.socketsBy, lane.end))
        }
    }

    /** Looks again: the edition and, for the LAN, the whole question, so it ends if the Wi-Fi changes under the VPN. */
    fun holds(pass: Pass): Boolean {
        val state = gate.now()
        if (state.edition != pass.edition) return false
        return when (pass) {
            is InternetPass -> state.internetAllowed
            is LanPass -> state.lanAllowed && permission.granted() && sameLane(pass, state)
        }
    }

    private fun sameLane(pass: LanPass, state: NetworkState<NetworkLook>): Boolean {
        val end = pass.end
        val lane = laneNow(state, (end as? LanEnd.To)?.address) as? Lane.By ?: return false
        val listensThere = end !is LanEnd.ListenAt || (lane.end as? LanEnd.ListenAt)?.at == end.at
        return lane.network.handle == pass.network.handle && lane.socketsBy == pass.socketsBy && listensThere
    }

    private fun laneNow(state: NetworkState<NetworkLook>, to: InetAddress?): Lane? {
        val look = state.way ?: return null
        val rules = state.rules ?: return null
        return laneOf(look, rules.lanInterface, to)
    }
}
