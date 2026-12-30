package org.kryptopass.keystore

enum class KeyState { Locked, /** Some of its components: the others have another password. */ Partial, Open }

/**
 * One of the keys kept, as it is now. There is nothing secret in it: to use it, [Keystore.use].
 *
 * @param certificate its public part.
 * @param fingerOnly the keygrips of the components that only the finger opens, because they came without a password.
 */
class ProtectedKey internal constructor(
    val fingerprint: String, val certificate: ByteArray, val parts: List<KeyPart>, val fingerOnly: Set<String>, val state: KeyState,
) {
    /** Whether a password is any good to read with it. If not, there is no point in offering to type it. */
    val hasPassword get() = parts.any { it.decrypts && it.protection == KeyPart.Protection.Passphrase && it.keygrip !in fingerOnly }

    override fun toString() = "ProtectedKey(state=$state)"
}

/** What there is. */
sealed interface KeyList {
    /** The disk has not been read yet. */
    data object Loading : KeyList
    /** The first one opens the vault. Without any, there is no vault. */
    data class Ready(val keys: List<ProtectedKey>) : KeyList
    /** There are keys and they cannot be read. It is not the same as having none, and nothing is written over them. */
    data class Damaged(val cause: DamagedKeysException) : KeyList
}

/**
 * A key lent for one task, that [Keystore.use] takes back when it ends: after that it is of no use.
 */
class OneUseKey internal constructor(key: LentOpenPgpKey, private val locked: ByteArray, private val password: HeldPassword?) {
    private val lent = key
    @Volatile private var back = false

    /** For kp-openpgp to read and sign with. */
    val opened: OpenKey get() { check(!back) { "key_given_back" }; return lent }

    /**
     * For kp-openpgp to make another key out of this one, that is then kept with [Keystore.replace].
     * @param edit gets the locked key and its password, which are only good until it returns.
     */
    fun <T> change(edit: (locked: ByteArray, password: CharArray) -> T): T {
        check(!back) { "key_given_back" }
        return checkNotNull(password) { "not_asked_to_change" }.use { edit(locked.copyOf(), it) }
    }

    internal fun giveBack() { back = true; lent.close() }
    override fun toString() = "OneUseKey(<redacted>)"
}

/** How the components that come without a password are kept: never without one. */
sealed interface Protection {
    /** Every component has its password already. */
    data object AsItIs : Protection
    /** The one that the key has or, if it has none, a new one. The key stays open. It is cleared. */
    class Password(val value: CharArray) : Protection { override fun toString() = "Password(<redacted>)" }
    /** One that nobody knows, sealed with the finger. If the fingers of the phone change, the key has to come again. */
    data object Finger : Protection
}

/** How something that was asked for ended. */
sealed interface KeyAnswer<out T> {
    class Done<T>(val value: T) : KeyAnswer<T> { override fun toString() = "Done(<redacted>)" }
    /** The person closed the question. */
    data object Cancelled : KeyAnswer<Nothing>
    /** There is nobody to ask: no window. It can be asked again when there is one. */
    data object NeedsPerson : KeyAnswer<Nothing>
    data object WrongPassword : KeyAnswer<Nothing>
    /** Everything was locked meanwhile, and that comes first. */
    data object Locked : KeyAnswer<Nothing>
    /** Android said no to the finger: its own code and message. */
    data class Refused(val code: Int, val message: CharSequence) : KeyAnswer<Nothing>
    /** The phone has no finger to seal with. */
    data object NoFinger : KeyAnswer<Nothing>
    /** The finger opens nothing of this key now. */
    data class NotRemembered(val state: FingerState) : KeyAnswer<Nothing>
    /** The finger is the only way in, so it cannot be turned off without giving the key a password first. */
    data object OnlyFinger : KeyAnswer<Nothing>
    /** Only the finger opened it and Android destroyed what it had sealed. The key has to come again. */
    data object Lost : KeyAnswer<Nothing>
    data class Failed(val cause: Exception) : KeyAnswer<Nothing>
}

/** Goes on with what was done. Anything else ends there, as it is. */
inline fun <T, R> KeyAnswer<T>.then(next: (T) -> KeyAnswer<R>): KeyAnswer<R> {
    if (this is KeyAnswer.Done) return next(value)
    // Only Done has something of its type inside.
    @Suppress("UNCHECKED_CAST") return this as KeyAnswer<R>
}
