package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

/** Whether the vault can be seen. When and why it closes is decided by the implementation. */
interface Access {
    /** [Loading] until it is known whether there is a vault: start with it unless the answer is there at once, and leave it
     * as soon as it is. The screens hide a short one and make nobody wait for the drawing. */
    enum class State { Loading, Missing, Closed, Open }

    /** On anything but [State.Open] the screens stop composing the vault at once. */
    val state: StateFlow<State>

    /** @param password the implementation clears it. A wrong one is [Outcome.Failed]. */
    suspend fun open(password: CharArray): Outcome<Unit>

    /** With the finger or the PIN of the phone. */
    suspend fun openWithFinger(): Outcome<Unit>
    fun close()

    /** Creates the key of the person and an empty vault, and leaves it open. The implementation clears [password]. */
    suspend fun create(name: String, email: String, password: CharArray): Outcome<Unit>

    /** Lets the person choose the file with their private key. It is not kept until [begin]. */
    suspend fun chooseKey(): Outcome<Owner>

    /** Waits for the key that [from] sends after linking. It is not kept until [begin]. */
    suspend fun receiveKey(from: DeviceId): Outcome<Owner>

    /** Keeps the key chosen or received, and leaves the vault open. The implementation clears [password]. */
    suspend fun begin(password: CharArray): Outcome<Unit>
}

/** Whose key it is, before accepting it. */
data class Owner(val name: String, val email: String)
