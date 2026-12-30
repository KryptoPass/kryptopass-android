package org.kryptopass.screens.api

import kotlinx.coroutines.flow.StateFlow

@JvmInline value class KeyId(val value: String)

/**
 * @param own the private part is here too.
 * @param vault it opens the vault, so it cannot be deleted.
 * @param verified the person compared the fingerprint with its owner.
 * @param saved when its backup was made. Only for own keys.
 * @param kind what it is made of, in words.
 * @param block the public part, to share it.
 */
data class Key(
    val id: KeyId, val name: String, val email: String, val fingerprint: String, val own: Boolean, val vault: Boolean = false,
    val expires: Long? = null, val verified: Boolean = false, val saved: Long? = null, val created: Long, val revoked: Boolean = false,
    val kind: String, val subkeys: String, val block: String,
)

interface Keys {
    val all: StateFlow<List<Key>>

    /** @param expires null never does. */
    suspend fun create(name: String, email: String, expires: Long?): Outcome<KeyId>

    /** Lets the person choose a file. It is not kept until [add]. */
    suspend fun choose(): Outcome<Key>

    /** In the key server. It is not kept until [add]. */
    suspend fun search(email: String): Outcome<Key>
    suspend fun add(found: Key): Outcome<KeyId>
    suspend fun verify(id: KeyId): Outcome<Unit>
    suspend fun renew(id: KeyId, expires: Long?): Outcome<Unit>
    suspend fun backUp(id: KeyId): Outcome<Unit>
    suspend fun revoke(id: KeyId): Outcome<Unit>
    suspend fun delete(id: KeyId): Outcome<Unit>

    /** Opens the share sheet of Android with the public part. */
    fun share(id: KeyId)
}
