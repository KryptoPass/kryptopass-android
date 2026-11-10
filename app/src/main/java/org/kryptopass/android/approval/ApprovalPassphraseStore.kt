package org.kryptopass.android.approval

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Passphrases the person chose to keep on this phone for approvals (level 2), one per
 * (computer, `key_info`). Each is sealed with AES-256-GCM under one AndroidKeystore key that needs
 * strong biometrics for every use, so reading or saving one always goes through BiometricPrompt
 * with the [Cipher] this class prepares. Files live outside backup; the key_info is stored in
 * clear so the device detail can list them without authentication. Never logs a passphrase.
 */
class ApprovalPassphraseStore(context: Context) {
    private val root = File(context.applicationContext.noBackupFilesDir, DIRECTORY)

    sealed class Prepared {
        class Ready(val cipher: Cipher, internal val iv: ByteArray?, internal val ciphertext: ByteArray?) : Prepared()
        /** The key changed (new fingerprint enrolled): stored passphrases were deleted. */
        object Invalidated : Prepared()
        object Missing : Prepared()
        object Unavailable : Prepared()
    }

    fun has(deviceIdHex: String, keyInfo: String): Boolean = fileFor(deviceIdHex, keyInfo).exists()

    /** key_info of every passphrase kept for this computer. */
    fun list(deviceIdHex: String): List<String> {
        val dir = File(root, deviceDir(deviceIdHex))
        return dir.listFiles { file -> file.name.endsWith(SUFFIX) }.orEmpty().mapNotNull { file ->
            runCatching { readRecord(file).keyInfo }.getOrNull()
        }.sorted()
    }

    /** Cipher to authenticate before [seal]. */
    fun prepareSeal(): Prepared = guarded("prepare_seal") {
        val key = existingKey() ?: createKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        Prepared.Ready(cipher, null, null)
    }

