package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

interface Sync {
    enum class Phase { Idle, Working, Done, Failed }

    /**
     * @param last when it was last up to date.
     * @param problem why it ended in [Phase.Failed], in words. Only a round that had started can fail: with nobody
     * around it is [Phase.Idle].
     */
    data class State(val phase: Phase = Phase.Idle, val last: Long? = null, val problem: String? = null)

    val state: StateFlow<State>

    /** Only what the person has to decide: what does not clash is joined by itself and never gets here. */
    val pending: StateFlow<List<Pending>>

    /** Fails if there is nobody to do it with. It returns once [state] is [Phase.Working], and [state] tells the rest. */
    suspend fun run(): Outcome<Unit>
}
