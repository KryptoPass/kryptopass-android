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

/** Injectable persistence boundary. [createAtomically] is create-only and never overwrites. */
interface AtomicProfileRecords {
    /** A missing record is represented by `Success(null)`. */
    fun read(profileId: ProfileId): SecurityResult<ByteArray?>

    /**
     * Reserves creation of this profile across pending biometric work. Implementations must reject
     * a second reservation for the same profile until the returned lease is closed.
     */
    fun reserveCreate(profileId: ProfileId): SecurityResult<ProfileCreationReservation>

    /** Synchronously commits a new record and never intentionally overwrites an existing one. */
    fun createAtomically(profileId: ProfileId, record: ByteArray): SecurityResult<Unit>
}

/** Held from create preflight through finish/cancel to prevent a second creator replacing its key. */
interface ProfileCreationReservation : AutoCloseable {
    override fun close()
}

/** A pending write owns [material] after successful preparation. Close it when cancelling. */
class PendingProfileWrite internal constructor(
    private val profileId: ProfileId,
    private val material: SecretBytes,
    private val prepared: PreparedAead,
    private val records: AtomicProfileRecords,
    private val keyProvider: AeadKeyProvider,
    private val reservation: ProfileCreationReservation,
) : AutoCloseable {
    val cryptoObject: BiometricPrompt.CryptoObject
        get() = prepared.cryptoObject

    private var finished = false
    private var committed = false

    @Synchronized
    fun finish(authenticatedCipher: Cipher): SecurityResult<Unit> {
        if (finished) return failure(SecurityError.INVALID_OPERATION)
        finished = true

        var storageAttempted = false
        var keepKey = false
        val result = try {
            flattenSecurityResult(material.useBorrowed { plaintext ->
                when (val encrypted = prepared.finish(authenticatedCipher, plaintext)) {
                    is SecurityResult.Failure -> encrypted
                    is SecurityResult.Success -> {
                        val ciphertext = encrypted.value
                        val iv = prepared.iv.copyOf()
                        try {
                            val record = encodeProfileRecord(iv, ciphertext)
                                ?: return@useBorrowed failure(SecurityError.CRYPTO_FAILURE)
                            try {
                                storageAttempted = true
                                records.createAtomically(profileId, record)
                            } finally {
                                record.fill(0)
                            }
                        } finally {
                            iv.fill(0)
                            ciphertext.fill(0)
                        }
                    }
                }
            })
        } catch (_: Exception) {
            failure(SecurityError.CRYPTO_FAILURE)
        }

        try {
            if (result is SecurityResult.Success<*>) {
                committed = true
                keepKey = true
            } else if (storageAttempted) {
                // AtomicFile can report an error after a rename/fsync boundary. Preserve the key if
                // storage state cannot be proven absent; a later load will decide whether it is usable.
                try {
                    when (val state = records.read(profileId)) {
                        is SecurityResult.Failure -> keepKey = true
                        is SecurityResult.Success -> {
                            state.value?.fill(0)
                            if (state.value != null) {
                                committed = true
                                keepKey = true
                            }
                        }
                    }
                } catch (_: Exception) {
                    keepKey = true
                }
            }
            if (!keepKey) {
                try {
                    keyProvider.deleteKey(profileId)
                } catch (_: Exception) {
                    // An orphaned key blocks future creation; it is safer than replacing it.
                }
            }
        } finally {
            cleanupBestEffort { prepared.close() }
            cleanupBestEffort { material.close() }
            cleanupBestEffort { reservation.close() }
        }
        return result
    }

    /** Cancels the pending operation and removes its newly-created key if no record was committed. */
    @Synchronized
    override fun close() {
        if (finished) return
        finished = true
        cleanupBestEffort { prepared.close() }
        cleanupBestEffort { material.close() }
        try {
            if (!committed) keyProvider.deleteKey(profileId)
        } catch (_: Exception) {
            // An undeleted key is detected as a profile mismatch on the next create attempt.
        } finally {
            cleanupBestEffort { reservation.close() }
        }
    }
}

