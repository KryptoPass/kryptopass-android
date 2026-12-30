package org.kryptopass.screens.api

/**
 * Everything the screens ask the app for, and the only thing they know of it.
 *
 * Rules for whoever implements it:
 * - It is called from the main thread and never blocks it: the implementation goes elsewhere to work.
 * - Lists and pages carry no secrets. A secret leaves only through [Vault.reveal], [Vault.code] and [Vault.edit].
 * - What needs the finger or the PIN asks for it by itself, and answers [Outcome.Cancelled] if the person closes it.
 * - A flow has its value from the start, and brings the change after an operation without being asked again.
 */
interface Services {
    val access: Access
    val vault: Vault
    val icons: Icons
    val sync: Sync
    val devices: Devices
    val linking: Linking
    val keys: Keys
    val settings: Settings
    val tools: Tools
}

/** How something that was asked for ended. */
sealed interface Outcome<out T> {
    data class Done<out T>(val value: T) : Outcome<T> {
        override fun toString() = "Done(<redacted>)"
    }

    /** The person changed their mind: nothing happened and nothing has to be said. */
    data object Cancelled : Outcome<Nothing>

    /** @param reason what the person reads, as it is: short, and with what can be done about it, in the language of the phone.
     * Never a secret. Without one, the screens say that it could not be done. */
    data class Failed(val reason: String = "") : Outcome<Nothing>
}

val done: Outcome<Unit> = Outcome.Done(Unit)

enum class DeviceKind { Phone, Laptop, Computer }

/** Who wrote a version. For this phone the screens say so by themselves, whatever its [name]. */
data class Author(val name: String, val kind: DeviceKind, val here: Boolean = false)
