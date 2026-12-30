package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

@JvmInline value class DeviceId(val value: String)

/**
 * @param route how it is reached now, in words. Null while there is no connection.
 * @param last when it was last seen.
 * @param key the address of the key it has. Null if it has none, and then it cannot open the vault.
 */
data class Device(
    val id: DeviceId, val name: String, val kind: DeviceKind, val route: String?, val last: Long,
    val syncs: Boolean, val key: String?, val fingerprint: String,
) {
    val connected get() = route != null
}

interface Devices {
    val linked: StateFlow<List<Device>>

    /** How the others see this phone. */
    val ownName: StateFlow<String>

    suspend fun renameSelf(name: String): Outcome<Unit>
    suspend fun rename(id: DeviceId, name: String): Outcome<Unit>
    suspend fun connect(id: DeviceId, on: Boolean): Outcome<Unit>
    suspend fun sync(id: DeviceId, on: Boolean): Outcome<Unit>
    suspend fun sendKey(id: DeviceId): Outcome<Unit>
    suspend fun unlink(id: DeviceId): Outcome<Unit>
    suspend fun unlinkAll(): Outcome<Unit>
}

/** One link at a time, from the code to the device. */
interface Linking {
    sealed interface State {
        data object Idle : State

        /** @param code what the other phone reads. */
        data class Showing(val code: String) : State
        data class Joining(val kind: DeviceKind) : State

        /** Both devices show [symbols], and only the person can tell whether they are the same. */
        data class Comparing(val kind: DeviceKind, val symbols: List<Symbol>) : State
        /** The person said that the symbols are not the same. */
        data class Refused(val kind: DeviceKind) : State

        /** The connection fell or nobody answered, at any point after [read] or [show].
         * @param kind null if it was not known yet. @param reason what the person reads. */
        data class Failed(val kind: DeviceKind?, val reason: String) : State
        data class Linked(val device: DeviceId, val kind: DeviceKind) : State
    }

    data class Symbol(val drawing: String, val name: String)

    val state: StateFlow<State>

    /** What the camera read or the person wrote. Fails if it is not a code of KryptoPass. */
    suspend fun read(code: String): Outcome<Unit>

    /** Offers a code of this phone until [cancel]. */
    suspend fun show(): Outcome<Unit>
    suspend fun answer(same: Boolean): Outcome<Unit>

    /** Back to [State.Idle], whatever it was doing. After [State.Linked] the device stays linked. */
    fun cancel()
}
