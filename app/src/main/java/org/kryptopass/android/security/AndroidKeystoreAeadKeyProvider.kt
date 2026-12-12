package org.kryptopass.android.security

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import androidx.biometric.BiometricPrompt
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore AES-256-GCM provider. Calls are synchronous and should run off the main thread.
 * A key that is absent, invalidated, software-backed, or configured with weaker authentication is
 * rejected; this class never substitutes a software key.
 */
class AndroidKeystoreAeadKeyProvider : AeadKeyProvider {
    override fun containsKey(profileId: ProfileId): SecurityResult<Boolean> = guarded {
        val keyStore = openKeyStore()
        keyStore.containsAlias(aliasFor(profileId))
    }

    override fun createKey(profileId: ProfileId): SecurityResult<Unit> = synchronized(KEY_CREATION_LOCK) {
        guarded {
            val keyStore = openKeyStore()
            val alias = aliasFor(profileId)
            if (keyStore.containsAlias(alias)) {
                throw ProviderFailure(SecurityError.PROFILE_MISMATCH)
            }

            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
            val spec = KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(KEY_SIZE_BITS)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                    } else {
                        @Suppress("DEPRECATION")
                        setUserAuthenticationValidityDurationSeconds(-1)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        setInvalidatedByBiometricEnrollment(true)
                    }
                }
                .build()
            generator.init(spec)
            val generated = generator.generateKey()
            if (!isAcceptedKey(generated)) {
                keyStore.deleteEntry(alias)
                throw ProviderFailure(SecurityError.BACKEND_UNAVAILABLE)
            }
            Unit
        }
    }

    override fun prepareEncrypt(
        profileId: ProfileId,
        aad: ByteArray,
    ): SecurityResult<PreparedAead> = prepare(profileId) { key ->
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv ?: throw ProviderFailure(SecurityError.CRYPTO_FAILURE)
        if (iv.size != IV_BYTES) {
            iv.fill(0)
            throw ProviderFailure(SecurityError.CRYPTO_FAILURE)
        }
        try {
            AndroidPreparedAead(cipher, iv, aad)
        } finally {
            iv.fill(0)
        }
    }

    override fun prepareDecrypt(
        profileId: ProfileId,
        iv: ByteArray,
        aad: ByteArray,
    ): SecurityResult<PreparedAead> {
        if (iv.size != IV_BYTES) return failure(SecurityError.CORRUPT_RECORD)
        return prepare(profileId) { key ->
            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            AndroidPreparedAead(cipher, iv.copyOf(), aad)
        }
    }

    override fun deleteKey(profileId: ProfileId): SecurityResult<Unit> = guarded {
        val keyStore = openKeyStore()
        val alias = aliasFor(profileId)
        if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
    }

    private fun prepare(
        profileId: ProfileId,
        initialize: (SecretKey) -> PreparedAead,
    ): SecurityResult<PreparedAead> = guarded {
        val keyStore = openKeyStore()
        val alias = aliasFor(profileId)
        val key = keyStore.getKey(alias, null) as? SecretKey
            ?: throw ProviderFailure(SecurityError.KEY_PROFILE_MISMATCH)
        if (!isAcceptedKey(key)) throw ProviderFailure(SecurityError.BACKEND_UNAVAILABLE)
        initialize(key)
    }

    private fun openKeyStore(): KeyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply {
        load(null)
    }

    private fun isAcceptedKey(key: SecretKey): Boolean {
        val keyInfo = try {
            SecretKeyFactory.getInstance(key.algorithm, KEYSTORE_PROVIDER)
                .getKeySpec(key, KeyInfo::class.java) as? KeyInfo ?: return false
        } catch (_: Exception) {
            return false
        }

        // Diagnostic only: names which requirement a rejected key misses; never logs key material.
        android.util.Log.i(
            "KryptoPassKeystore",
            "Key check size=${keyInfo.keySize} origin=${keyInfo.origin} authRequired=${keyInfo.isUserAuthenticationRequired} " +
                "validity=${keyInfo.userAuthenticationValidityDurationSeconds} " +
                "enforcedByHardware=${keyInfo.isUserAuthenticationRequirementEnforcedBySecureHardware} " +
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "authType=${keyInfo.userAuthenticationType} " else "") +
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) "securityLevel=${keyInfo.securityLevel}"
                else "insideSecureHardware=${@Suppress("DEPRECATION") keyInfo.isInsideSecureHardware}"),
        )
        if (keyInfo.keySize != KEY_SIZE_BITS ||
            keyInfo.origin != KeyProperties.ORIGIN_GENERATED ||
            keyInfo.purposes != (KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT) ||
            !keyInfo.blockModes.contentEquals(arrayOf(KeyProperties.BLOCK_MODE_GCM)) ||
            !keyInfo.encryptionPaddings.contentEquals(arrayOf(KeyProperties.ENCRYPTION_PADDING_NONE)) ||
            !keyInfo.isUserAuthenticationRequired ||
            keyInfo.userAuthenticationValidityDurationSeconds !=
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 0 else -1) ||
            !keyInfo.isUserAuthenticationRequirementEnforcedBySecureHardware
        ) {
            return false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            keyInfo.userAuthenticationType != KeyProperties.AUTH_BIOMETRIC_STRONG
        ) {
            return false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !keyInfo.isInvalidatedByBiometricEnrollment) {
            return false
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                keyInfo.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else {
            @Suppress("DEPRECATION")
            keyInfo.isInsideSecureHardware
        }
    }

    private fun aliasFor(profileId: ProfileId): String {
        val idBytes = profileId.canonicalBytes()
        val hash = try {
            java.security.MessageDigest.getInstance("SHA-256").apply {
                update(ALIAS_DOMAIN)
            }.digest(idBytes)
        } finally {
            idBytes.fill(0)
        }
        return try {
            "$ALIAS_PREFIX${hash.joinToString(separator = "") { byte -> "%02x".format(byte) }}"
        } finally {
            hash.fill(0)
        }
    }

    private inline fun <T> guarded(block: () -> T): SecurityResult<T> = try {
        SecurityResult.Success(block())
    } catch (failure: ProviderFailure) {
        SecurityResult.Failure(failure.code)
    } catch (_: UserNotAuthenticatedException) {
        failure(SecurityError.AUTHENTICATION_REQUIRED)
    } catch (_: KeyPermanentlyInvalidatedException) {
        failure(SecurityError.KEY_INVALIDATED)
    } catch (_: GeneralSecurityException) {
        failure(SecurityError.BACKEND_UNAVAILABLE)
    } catch (_: ProviderException) {
        failure(SecurityError.BACKEND_UNAVAILABLE)
    } catch (_: Exception) {
        failure(SecurityError.BACKEND_UNAVAILABLE)
    }

    /**
     * The AAD is applied only after biometric authentication: Keystore 2 rejects any
     * update on a per-operation key, AAD included, until the auth token arrives.
     */
    private class AndroidPreparedAead(
        private val cipher: Cipher,
        initialIv: ByteArray,
        aad: ByteArray,
    ) : PreparedAead {
        private val ivBytes = initialIv.copyOf()
        private val aadBytes = aad.copyOf()
        override val cryptoObject: BiometricPrompt.CryptoObject = BiometricPrompt.CryptoObject(cipher)
        override val iv: ByteArray
            get() = synchronized(this) { ivBytes.copyOf() }

        private var used = false
        private var closed = false

        @Synchronized
        override fun finish(authenticatedCipher: Cipher, input: ByteArray): SecurityResult<ByteArray> {
            if (closed) return failure(SecurityError.CLOSED)
            if (used) return failure(SecurityError.INVALID_OPERATION)
            used = true
            if (authenticatedCipher !== cipher || authenticatedCipher !== cryptoObject.cipher) {
                android.util.Log.w(
                    "KryptoPassKeystore",
                    "AEAD finish: cipher mismatch sameAsPrepared=${authenticatedCipher === cipher}" +
                        " sameAsCryptoObject=${authenticatedCipher === cryptoObject.cipher}",
                )
                return failure(SecurityError.INVALID_OPERATION)
            }
            return try {
                cipher.updateAAD(aadBytes)
                SecurityResult.Success(cipher.doFinal(input))
            } catch (error: Exception) {
                // Keystore causes carry system status codes, never key or plaintext bytes.
                val causes = generateSequence<Throwable>(error) { it.cause }.take(4).joinToString(" <- ") { cause ->
                    val code = if (Build.VERSION.SDK_INT >= 33 && cause is android.security.KeyStoreException) {
                        " numeric=${cause.numericErrorCode} transient=${cause.isTransientFailure}"
                    } else ""
                    "${cause.javaClass.simpleName}(${cause.message})$code"
                }
                android.util.Log.w(
                    "KryptoPassKeystore",
                    "AEAD finish failed inputBytes=${input.size} causes=$causes",
                )
                when (error) {
                    is UserNotAuthenticatedException -> failure(SecurityError.AUTHENTICATION_REQUIRED)
                    is KeyPermanentlyInvalidatedException -> failure(SecurityError.KEY_INVALIDATED)
                    is AEADBadTagException -> failure(SecurityError.CORRUPT_RECORD)
                    else -> failure(SecurityError.CRYPTO_FAILURE)
                }
            }
        }

        @Synchronized
        override fun close() {
            closed = true
            ivBytes.fill(0)
            aadBytes.fill(0)
        }
    }

    private class ProviderFailure(val code: SecurityError) : Exception()

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val ALIAS_PREFIX = "org.kryptopass.android.profile-aead.v1."
        const val KEY_SIZE_BITS = 256
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        val KEY_CREATION_LOCK = Any()
        val ALIAS_DOMAIN = "org.kryptopass.android.profile-aead-alias.v1\u0000"
            .toByteArray(Charsets.US_ASCII)
    }
}
