package org.kryptopass.android.pairing

import android.os.Build
import android.os.Process
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.security.failure
import org.kryptopass.pairinglab.LabIdentity

enum class DebugProfileState {
    ABSENT,
    EXISTS,
}

/** Debug-only encrypted identity records. This deliberately uses a non-biometric Keystore key. */
class DebugPairingIdentityStore(context: android.content.Context) {
    private val appContext = context.applicationContext
    private val directory = File(appContext.noBackupFilesDir, DIRECTORY_NAME)

    /** Creates a profile only when both its encrypted record and Keystore alias are absent. */
    fun createNew(profileId: ProfileId, identity: LabIdentity): SecurityResult<Unit> = synchronized(LOCK) {
        if (!isAvailable()) return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        val reservation = try {
            ensureDirectory()
            val file = recordFile(profileId)
            if (checkedRegularFile(file) != null ||
                checkedRegularFile(File(file.path + ".bak")) != null ||
                checkedRegularFile(File(file.path + ".new")) != null
            ) {
                return@synchronized failure(SecurityError.ALREADY_EXISTS)
            }
            file
        } catch (_: Exception) {
            return@synchronized failure(SecurityError.STORAGE_FAILURE)
        }

        val keyStore = try {
            androidKeyStore()
        } catch (_: Exception) {
            return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        }
        val alias = aliasFor(profileId)
        val keyExists = try {
            keyStore.containsAlias(alias)
        } catch (_: Exception) {
            return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        }
        if (keyExists) return@synchronized failure(SecurityError.PROFILE_MISMATCH)

        val plaintext = try {
            identity.exportRecord()
        } catch (_: Exception) {
            return@synchronized failure(SecurityError.CRYPTO_FAILURE)
        }
        if (plaintext.isEmpty() || plaintext.size > MAX_PLAINTEXT_BYTES) {
            plaintext.fill(0)
            return@synchronized failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }

        try {
            val key = try {
                createKey(alias)
            } catch (_: Exception) {
                return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
            }
            val record = try {
                encrypt(profileId, key, plaintext)
            } catch (_: Exception) {
                return@synchronized failure(SecurityError.CRYPTO_FAILURE)
            }
            try {
                writeRecord(reservation, record)
            } finally {
                record.fill(0)
            }
        } finally {
            plaintext.fill(0)
        }
    }

    /** Loads a profile only when both its record and its matching Keystore key exist. */
    fun loadExisting(profileId: ProfileId): SecurityResult<LabIdentity> = synchronized(LOCK) {
        if (!isAvailable()) return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        val record = when (val read = readRecord(profileId)) {
            is SecurityResult.Failure -> return@synchronized read
            is SecurityResult.Success -> read.value
        }
        if (record == null) {
            val hasKey = try {
                androidKeyStore().containsAlias(aliasFor(profileId))
            } catch (_: Exception) {
                return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
            }
            return@synchronized if (hasKey) {
                failure(SecurityError.PROFILE_MISMATCH)
            } else {
                failure(SecurityError.NOT_FOUND)
            }
        }

        try {
            val key = try {
                loadKey(profileId)
            } catch (_: MissingDebugKeyException) {
                return@synchronized failure(SecurityError.KEY_PROFILE_MISMATCH)
            } catch (_: Exception) {
                return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
            }
            val plaintext = try {
                decrypt(profileId, key, record)
            } catch (_: Exception) {
                return@synchronized failure(SecurityError.CORRUPT_RECORD)
            }
            try {
                try {
                    SecurityResult.Success(LabIdentity.decodeRecord(plaintext))
                } catch (_: Exception) {
                    failure(SecurityError.CORRUPT_RECORD)
                }
            } finally {
                plaintext.fill(0)
            }
        } finally {
            record.fill(0)
        }
    }

    fun profileState(profileId: ProfileId): SecurityResult<DebugProfileState> = synchronized(LOCK) {
        if (!isAvailable()) return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        val record = when (val read = readRecord(profileId)) {
            is SecurityResult.Failure -> return@synchronized read
            is SecurityResult.Success -> read.value
        }
        val hasKey = try {
            androidKeyStore().containsAlias(aliasFor(profileId))
        } catch (_: Exception) {
            record?.fill(0)
            return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        }
        val hasRecord = record != null
        record?.fill(0)
        when {
            hasRecord && hasKey -> SecurityResult.Success(DebugProfileState.EXISTS)
            !hasRecord && !hasKey -> SecurityResult.Success(DebugProfileState.ABSENT)
            else -> failure(SecurityError.PROFILE_MISMATCH)
        }
    }

