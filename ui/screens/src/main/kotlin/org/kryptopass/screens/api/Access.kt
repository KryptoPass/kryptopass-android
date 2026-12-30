package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

/** Whether the vault can be seen. When and why it closes is decided by the implementation. */
interface Access {
    /** [Loading] until it is known whether there is a vault: start with it unless the answer is there at once, and leave it
     * as soon as it is. The screens hide a short one and make nobody wait for the drawing. */
    enum class State {
        Loading, Missing, Closed, Open,

        /** There are keys in the phone and they cannot be read. It is not [Missing]: creating another vault would cover them. */
        Damaged,

        /** There is a vault, and no key of this phone opens it. */
        KeyMissing,

        /** The key is here and its vault is not. */
        VaultMissing,

        /** There is a vault and what it says makes no sense. */
        VaultDamaged,

        /** Another version of the app made it, older or newer. */
        VaultOtherVersion,

        /** The phone could not read it now. Nothing is known about how it is. */
        VaultUnreadable,
    }

    /** On anything but [State.Open] the screens stop composing the vault at once. */
    val state: StateFlow<State>

    /** @param password the implementation clears it. A wrong one is [Outcome.Failed]. */
    suspend fun open(password: CharArray): Outcome<Unit>

    /** With the finger, if it is on in the settings. Never with the PIN of the phone. */
    suspend fun openWithFinger(): Outcome<Unit>
    fun close()

    /** With [State.KeyMissing]: there are other keys here, and none opens this vault. It is asked once, when the page appears. */
    val otherKeys: Boolean get() = false

    /** Keeps the vault that cannot be used under another name, and begins an empty one with the keys that are here. Without
     * keys, [State.Missing]. Only with [State.KeyMissing], [State.VaultDamaged] and [State.VaultOtherVersion]. */
    suspend fun setAside(): Outcome<Unit> = notYet

    /** With [State.VaultMissing]: an empty vault with the key that is here. */
    suspend fun startEmpty(): Outcome<Unit> = notYet

    /** Looks again at what there is after any state in which the vault cannot be opened. If nothing changed it is
     * [Outcome.Failed], or the person would not know that it was tried. */
    suspend fun retry(): Outcome<Unit> = done

    /** Creates the key of the person and an empty vault, and leaves it open. The implementation clears [password]. */
    suspend fun create(name: String, email: String, password: CharArray): Outcome<Unit>

    /** Lets the person choose the file with their private key. It is not kept until [begin]. With [State.KeyMissing], a key
     * that does not open the vault fails here and in [receiveKey], before its password is asked for. */
    suspend fun chooseKey(): Outcome<Owner>

    /** Waits for the key that [from] sends after linking. It is not kept until [begin]. */
    suspend fun receiveKey(from: DeviceId): Outcome<Owner>

    /** Keeps the key chosen or received, and leaves the vault open. The implementation clears [password]. */
    suspend fun begin(password: CharArray): Outcome<Unit>

    /** The same for a key without a password, which then only the finger opens. */
    suspend fun beginWithFinger(): Outcome<Unit> = Outcome.Failed()

    /** The person left the page: the key that [chooseKey] or [receiveKey] brought and nobody kept is wiped from memory.
     * It never touches a key that is kept, nor the file it came from. Nothing happens if there is none. */
    fun dropNewKey() {}
}

private val notYet = Outcome.Failed()

/** Whose key it is, before accepting it. @param locked it has a password. If not, it is kept with a new one or with the finger. */
data class Owner(val name: String, val email: String, val locked: Boolean = true)
