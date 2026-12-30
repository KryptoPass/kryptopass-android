package org.kryptopass.openpgp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyFormat
import org.kryptopass.keystore.KeyOpener
import org.kryptopass.keystore.KeyPart
import org.kryptopass.keystore.Keystore
import org.kryptopass.keystore.Need
import org.kryptopass.keystore.OneUseKey
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.keystore.Protection
import org.kryptopass.keystore.then

/** Reads messages while [OpenPgp.reading] lasts. It throws [OpenPgpException], which ends up in the answer if nobody catches it. */
interface Reader {
    fun decrypt(message: ByteArray): ByteArray
    /** The same for one of [OpenPgp.encryptLarge]. */
    fun decryptLarge(message: ByteArray): ByteArray
    /** The key IDs that a message is for. Empty if it does not say it or cannot be read. */
    fun recipients(message: ByteArray): Set<Long>
}

/** Signs statements while [OpenPgp.signing] lasts. */
fun interface Signer {
    /** @return a detached signature. */
    fun sign(message: ByteArray): ByteArray
}

/**
 * Everything that is done with OpenPGP keys. It asks [keystore] for the key by itself, and [keystore] asks the person for
 * whatever is needed to open it: whoever calls says what they want done, and with which key.
 *
 * What needs a private key can be called from any thread and does not throw: the failure is in the [KeyAnswer]. The rest
 * is ordinary work for the processor, off the main thread, and throws [OpenPgpException] or [KeyringException].
 */
class OpenPgp(private val keystore: Keystore) {
    private val format = KeyFormat()
    private val opener = KeyOpener(format)
    private val messages = Messages(format)
    private val statements = Statements(format)
    private val keyring = Keyring(format.api)

    // With a private key

    /**
     * One permission for a whole list of messages.
     * @param keyIds the ones that they are for, if it is known ([recipients]): also a subkey that is no longer used will be open.
     */
    suspend fun <T> reading(key: ProtectedKey, keyIds: Set<Long> = emptySet(), task: suspend (Reader) -> T): KeyAnswer<T> =
        keystore.use(key, Need.Read(keyIds)) { lent -> task(reader(lent)) }

    suspend fun decrypt(message: ByteArray, key: ProtectedKey): KeyAnswer<ByteArray> = reading(key, recipients(message)) { it.decrypt(message) }

    /** The same for one of [encryptLarge]. */
    suspend fun decryptLarge(message: ByteArray, key: ProtectedKey): KeyAnswer<ByteArray> =
        keystore.use(key, Need.Read(recipients(message))) { messages.decryptLarge(message, it.opened) }

    /** One permission for every statement that [task] signs. */
    suspend fun <T> signing(key: ProtectedKey, task: suspend (Signer) -> T): KeyAnswer<T> =
        keystore.use(key, Need.Sign) { lent -> task(Signer { statements.sign(lent.opened, it) }) }

    /** A detached signature of something short, such as the certificate of a device. */
    suspend fun signStatement(message: ByteArray, key: ProtectedKey): KeyAnswer<ByteArray> = signing(key) { it.sign(message) }

    /** A new key, already kept and open. [password] is wiped. */
    suspend fun create(userId: UserId, password: CharArray, expiry: Expiry): KeyAnswer<ProtectedKey> = try {
        val encoded = try {
            withContext(Dispatchers.Default) { keyring.create(userId, password.copyOf(), expiry) }
        } catch (failure: KeyringException) {
            return KeyAnswer.Failed(failure)
        }
        keystore.protect(encoded, Protection.Password(password))
    } finally {
        password.fill('\u0000')
    }

    /** A new key with the password that [like] has, so that both open together. */
    suspend fun createLike(like: ProtectedKey, userId: UserId, expiry: Expiry): KeyAnswer<ProtectedKey> {
        // Its password was made up by the phone, and nobody could open the new one with it.
        if (like.fingerOnly.isNotEmpty()) return KeyAnswer.OnlyFinger
        var password: CharArray? = null
        return try {
            keystore.use(like, Need.Change) { it.change { _, its -> password = its.copyOf() } }
                .then { create(userId, checkNotNull(password), expiry) }
        } finally {
            password?.fill('\u0000')
        }
    }