    /**
     * Resets only the named debug pairing profile's Keystore key and encrypted
     * identity record. The caller must close sessions and serialize profile
     * operations first. The emulator profile is the only non-test profile this
     * API accepts; it never touches vault or OpenPGP keys.
     */
    fun resetDebugProfile(profileId: ProfileId): SecurityResult<Unit> =
        resetProfile(profileId) { it.value == EMULATOR_PROFILE_NAME }

    /** Preflights the fixed identity files and Keystore backend without deletion. */
    fun validateDebugProfileReset(profileId: ProfileId): SecurityResult<Unit> =
        validateProfileReset(profileId) { it.value == EMULATOR_PROFILE_NAME }

    /** Test-only cleanup; refuses the normal emulator profile and all other profile names. */
    fun resetInstrumentedTestProfile(profileId: ProfileId): SecurityResult<Unit> =
        resetProfile(profileId) { it.value.startsWith(TEST_PROFILE_PREFIX) }

    private fun resetProfile(
        profileId: ProfileId,
        allowed: (ProfileId) -> Boolean,
    ): SecurityResult<Unit> = synchronized(LOCK) {
        val validation = validateProfileReset(profileId, allowed)
        if (validation is SecurityResult.Failure) return@synchronized validation

        try {
            val directoryPresent = directoryIsPresent()
            val base = recordFile(profileId)
            val recordFiles = listOf(base, File(base.path + ".bak"), File(base.path + ".new"))

            val store = androidKeyStore()
            val alias = aliasFor(profileId)
            if (store.containsAlias(alias)) store.deleteEntry(alias)
            if (store.containsAlias(alias)) return@synchronized failure(SecurityError.STORAGE_FAILURE)

            if (directoryPresent) {
                AtomicFile(base).delete()
                if (recordFiles.any { checkedRegularFile(it) != null }) {
                    return@synchronized failure(SecurityError.STORAGE_FAILURE)
                }
            }
            SecurityResult.Success(Unit)
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        }
    }

    private fun validateProfileReset(
        profileId: ProfileId,
        allowed: (ProfileId) -> Boolean,
    ): SecurityResult<Unit> = synchronized(LOCK) {
        if (!BuildConfig.DEBUG || !allowed(profileId)) {
            return@synchronized failure(SecurityError.INVALID_PROFILE_ID)
        }
        if (!isAvailable()) return@synchronized failure(SecurityError.BACKEND_UNAVAILABLE)
        try {
            val directoryPresent = directoryIsPresent()
            if (directoryPresent) {
                val base = recordFile(profileId)
                listOf(base, File(base.path + ".bak"), File(base.path + ".new"))
                    .forEach { checkedRegularFile(it) }
            }
            androidKeyStore().containsAlias(aliasFor(profileId))
            SecurityResult.Success(Unit)
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        }
    }

    private fun directoryIsPresent(): Boolean = try {
        Os.lstat(directory.path)
        validateDirectory()
        true
    } catch (error: ErrnoException) {
        if (error.errno == OsConstants.ENOENT) false else throw error
    }

    private fun readRecord(profileId: ProfileId): SecurityResult<ByteArray?> = try {
        if (!directory.exists()) return SecurityResult.Success(null)
        validateDirectory()
        val base = recordFile(profileId)
        val baseStat = checkedRegularFile(base)
        val backupStat = checkedRegularFile(File(base.path + ".bak"))
        val freshStat = checkedRegularFile(File(base.path + ".new"))
        if (baseStat == null && backupStat == null) {
            if (freshStat != null) return failure(SecurityError.CORRUPT_RECORD)
            return SecurityResult.Success(null)
        }
        val input = AtomicFile(base).openRead()
        input.use {
            val output = ByteArrayOutputStream(minOf(MAX_RECORD_BYTES, 1024))
            val buffer = ByteArray(512)
            try {
                while (true) {
                    val count = it.read(buffer)
                    if (count < 0) break
                    if (output.size() + count > MAX_RECORD_BYTES) {
                        return failure(SecurityError.CORRUPT_RECORD)
                    }
                    output.write(buffer, 0, count)
                }
                SecurityResult.Success(output.toByteArray())
            } finally {
                buffer.fill(0)
                val copy = output.toByteArray()
                copy.fill(0)
                output.reset()
            }
        }
    } catch (_: Exception) {
        failure(SecurityError.STORAGE_FAILURE)
    }

