package org.kryptopass.peers

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Keystore key of the identity. It asks for no finger on purpose: it has to work with nobody in front. Its alias and
 * what it authenticates are the ones that identities have always been sealed with.
 */
class AndroidIdentityKey(context: Context) : IdentityKey {
    private val packageName = context.applicationContext.packageName
    private val alias = "kryptopass.device." + MessageDigest.getInstance("SHA-256")
        .digest("$packageName\u0000$PROFILE".toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { "%02x".format(it) }

    // Never containsAlias, which also answers no when it fails.
    override fun look(): KeyLook = when {
        store().getKey(alias, null) != null -> KeyLook.Here
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> KeyLook.Absent
        else -> KeyLook.NotSeen
    }

    override fun create() {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        generator.generateKey()
    }

    override fun delete() = store().deleteEntry(alias)

    override fun seal(record: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(authenticated())
        val sealed = cipher.doFinal(record)
        check(cipher.iv.size == IV_BYTES) { "identity_iv_size" }
        return cipher.iv + sealed
    }

    override fun open(sealed: ByteArray): ByteArray {
        if (sealed.size <= IV_BYTES + TAG_BYTES) throw NotOpened()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BYTES * 8, sealed, 0, IV_BYTES))
        cipher.updateAAD(authenticated())
        return try {
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        } catch (_: AEADBadTagException) {
            throw NotOpened()
        }
    }

    private fun key(): SecretKey = store().getKey(alias, null) as SecretKey

    private fun store(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun authenticated(): ByteArray {
        val domain = "org.kryptopass.device-identity.v1\u0000".toByteArray(Charsets.US_ASCII)
        val of = packageName.toByteArray(Charsets.UTF_8)
        val profile = PROFILE.toByteArray(Charsets.US_ASCII)
        fun sized(bytes: ByteArray) = byteArrayOf((bytes.size ushr 8).toByte(), bytes.size.toByte()) + bytes
        return domain + 1.toByte() + sized(of) + sized(profile)
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val PROFILE = "peers-v1"
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
    }
}