    /** Cipher to authenticate before [open]. */
    fun prepareOpen(deviceIdHex: String, keyInfo: String): Prepared {
        val file = fileFor(deviceIdHex, keyInfo)
        if (!file.exists()) return Prepared.Missing
        return guarded("prepare_open") {
            val record = readRecord(file)
            if (record.keyInfo != keyInfo) return@guarded Prepared.Missing
            val key = existingKey() ?: return@guarded Prepared.Missing
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, record.iv))
            Prepared.Ready(cipher, record.iv, record.ciphertext)
        }
    }

    /** Seals [passphrase] with the authenticated cipher. The caller wipes [passphrase]. */
    fun seal(cipher: Cipher, deviceIdHex: String, keyInfo: String, passphrase: ByteArray): Boolean = try {
        require(isKeygrip(keyInfo)) { "not a keygrip" }
        cipher.updateAAD(aad(deviceIdHex, keyInfo))
        val ciphertext = cipher.doFinal(passphrase)
        val iv = cipher.iv
        val bytes = ByteArrayOutputStream().use { buffer ->
            DataOutputStream(buffer).use { out ->
                out.writeByte(FORMAT_VERSION)
                out.writeUTF(keyInfo)
                out.writeShort(iv.size)
                out.write(iv)
                out.writeInt(ciphertext.size)
                out.write(ciphertext)
            }
            buffer.toByteArray()
        }
        val file = fileFor(deviceIdHex, keyInfo)
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
        Log.i(TAG, "Approval: passphrase stored for computer=${deviceIdHex.take(8)}")
        true
    } catch (failure: Exception) {
        Log.w(TAG, "Approval: passphrase could not be stored stage=seal reason=${failure.javaClass.simpleName}")
        false
    }

    /** Opens with the authenticated cipher. The caller wipes the result. */
    fun open(prepared: Prepared.Ready, deviceIdHex: String, keyInfo: String): ByteArray? = try {
        prepared.cipher.updateAAD(aad(deviceIdHex, keyInfo))
        prepared.cipher.doFinal(prepared.ciphertext ?: return null)
    } catch (failure: Exception) {
        Log.w(TAG, "Approval: stored passphrase could not be opened reason=${failure.javaClass.simpleName}")
        null
    }

    fun forget(deviceIdHex: String, keyInfo: String) {
        val deleted = fileFor(deviceIdHex, keyInfo).let { AtomicFile(it).delete(); !it.exists() }
        Log.i(TAG, "Approval: stored passphrase forgotten computer=${deviceIdHex.take(8)} ok=$deleted")
    }

    /** Unpairing a computer deletes everything kept for it. */
    fun forgetDevice(deviceIdHex: String) {
        val ok = File(root, deviceDir(deviceIdHex)).let { !it.exists() || it.deleteRecursively() }
        Log.i(TAG, "Approval: stored passphrases of computer forgotten computer=${deviceIdHex.take(8)} ok=$ok")
    }

    /** Resetting all pairings deletes every passphrase and the Keystore key. */
    fun forgetAll() {
        val ok = !root.exists() || root.deleteRecursively()
        runCatching { openKeyStore().deleteEntry(KEY_ALIAS) }
        Log.i(TAG, "Approval: all stored passphrases forgotten ok=$ok")
    }

    private inline fun guarded(stage: String, block: () -> Prepared): Prepared = try {
        block()
    } catch (_: KeyPermanentlyInvalidatedException) {
        Log.w(TAG, "Approval: Keystore key invalidated stage=$stage; stored passphrases deleted")
        forgetAll()
        Prepared.Invalidated
    } catch (failure: Exception) {
        Log.w(TAG, "Approval: Keystore unavailable stage=$stage reason=${failure.javaClass.simpleName}")
        Prepared.Unavailable
    }

    private class Record(val keyInfo: String, val iv: ByteArray, val ciphertext: ByteArray)

    private fun readRecord(file: File): Record {
        val bytes = AtomicFile(file).readFully()
        require(bytes.size in 1..MAX_RECORD_BYTES)
        DataInputStream(bytes.inputStream()).use { input ->
            require(input.readUnsignedByte() == FORMAT_VERSION)
            val keyInfo = input.readUTF()
            val ivSize = input.readUnsignedShort()
            require(ivSize == IV_BYTES)
            val iv = ByteArray(ivSize).also(input::readFully)
            val size = input.readInt()
            require(size in TAG_BITS / 8 + 1..MAX_RECORD_BYTES)
            val ciphertext = ByteArray(size).also(input::readFully)
            return Record(keyInfo, iv, ciphertext)
        }
    }

    private fun existingKey(): SecretKey? = openKeyStore().getKey(KEY_ALIAS, null) as? SecretKey

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                } else {
                    @Suppress("DEPRECATION")
                    setUserAuthenticationValidityDurationSeconds(-1)
                }
            }
            .build()
        generator.init(spec)
        val key = generator.generateKey()
        val hardware = runCatching {
            val info = SecretKeyFactory.getInstance(key.algorithm, KEYSTORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                @Suppress("DEPRECATION")
                info.isInsideSecureHardware
            }
        }.getOrDefault(false)
        if (!hardware) {
            // Never keep passphrases under a software key.
            openKeyStore().deleteEntry(KEY_ALIAS)
            throw IllegalStateException("software keystore")
        }
        Log.i(TAG, "Approval: Keystore key created")
        return key
    }

    private fun openKeyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun fileFor(deviceIdHex: String, keyInfo: String): File =
        File(File(root, deviceDir(deviceIdHex)), sha256Hex(keyInfo.toByteArray(Charsets.UTF_8)) + SUFFIX)

    private fun deviceDir(deviceIdHex: String): String {
        val lower = deviceIdHex.lowercase()
        require(lower.matches(Regex("[0-9a-f]{64}")))
        return lower
    }

    private fun aad(deviceIdHex: String, keyInfo: String): ByteArray =
        "$AAD_DOMAIN|${deviceIdHex.lowercase()}|$keyInfo".toByteArray(Charsets.UTF_8)

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private val KEYGRIP = Regex("[ns]/[0-9A-Fa-f]{40}")

        /** `n/<keygrip>` or `s/<keygrip>` (SSH): what gpg-agent sends for a real key. */
        fun isKeygrip(keyInfo: String): Boolean = KEYGRIP.matches(keyInfo)

        private const val TAG = "KryptoPassApproval"
        private const val DIRECTORY = "approval-passphrases"
        private const val SUFFIX = ".bin"
        private const val KEY_ALIAS = "kryptopass-approval-passphrases-v1"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AAD_DOMAIN = "kryptopass-approval-passphrase-v1"
        private const val FORMAT_VERSION = 1
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val MAX_RECORD_BYTES = 4096
    }
}
