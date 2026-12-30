package org.kryptopass.connection

import kotlinx.coroutines.runBlocking
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.Keystore
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.keystore.Protection
import org.kryptopass.keystore.then
import org.kryptopass.openpgp.KeyInfo
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.OpenPgpRecipient

/** The keys of the person, as the connection needs them. Fingerprints are in uppercase hexadecimal. */
internal interface HeldKeys {
    /** The certificate of each one by its fingerprint. Null if they cannot be read. It may read the disk. */
    fun certificates(): Map<String, ByteArray>?
    fun verify(certificate: ByteArray, fingerprint: String, message: ByteArray, signature: ByteArray): Boolean
    fun isRevoked(certificate: ByteArray): Boolean
    fun inspect(encoded: ByteArray): KeyInfo
    fun hasPassword(encoded: ByteArray): Boolean
    fun encrypt(message: ByteArray, certificate: ByteArray, fingerprint: String): ByteArray

    // These may ask the person, and answer NeedsPerson when there is nobody.
    suspend fun sign(fingerprint: String, message: ByteArray): KeyAnswer<ByteArray>
    suspend fun decrypt(fingerprint: String, message: ByteArray): KeyAnswer<ByteArray>
    /** The key as it is kept, locked with its password. */
    suspend fun locked(fingerprint: String): KeyAnswer<ByteArray>
    /** Create-only: it never replaces one. It leaves it open, and wipes [password]. */
    suspend fun keep(locked: ByteArray, password: CharArray): KeyAnswer<Unit>
}

internal fun HeldKeys.fingerprints(): List<String> = certificates()?.keys?.toList().orEmpty()

internal class KeystoreKeys(private val keystore: Keystore, private val openPgp: OpenPgp) : HeldKeys {
    private fun all(): List<ProtectedKey>? {
        val now = keystore.keys.value.takeUnless { it == KeyList.Loading } ?: runBlocking { keystore.load() }
        return (now as? KeyList.Ready)?.keys
    }

    override fun certificates() = all()?.associate { it.fingerprint to it.certificate }
    override fun verify(certificate: ByteArray, fingerprint: String, message: ByteArray, signature: ByteArray) =
        openPgp.verifyStatement(certificate, fingerprint, message, signature)
    override fun isRevoked(certificate: ByteArray) = openPgp.isRevoked(certificate)
    override fun inspect(encoded: ByteArray) = openPgp.inspect(encoded)
    override fun hasPassword(encoded: ByteArray) = openPgp.hasPassword(encoded)
    override fun encrypt(message: ByteArray, certificate: ByteArray, fingerprint: String) =
        openPgp.encrypt(message, listOf(OpenPgpRecipient(certificate, fingerprint)))

    override suspend fun sign(fingerprint: String, message: ByteArray) = with(fingerprint) { openPgp.signStatement(message, it) }
    override suspend fun decrypt(fingerprint: String, message: ByteArray) = with(fingerprint) { openPgp.decrypt(message, it) }
    override suspend fun locked(fingerprint: String) = with(fingerprint) { keystore.export(it) }
    override suspend fun keep(locked: ByteArray, password: CharArray) =
        keystore.protect(locked, Protection.Password(password)).then { KeyAnswer.Done(Unit) }

    private suspend fun <T> with(fingerprint: String, task: suspend (ProtectedKey) -> KeyAnswer<T>): KeyAnswer<T> {
        val key = all()?.firstOrNull { it.fingerprint == fingerprint } ?: return KeyAnswer.Failed(IllegalStateException("key_not_held"))
        return task(key)
    }
}