    /** Changes when [key] expires, and with it the subkeys in use that have an expiry of their own. */
    suspend fun renew(key: ProtectedKey, expiry: Expiry): KeyAnswer<Unit> = editing(key) { locked, password ->
        val subkeys = subkeysToRenew(keyring.inspect(locked))
        val renewed = keyring.setExpiry(locked, password.copyOf(), expiry, ExpiryTarget.Primary)
        if (subkeys.isEmpty()) renewed else keyring.setExpiry(renewed, password.copyOf(), expiry, ExpiryTarget.Subkeys(subkeys))
    }

    /** For ever. It goes on reading what it was sent. Telling the others is another step. */
    suspend fun revoke(key: ProtectedKey): KeyAnswer<Unit> = editing(key) { locked, password -> keyring.revokeKey(locked, password.copyOf()) }

    /** [new] is wiped. If the finger opened [key], the person is asked for it again. */
    suspend fun changePassword(key: ProtectedKey, new: CharArray): KeyAnswer<Unit> = try {
        editing(key, new) { locked, password -> keyring.changePassphrase(locked, password.copyOf(), new.copyOf()) }
    } finally {
        new.fill('\u0000')
    }

    private suspend fun editing(key: ProtectedKey, new: CharArray? = null, edit: (ByteArray, CharArray) -> ByteArray): KeyAnswer<Unit> =
        keystore.use(key, Need.Change) { it.change(edit) }.then { edited -> keystore.replace(key, edited, new) }

    private fun reader(lent: OneUseKey) = object : Reader {
        override fun decrypt(message: ByteArray) = messages.decrypt(message, lent.opened)
        override fun decryptLarge(message: ByteArray) = messages.decryptLarge(message, lent.opened)
        override fun recipients(message: ByteArray) = this@OpenPgp.recipients(message)
    }

    // Without a private key

    /** Encrypts to exactly [recipients], each checked against the fingerprint that it has to have. */
    fun encrypt(message: ByteArray, recipients: List<OpenPgpRecipient>): ByteArray = messages.encrypt(message, recipients)

    /** The same for a backup of the vault or a pack of icons, which can be much larger than an item. */
    fun encryptLarge(message: ByteArray, recipients: List<OpenPgpRecipient>): ByteArray = messages.encryptLarge(message, recipients)

    /** The key IDs that a message is for. Empty if it does not say it or cannot be read. */
    fun recipients(message: ByteArray): Set<Long> = messages.recipients(message).orEmpty()

    /** Whether [signature] is of [message], by the key of [certificate], which has to have [fingerprint] and not be revoked. */
    fun verifyStatement(certificate: ByteArray, fingerprint: String, message: ByteArray, signature: ByteArray): Boolean =
        statements.verify(certificate, fingerprint, message, signature)

    fun isRevoked(certificate: ByteArray): Boolean = statements.isRevoked(certificate)

    /** Of a private key, also a locked one, or of a certificate. */
    fun inspect(encoded: ByteArray): KeyInfo = keyring.inspect(encoded)

    /** Whether a private key that is not kept yet has a password on any of its components. Without any, it has to be given one. */
    fun hasPassword(encoded: ByteArray): Boolean = opener.parts(encoded).any { it.protection == KeyPart.Protection.Passphrase }

    /** Only the public part, whatever it is given. */
    fun publicKeyArmored(encoded: ByteArray): String = keyring.publicKeyArmored(encoded)

    /** What GnuPG calls each component of [certificate]. */
    fun keygrips(certificate: ByteArray): Set<String> = opener.certificateKeyGrips(certificate)

    /** Reads one certificate that comes from outside and gives back its bytes. It turns away private keys and what KryptoPass does not support. */
    fun publicCertificate(encoded: ByteArray): ByteArray = format.parsePublicCertificate(encoded).also(format::validateSupportedCertificate).encoded

    /** What a locked key is written like in a file. It is as protected as [locked]. */
    fun armored(locked: ByteArray): ByteArray = keyring.armored(locked)
}

/**
 * The subkeys that go on with the primary one: of each use, the ones that still work or, if they all expired, the last.
 * One that was replaced and expired is not brought back.
 */
internal fun subkeysToRenew(info: KeyInfo): List<Fingerprint> =
    info.subkeys.filter { !it.primary && !it.revoked }
        .groupBy { Triple(it.canEncrypt, it.canSign, it.canAuthenticate) }.values
        .flatMap { same -> same.filterNot { it.expired }.ifEmpty { listOfNotNull(same.maxByOrNull { it.createdAt?.time ?: 0 }) } }
        .filter { it.expiresAt != null }.map { it.fingerprint }
