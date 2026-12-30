package org.kryptopass.connection

import kotlinx.coroutines.flow.Flow
import org.kryptopass.net.NetworkRules

/** What the connection obeys. */
interface ConnectionChoices {
    /**
     * What holds at this moment, read from where it is kept and never from a copy that arrives later. Null: it is not known, so
     * nothing is allowed. It does not block and does not throw.
     */
    fun current(): Choices?

    /** That [current] may be another one: ask again. Several changes can come as one, so they are not counted. */
    val changes: Flow<Unit>
}

/**
 * @param server an origin already checked. Null: there is none that can be used.
 * @param background whether the linked devices can come in with the app closed.
 */
data class Choices(val rules: NetworkRules, val server: String?, val background: Boolean)

/** What the service that keeps this phone reachable does with what is chosen. */
internal enum class ServiceTurn { Wait, Stay, Stop }

internal fun serviceTurn(choices: Choices?): ServiceTurn = when {
    choices == null -> ServiceTurn.Wait
    choices.background -> ServiceTurn.Stay
    else -> ServiceTurn.Stop
}
