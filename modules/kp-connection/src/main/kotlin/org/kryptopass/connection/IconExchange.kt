package org.kryptopass.connection

import kotlinx.coroutines.flow.StateFlow
import okio.ByteString

/**
 * The icons of the vault, for the sessions with other devices. The messages are for a key of the person, and nobody here
 * reads them.
 */
interface IconExchange {
    /** It changes when it is worth asking the other devices for what is lacking. */
    val asks: StateFlow<Long>

    /** What to ask for, one message for each key. Empty if nothing is lacking or the vault is closed. */
    suspend fun request(): List<SealedIcons>

    /** Null if there is nothing of that here, or the vault is closed. */
    suspend fun answer(request: SealedIcons): SealedIcons?

    /** With the vault closed it is kept for when it opens. */
    suspend fun accept(answer: SealedIcons)

    companion object {
        /** `icons_version` in the hello of the session. */
        const val VERSION = 1
    }
}

/** An OpenPGP message with icons, or asking for them. @param key the fingerprint of the one that it is for. */
class SealedIcons(val key: ByteString, val message: ByteString) {
    override fun toString() = "SealedIcons(<redacted>)"
}
