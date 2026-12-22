package org.kryptopass.android.security

import androidx.biometric.BiometricPrompt
import javax.crypto.Cipher

/** Injectable boundary around the OS AEAD key and per-operation authentication. */
interface AeadKeyProvider {
    fun containsKey(profileId: ProfileId): SecurityResult<Boolean>

    /** Must fail if an alias already exists; it must never replace a key. */
    fun createKey(profileId: ProfileId): SecurityResult<Unit>

    fun prepareEncrypt(profileId: ProfileId, aad: ByteArray): SecurityResult<PreparedAead>

    fun prepareDecrypt(
        profileId: ProfileId,
        iv: ByteArray,
        aad: ByteArray,
    ): SecurityResult<PreparedAead>

    fun deleteKey(profileId: ProfileId): SecurityResult<Unit>
}

/** An initialized AEAD operation that can only be finalized with its exact biometric cipher. */
interface PreparedAead : AutoCloseable {
    val cryptoObject: BiometricPrompt.CryptoObject

    /** Returns an IV copy: randomly generated for encryption and the persisted input for decryption. */
    val iv: ByteArray

    /**
     * Finalizes this operation once. Implementations must verify reference identity with the
     * cipher held by [cryptoObject]; the Android Keystore key independently enforces auth.
     */
    fun finish(authenticatedCipher: Cipher, input: ByteArray): SecurityResult<ByteArray>

    override fun close()
}
