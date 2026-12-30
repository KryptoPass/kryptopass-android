package org.kryptopass.net

import org.kryptopass.core.ffi.BlockReason
import org.kryptopass.core.ffi.NetworkFacts
import org.kryptopass.core.ffi.NetworkSettings
import org.kryptopass.core.ffi.RouteDecision
import org.kryptopass.core.ffi.RouteKind
import org.kryptopass.core.ffi.decideRoutes

/** What the local network and the Internet may be used for now. */
data class RouteVerdict(val lan: LanVerdict, val internet: InternetVerdict)

sealed interface LanVerdict {
    data object Allowed : LanVerdict
    data class Blocked(val reason: BlockReason) : LanVerdict
}

sealed interface InternetVerdict {
    /** Only through this kind of network. */
    data class Allowed(val route: RouteKind) : InternetVerdict
    data class Blocked(val reason: BlockReason) : InternetVerdict
}

/** The rule of the core (`kp-net`) applied to what is known of the network. */
fun decide(settings: NetworkSettings, facts: NetworkFacts): RouteVerdict = closed(decideRoutes(settings, facts))

/** Facts when Android does not say: they count as a VPN that cannot be checked. */
val UNREADABLE_FACTS: NetworkFacts
    // A new one each time: the generated type can be changed by whoever holds it.
    get() = NetworkFacts(
        route = RouteKind.OTHER,
        hasInternet = true,
        vpn = true,
        sameKindNetworks = 0u,
        unknownNetworkPresent = true,
        inventoryKnown = false,
        addressesKnown = false,
    )

/** The answer of the bridge has fields that can all be empty or all be set: whatever is not clear is blocked. */
internal fun closed(decision: RouteDecision): RouteVerdict {
    val route = decision.internetRoute
    val blocked = decision.internetBlocked
    return RouteVerdict(
        lan = decision.lanBlocked?.let(LanVerdict::Blocked) ?: LanVerdict.Allowed,
        internet = when {
            route != null && route != RouteKind.OTHER && blocked == null -> InternetVerdict.Allowed(route)
            route == null && blocked != null -> InternetVerdict.Blocked(blocked)
            else -> InternetVerdict.Blocked(BlockReason.AMBIGUOUS_ROUTE)
        },
    )
}
