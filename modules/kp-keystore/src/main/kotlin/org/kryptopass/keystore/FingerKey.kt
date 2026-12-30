package org.kryptopass.keystore

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/** The key that seals the passwords. Its ciphers only work after a finger. An interface, for the tests: they have no finger. */
internal interface SealingKey {
    fun exists(): Boolean
    fun delete()
    /** @throws java.security.InvalidAlgorithmParameterException if the phone has no finger to bind it to. */
    fun create()
    fun encryptor(): Cipher
    fun decryptor(iv: ByteArray): Cipher
}

/**
 * An AES-256-GCM key of Android's Keystore that never leaves the phone. Every single use needs an enrolled finger,
 * and enrolling another one destroys it.
 */
internal class FingerKey(private val alias: String) : SealingKey {
    private val store get() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    override fun exists() = store.containsAlias(alias)
    override fun delete() { store.run { if (containsAlias(alias)) deleteEntry(alias) } }

    override fun create() {
        check(!exists())
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
            .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
            .setInvalidatedByBiometricEnrollment(true)
        val key = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).apply { init(spec.build()) }.generateKey()
        // A finger checked by software alone would protect nothing.
        if (!guardedByHardware(key)) { delete(); throw IllegalStateException("finger_not_in_hardware") }
    }

    override fun encryptor(): Cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.ENCRYPT_MODE, key()) }
    override fun decryptor(iv: ByteArray): Cipher = Cipher.getInstance(CIPHER).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }

    private fun key() = store.getKey(alias, null) as? SecretKey ?: throw java.security.UnrecoverableKeyException("missing")

    private fun guardedByHardware(key: SecretKey): Boolean {
        val info = SecretKeyFactory.getInstance(key.algorithm, PROVIDER).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        val inside = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT || info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
        } else @Suppress("DEPRECATION") info.isInsideSecureHardware
        return inside && info.isUserAuthenticationRequired && info.isUserAuthenticationRequirementEnforcedBySecureHardware &&
            info.userAuthenticationType == KeyProperties.AUTH_BIOMETRIC_STRONG && info.isInvalidatedByBiometricEnrollment
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val CIPHER = "AES/GCM/NoPadding"
    }
}