/** A pending, user-authenticated read of one stored profile material record. */
class PendingProfileRead internal constructor(
    private val prepared: PreparedAead,
    private val recordCiphertext: ByteArray,
) : AutoCloseable {
    val cryptoObject: BiometricPrompt.CryptoObject
        get() = prepared.cryptoObject

    private var finished = false

    @Synchronized
    fun finish(authenticatedCipher: Cipher): SecurityResult<SecretBytes> {
        if (finished) return failure(SecurityError.INVALID_OPERATION)
        finished = true

        val plaintext = when (val decrypted = try {
            prepared.finish(authenticatedCipher, recordCiphertext)
        } catch (_: Exception) {
            failure(SecurityError.CRYPTO_FAILURE)
        }) {
            is SecurityResult.Failure -> {
                recordCiphertext.fill(0)
                cleanupBestEffort { prepared.close() }
                return decrypted
            }
            is SecurityResult.Success -> decrypted.value
        }
        recordCiphertext.fill(0)
        cleanupBestEffort { prepared.close() }
        return try {
            SecretBytes.copyOf(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    @Synchronized
    override fun close() {
        if (finished) return
        finished = true
        recordCiphertext.fill(0)
        cleanupBestEffort { prepared.close() }
    }

}

/**
 * Creates and loads one encrypted material record per profile. This class is synchronous; call
 * methods off the main thread because OS keystore and filesystem operations can block.
 */
class EncryptedProfileStore(
    private val records: AtomicProfileRecords,
    private val keyProvider: AeadKeyProvider,
) {
    /** Prepares a new profile without replacing an existing record or key. */
    fun prepareCreateNew(
        profileId: ProfileId,
        material: SecretBytes,
    ): SecurityResult<PendingProfileWrite> = synchronized(createLock) {
        when (val size = material.useBorrowed { it.size }) {
            is SecurityResult.Failure -> return@synchronized size
            is SecurityResult.Success -> if (size.value !in 1..MAX_PLAINTEXT_BYTES) {
                return@synchronized failure(SecurityError.SIZE_LIMIT_EXCEEDED)
            }
        }

        val reservation = when (val reserved = records.reserveCreate(profileId)) {
            is SecurityResult.Failure -> return@synchronized reserved
            is SecurityResult.Success -> reserved.value
        }
        var keyCreated = false
        var transferred = false
        var operation: PreparedAead? = null
        try {
            when (val existing = records.read(profileId)) {
                is SecurityResult.Failure -> return@synchronized existing
                is SecurityResult.Success -> {
                    existing.value?.fill(0)
                    if (existing.value != null) return@synchronized failure(SecurityError.ALREADY_EXISTS)
                }
            }

            when (val keyExists = keyProvider.containsKey(profileId)) {
                is SecurityResult.Failure -> return@synchronized keyExists
                is SecurityResult.Success -> if (keyExists.value) {
                    return@synchronized failure(SecurityError.PROFILE_MISMATCH)
                }
            }

            when (val created = keyProvider.createKey(profileId)) {
                is SecurityResult.Failure -> return@synchronized created
                is SecurityResult.Success -> keyCreated = true
            }

            val aad = profileAad(profileId)
            val prepared = try {
                keyProvider.prepareEncrypt(profileId, aad)
            } finally {
                aad.fill(0)
            }
            when (prepared) {
                is SecurityResult.Failure -> return@synchronized prepared
                is SecurityResult.Success -> operation = prepared.value
            }

            val initialized = checkNotNull(operation)
            if (initialized.iv.size != IV_BYTES) {
                return@synchronized failure(SecurityError.CRYPTO_FAILURE)
            }

            transferred = true
            SecurityResult.Success(
                PendingProfileWrite(
                    profileId,
                    material,
                    initialized,
                    records,
                    keyProvider,
                    reservation,
                ),
            )
        } catch (_: Exception) {
            failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            if (!transferred) {
                cleanupBestEffort { operation?.close() }
                cleanupBestEffort {
                    if (keyCreated) keyProvider.deleteKey(profileId)
                }
                cleanupBestEffort { reservation.close() }
            }
        }
    }

    /** Loads only an existing record and OS key. It never creates or replaces either. */
    fun prepareLoadExisting(profileId: ProfileId): SecurityResult<PendingProfileRead> = try {
        prepareLoadExistingInternal(profileId)
    } catch (_: Exception) {
        failure(SecurityError.CRYPTO_FAILURE)
    }

    private fun prepareLoadExistingInternal(profileId: ProfileId): SecurityResult<PendingProfileRead> {
        val stored = when (val read = try {
            records.read(profileId)
        } catch (_: Exception) {
            return failure(SecurityError.STORAGE_FAILURE)
        }) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        if (stored == null) {
            return when (val exists = try {
                keyProvider.containsKey(profileId)
            } catch (_: Exception) {
                return failure(SecurityError.BACKEND_UNAVAILABLE)
            }) {
                is SecurityResult.Failure -> exists
                is SecurityResult.Success -> if (exists.value) {
                    failure(SecurityError.PROFILE_MISMATCH)
                } else {
                    failure(SecurityError.NOT_FOUND)
                }
            }
        }

        val parsed = parseRecord(stored)
        if (parsed == null) {
            stored.fill(0)
            return failure(SecurityError.CORRUPT_RECORD)
        }

        when (val keyExists = try {
            keyProvider.containsKey(profileId)
        } catch (_: Exception) {
            stored.fill(0)
            parsed.iv.fill(0)
            parsed.ciphertext.fill(0)
            return failure(SecurityError.BACKEND_UNAVAILABLE)
        }) {
            is SecurityResult.Failure -> {
                stored.fill(0)
                parsed.iv.fill(0)
                parsed.ciphertext.fill(0)
                return keyExists
            }
            is SecurityResult.Success -> if (!keyExists.value) {
                stored.fill(0)
                parsed.iv.fill(0)
                parsed.ciphertext.fill(0)
                return failure(SecurityError.PROFILE_MISMATCH)
            }
        }

        val aad = profileAad(profileId)
        val ivForProvider = parsed.iv.copyOf()
        val prepared = try {
            keyProvider.prepareDecrypt(profileId, ivForProvider, aad)
        } catch (_: Exception) {
            failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            aad.fill(0)
            ivForProvider.fill(0)
            stored.fill(0)
        }
        return when (prepared) {
            is SecurityResult.Failure -> {
                parsed.iv.fill(0)
                parsed.ciphertext.fill(0)
                prepared
            }
            is SecurityResult.Success -> {
                val preparedIv = prepared.value.iv.copyOf()
                val sameIv = preparedIv.contentEquals(parsed.iv)
                preparedIv.fill(0)
                if (!sameIv) {
                    // A decrypt provider must retain exactly the IV used to initialize the cipher.
                    cleanupBestEffort { prepared.value.close() }
                    parsed.iv.fill(0)
                    parsed.ciphertext.fill(0)
                    failure(SecurityError.CRYPTO_FAILURE)
                } else {
                    parsed.iv.fill(0)
                    SecurityResult.Success(PendingProfileRead(prepared.value, parsed.ciphertext))
                }
            }
        }
    }

    companion object {
        const val MAX_RECORD_BYTES = 4 * 1024
        private const val RECORD_HEADER_BYTES = 4 + 1 + 12
        private const val TAG_BYTES = 16
        private const val IV_BYTES = 12
        const val MAX_PLAINTEXT_BYTES = MAX_RECORD_BYTES - RECORD_HEADER_BYTES - TAG_BYTES

        private val createLock = Any()
        private val recordMagic = byteArrayOf(0x4b, 0x50, 0x53, 0x52) // "KPSR"
        private val aadDomain = "org.kryptopass.android.profile-secret.v1\u0000"
            .toByteArray(Charsets.US_ASCII)

        private fun profileAad(profileId: ProfileId): ByteArray {
            val idBytes = profileId.canonicalBytes()
            return ByteArray(aadDomain.size + 1 + 2 + idBytes.size).also { result ->
                aadDomain.copyInto(result)
                var offset = aadDomain.size
                result[offset++] = 1 // envelope version
                result[offset++] = (idBytes.size ushr 8).toByte()
                result[offset++] = idBytes.size.toByte()
                idBytes.copyInto(result, offset)
                idBytes.fill(0)
            }
        }

        private fun parseRecord(record: ByteArray): ParsedRecord? {
            if (record.size !in (RECORD_HEADER_BYTES + TAG_BYTES + 1)..MAX_RECORD_BYTES) return null
            if (!record.copyOfRange(0, 4).contentEquals(recordMagic) || record[4] != 1.toByte()) return null
            return ParsedRecord(
                iv = record.copyOfRange(5, RECORD_HEADER_BYTES),
                ciphertext = record.copyOfRange(RECORD_HEADER_BYTES, record.size),
            )
        }

    }

    private data class ParsedRecord(val iv: ByteArray, val ciphertext: ByteArray)
}

private inline fun cleanupBestEffort(action: () -> Unit) {
    try {
        action()
    } catch (_: Exception) {
        // Cleanup must not prevent subsequent secret wiping or lease release.
    }
}

internal fun <T> flattenSecurityResult(
    result: SecurityResult<SecurityResult<T>>,
): SecurityResult<T> = when (result) {
    is SecurityResult.Failure -> result
    is SecurityResult.Success -> result.value
}

private fun encodeProfileRecord(iv: ByteArray, ciphertext: ByteArray): ByteArray? {
    val recordHeaderBytes = 4 + 1 + 12
    val tagBytes = 16
    if (iv.size != 12 ||
        ciphertext.size !in (tagBytes + 1)..(EncryptedProfileStore.MAX_RECORD_BYTES - recordHeaderBytes)
    ) {
        return null
    }
    return ByteArray(recordHeaderBytes + ciphertext.size).also { record ->
        record[0] = 0x4b
        record[1] = 0x50
        record[2] = 0x53
        record[3] = 0x52
        record[4] = 1
        iv.copyInto(record, 5)
        ciphertext.copyInto(record, recordHeaderBytes)
    }
}
