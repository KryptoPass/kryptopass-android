package org.kryptopass.keystore

import javax.crypto.Cipher

/** What a key is asked for. It says which of its components have to be open. */
sealed interface Need {
    /**
     * To read messages. @param keyIds the ones that they are for: all of them
     * will be open. Without any, the ones that new messages go to.
     */
    class Read(val keyIds: Set<Long> = emptySet()) : Need { override fun toString() = "Read" }
    data object Sign : Need
    /** To renew it, revoke it or change its password. Only this one lends the password: [OneUseKey.change]. */
    data object Change : Need
    /** To open it with the finger from now on. */
    data object Remember : Need
    /** To keep a key that has just arrived without a password. */
    data object Protect : Need
}

/**
 * What the person is asked.
 *
 * @param key null for one that is not kept yet.
 * @param wrong the password that was just typed is not the one.
 * @param finger what Android said, if the finger was tried before and did not work.
 */
class Ask(val key: ProtectedKey?, val need: Need, val wrong: Boolean = false, val finger: FingerAnswer.Refused? = null)

/**
 * Who asks the person, as pinentry for gpg-agent. The app gives one to [Keystore.pinentry] while it has a window.
 * [Keystore] decides when and what is asked; this only shows it. It is called from any thread, one question at a time,
 * and it is cancelled if everything is locked meanwhile: then it takes away what it was showing.
 */
interface Pinentry {
    /** Null if the person closed it. [Keystore] clears what it returns. */
    suspend fun password(ask: Ask): CharArray?

    /** Shows the prompt of Android, for strong biometrics only, with [cipher] as its `CryptoObject`. */
    suspend fun finger(ask: Ask, cipher: Cipher): FingerAnswer
}