    private fun writeRecord(file: File, record: ByteArray): SecurityResult<Unit> {
        if (record.isEmpty() || record.size > MAX_RECORD_BYTES) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        return try {
            ensureDirectory()
            if (checkedRegularFile(file) != null ||
                checkedRegularFile(File(file.path + ".bak")) != null ||
                checkedRegularFile(File(file.path + ".new")) != null
            ) {
                return failure(SecurityError.ALREADY_EXISTS)
            }
            val atomic = AtomicFile(file)
            var stream: FileOutputStream? = null
            try {
                stream = atomic.startWrite()
                stream.write(record)
                stream.flush()
                atomic.finishWrite(stream)
                stream = null
                Os.chmod(file.path, FILE_MODE)
                if (checkedRegularFile(file) == null) failure(SecurityError.STORAGE_FAILURE)
                else SecurityResult.Success(Unit)
            } catch (_: Exception) {
                try {
                    stream?.let(atomic::failWrite)
                } catch (_: Exception) {
                    // Preserve a possible post-rename record; the key is deliberately retained.
                }
                failure(SecurityError.STORAGE_FAILURE)
            }
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        }
    }

    private fun encrypt(profileId: ProfileId, key: SecretKey, plaintext: ByteArray): ByteArray {
        val aad = aad(profileId)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
            cipher.updateAAD(aad)
            val ciphertext = cipher.doFinal(plaintext)
            val iv = cipher.iv
            try {
                if (iv.size != IV_BYTES || ciphertext.size + HEADER_BYTES > MAX_RECORD_BYTES) {
                    throw IllegalStateException()
                }
                return ByteArray(HEADER_BYTES + ciphertext.size).also { record ->
                    RECORD_MAGIC.copyInto(record)
                    record[4] = RECORD_VERSION
                    iv.copyInto(record, 5)
                    ciphertext.copyInto(record, HEADER_BYTES)
                }
            } finally {
                iv.fill(0)
                ciphertext.fill(0)
            }
        } finally {
            aad.fill(0)
        }
    }

    private fun decrypt(profileId: ProfileId, key: SecretKey, record: ByteArray): ByteArray {
        if (record.size !in (HEADER_BYTES + TAG_BYTES + 1)..MAX_RECORD_BYTES ||
            !record.copyOfRange(0, RECORD_MAGIC.size).contentEquals(RECORD_MAGIC) ||
            record[4] != RECORD_VERSION
        ) {
            throw IllegalArgumentException()
        }
        val iv = record.copyOfRange(5, HEADER_BYTES)
        val aad = aad(profileId)
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(record, HEADER_BYTES, record.size - HEADER_BYTES)
        } finally {
            iv.fill(0)
            aad.fill(0)
        }
    }

    private fun createKey(alias: String): SecretKey {
        val keyStore = androidKeyStore()
        if (keyStore.containsAlias(alias)) throw IllegalStateException()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setKeySize(KEY_SIZE_BITS)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        val key = generator.generateKey()
        validateKey(key)
        return key
    }

    private fun loadKey(profileId: ProfileId): SecretKey {
        val store = androidKeyStore()
        val alias = aliasFor(profileId)
        if (!store.containsAlias(alias)) throw MissingDebugKeyException()
        val key = store.getKey(alias, null) as? SecretKey ?: throw IllegalStateException()
        validateKey(key)
        return key
    }

    private fun validateKey(key: SecretKey) {
        val factory = SecretKeyFactory.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
        if (info.keySize != KEY_SIZE_BITS ||
            info.isUserAuthenticationRequired ||
            KeyProperties.BLOCK_MODE_GCM !in info.blockModes ||
            KeyProperties.ENCRYPTION_PADDING_NONE !in info.encryptionPaddings ||
            info.purposes and (KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT) !=
                (KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        ) {
            throw IllegalStateException()
        }
    }

    private fun androidKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun aliasFor(profileId: ProfileId): String {
        val input = (appContext.packageName + "\u0000" + profileId.value).toByteArray(Charsets.UTF_8)
        val digest = try {
            MessageDigest.getInstance("SHA-256").digest(input)
        } finally {
            input.fill(0)
        }
        return try {
            "kryptopass.debug.profile." + digest.joinToString(separator = "") { "%02x".format(it) }
        } finally {
            digest.fill(0)
        }
    }

    private fun aad(profileId: ProfileId): ByteArray {
        val profile = profileId.canonicalBytes()
        val packageBytes = appContext.packageName.toByteArray(Charsets.UTF_8)
        return try {
            ByteArray(AAD_DOMAIN.size + 1 + 2 + packageBytes.size + 2 + profile.size).also { result ->
                AAD_DOMAIN.copyInto(result)
                var offset = AAD_DOMAIN.size
                result[offset++] = RECORD_VERSION
                result[offset++] = (packageBytes.size ushr 8).toByte()
                result[offset++] = packageBytes.size.toByte()
                packageBytes.copyInto(result, offset)
                offset += packageBytes.size
                result[offset++] = (profile.size ushr 8).toByte()
                result[offset++] = profile.size.toByte()
                profile.copyInto(result, offset)
            }
        } finally {
            profile.fill(0)
            packageBytes.fill(0)
        }
    }

    private fun recordFile(profileId: ProfileId): File {
        val input = profileId.canonicalBytes()
        val digest = try {
            MessageDigest.getInstance("SHA-256").apply { update(FILE_DOMAIN) }.digest(input)
        } finally {
            input.fill(0)
        }
        return try {
            File(directory, "identity-${digest.joinToString(separator = "") { "%02x".format(it) }}.bin")
        } finally {
            digest.fill(0)
        }
    }

    private fun ensureDirectory() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) throw UnsupportedOperationException()
        val parent = directory.parentFile ?: throw IllegalStateException()
        if (!parent.isDirectory) throw IllegalStateException()
        if (!directory.exists() && !directory.mkdir() && !directory.isDirectory) throw IllegalStateException()
        validateDirectory()
        Os.chmod(directory.path, DIRECTORY_MODE)
    }

    private fun validateDirectory() {
        val stat = Os.lstat(directory.path)
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR || stat.st_uid != Process.myUid()) {
            throw IllegalStateException()
        }
    }

    private fun checkedRegularFile(file: File): android.system.StructStat? {
        val stat = try {
            Os.lstat(file.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw error
        }
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
            stat.st_uid != Process.myUid() ||
            stat.st_mode and PERMISSION_MASK and GROUP_OR_OTHER_PERMISSIONS != 0 ||
            stat.st_mode and PERMISSION_MASK and OWNER_RW_PERMISSIONS != OWNER_RW_PERMISSIONS ||
            stat.st_size < 0 || stat.st_size > MAX_RECORD_BYTES
        ) {
            throw IllegalStateException()
        }
        return stat
    }

    private fun isAvailable(): Boolean = BuildConfig.DEBUG && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1

    private class MissingDebugKeyException : Exception()

    companion object {
        const val EMULATOR_PROFILE_NAME = "emulator-pairing-test-v1"
        const val TEST_PROFILE_PREFIX = "instrumented-test-"
        private const val DIRECTORY_NAME = "pairing-lab-debug-v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val HEADER_BYTES = 4 + 1 + IV_BYTES
        private const val MAX_RECORD_BYTES = 4 * 1024
        private const val MAX_PLAINTEXT_BYTES = MAX_RECORD_BYTES - HEADER_BYTES - TAG_BYTES
        private const val RECORD_VERSION = 1.toByte()
        private const val DIRECTORY_MODE = 0x1c0 // 0700
        private const val FILE_MODE = 0x180 // 0600
        private const val PERMISSION_MASK = 0x1ff
        private const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        private const val OWNER_RW_PERMISSIONS = 0x180
        private val RECORD_MAGIC = byteArrayOf(0x4b, 0x50, 0x44, 0x52) // "KPDR"
        private val AAD_DOMAIN = "org.kryptopass.android.debug-identity.v1\u0000"
            .toByteArray(Charsets.US_ASCII)
        private val FILE_DOMAIN = "org.kryptopass.android.debug-file.v1\u0000"
            .toByteArray(Charsets.US_ASCII)
        private val LOCK = Any()
    }
}
