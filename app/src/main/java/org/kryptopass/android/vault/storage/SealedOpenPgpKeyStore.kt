package org.kryptopass.android.vault.storage

import android.content.Context
import android.os.Build
import androidx.biometric.BiometricPrompt
import org.kryptopass.android.security.AeadKeyProvider
import org.kryptopass.android.security.AndroidKeystoreAeadKeyProvider
import org.kryptopass.android.security.PreparedAead
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.security.failure
import java.security.MessageDigest
import javax.crypto.Cipher

/**
 * Selects the storage of an OpenPGP identity set. The first three values describe the original
 * single-identity file and Keystore alias, which are never renamed or rewritten by the multi-key
 * layout; the `ring*` values describe the additional sealed file that holds every identity once
 * a second one is added (see [OpenPgpKeyRing]).
 */
enum class OpenPgpKeyStoreProfile(
    internal val directoryName: String,
    internal val keyProfileId: ProfileId,
    internal val aadDomain: String,
    internal val ringDirectoryName: String,
    internal val ringKeyProfileId: ProfileId,
    internal val ringAadDomain: String,
) {
    NORMAL(
        "kryptopass-openpgp-v1",
        requireProfileId("openpgp-key-v1"),
        "org.kryptopass.android.openpgp-key.v1\u0000",
        "kryptopass-openpgp-keyring-v1",
        requireProfileId("openpgp-keyring-v1"),
        "org.kryptopass.android.openpgp-keyring.v1\u0000",
    ),
    SYNTHETIC_DEBUG(
        "kryptopass-openpgp-synthetic-debug-v1",
        requireProfileId("openpgp-synthetic-debug-key-v1"),
        "org.kryptopass.android.openpgp-synthetic-debug-key.v1\u0000",
        "kryptopass-openpgp-synthetic-debug-keyring-v1",
        requireProfileId("openpgp-synthetic-debug-keyring-v1"),
        "org.kryptopass.android.openpgp-synthetic-debug-keyring.v1\u0000",
    ),
}

private fun requireProfileId(value: String): ProfileId = when (val parsed = ProfileId.parse(value)) {
    is SecurityResult.Success -> parsed.value
    is SecurityResult.Failure -> error("Invalid built-in OpenPGP profile identifier")
}

/** Public OpenPGP identity metadata. The secret key is never exposed by this type. */
class StoredOpenPgpIdentity(
    publicCertificate: ByteArray,
    val fingerprint: String,
) {
    private val certificateBytes = publicCertificate.copyOf()

    /** Returns a defensive copy of the public certificate bytes. */
    val publicCertificate: ByteArray
        get() = certificateBytes.copyOf()

    override fun toString(): String =
        "StoredOpenPgpIdentity(fingerprint=<redacted>, publicCertificate=<redacted>)"
}

/**
 * Stores one imported OpenPGP secret-key block under Android Keystore AES-256-GCM. Each import
 * and unlock is finalized only by the exact biometric cipher exposed through [BiometricPrompt].
 * Calls are synchronous and should run off the main thread.
 */
class SealedOpenPgpKeyStore(
    context: Context,
    private val keyProvider: AeadKeyProvider = AndroidKeystoreAeadKeyProvider(),
    private val storageProfile: OpenPgpKeyStoreProfile = OpenPgpKeyStoreProfile.NORMAL,
) {
    private val file = AndroidAtomicOpenPgpIdentityFile(context.applicationContext, storageProfile.directoryName)
    private val keyProfileId = storageProfile.keyProfileId

    /** Reads public metadata without biometric authentication. A missing identity returns null. */
    fun readIdentity(): SecurityResult<StoredOpenPgpIdentity?> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        val stored = when (val read = try {
            file.read()
        } catch (_: Exception) {
            return failure(SecurityError.STORAGE_FAILURE)
        }) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        if (stored == null) {
            return when (val keyExists = try {
                keyProvider.containsKey(keyProfileId)
            } catch (_: Exception) {
                return failure(SecurityError.BACKEND_UNAVAILABLE)
            }) {
                is SecurityResult.Failure -> keyExists
                is SecurityResult.Success -> if (keyExists.value) {
                    failure(SecurityError.PROFILE_MISMATCH)
                } else {
                    SecurityResult.Success(null)
                }
            }
        }

        val parsed = try {
            parseEnvelope(stored)
        } finally {
            stored.fill(0)
        } ?: return failure(SecurityError.CORRUPT_RECORD)

        val keyExists = try {
            keyProvider.containsKey(keyProfileId)
        } catch (_: Exception) {
            parsed.clear()
            return failure(SecurityError.BACKEND_UNAVAILABLE)
        }
        when (keyExists) {
            is SecurityResult.Failure -> {
                parsed.clear()
                return keyExists
            }
            is SecurityResult.Success -> if (!keyExists.value) {
                parsed.clear()
                return failure(SecurityError.PROFILE_MISMATCH)
            }
        }

        return try {
            SecurityResult.Success(StoredOpenPgpIdentity(parsed.publicCertificate, parsed.fingerprint))
        } finally {
            parsed.clear()
        }
    }

    /** True while an interrupted "remove from this phone" may have left an alias without a record. */
    internal fun removalPending(): Boolean = file.removalMarked()

    /**
     * First step of removal: marks it, then deletes the record (never the alias first), so a crash
     * leaves either the intact record or a marked orphan alias that [finishInterruptedRemoval] cleans.
     */
    internal fun beginRemoval(): SecurityResult<Unit> {
        when (val marked = file.markRemoval()) {
            is SecurityResult.Failure -> return marked
            is SecurityResult.Success -> Unit
        }
        return file.deleteRecord()
    }

    /** Deletes the alias of a record that is already gone, then clears the marker. */
    internal fun finishInterruptedRemoval(): SecurityResult<Unit> {
        when (val read = file.read()) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> if (read.value != null) {
                read.value?.fill(0)
                return failure(SecurityError.INVALID_OPERATION)
            }
        }
        when (val deleted = try {
            keyProvider.deleteKey(keyProfileId)
        } catch (_: Exception) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        }) {
            is SecurityResult.Failure -> return deleted
            is SecurityResult.Success -> Unit
        }
        file.clearRemovalMark()
        return SecurityResult.Success(Unit)
    }

    /** Clears a stale marker once the record is known to exist again. */
    internal fun abandonRemovalMark() = file.clearRemovalMark()

    /**
     * Prepares first import only. The OpenPGP engine must validate the certificate/private-key
     * relationship before calling this method. A successful result owns a private copy of the
     * supplied key material until [PendingOpenPgpKeyWrite.finish] or cancellation.
     */
    fun prepareImport(
        protectedSecretKey: ByteArray,
        publicCertificate: ByteArray,
        fingerprint: String,
    ): SecurityResult<PendingOpenPgpKeyWrite> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        val canonicalFingerprint = canonicalFingerprint(fingerprint)
            ?: return failure(SecurityError.PROFILE_MISMATCH)
        if (protectedSecretKey.isEmpty() || protectedSecretKey.size > MAX_SECRET_KEY_BYTES ||
            publicCertificate.isEmpty() || publicCertificate.size > MAX_CERTIFICATE_BYTES
        ) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }

        val ownedKey = WipedBytes(protectedSecretKey.copyOf())
        val ownedCertificate = publicCertificate.copyOf()
        val reservation = when (val result = try {
            file.reserveCreate()
        } catch (_: Exception) {
            failure(SecurityError.STORAGE_FAILURE)
        }) {
            is SecurityResult.Failure -> {
                ownedKey.close()
                ownedCertificate.fill(0)
                return result
            }
            is SecurityResult.Success -> result.value
        }

        var keyCreated = false
        var transferred = false
        var prepared: PreparedAead? = null
        try {
            when (val existing = file.read()) {
                is SecurityResult.Failure -> return existing
                is SecurityResult.Success -> {
                    val record = existing.value
                    if (record != null) {
                        val structurallyValid = try {
                            parseEnvelope(record)?.also { it.clear() } != null
                        } finally {
                            record.fill(0)
                        }
                        if (!structurallyValid) return failure(SecurityError.CORRUPT_RECORD)
                        return when (val aliasExists = keyProvider.containsKey(keyProfileId)) {
                            is SecurityResult.Failure -> aliasExists
                            is SecurityResult.Success -> if (aliasExists.value) {
                                failure(SecurityError.ALREADY_EXISTS)
                            } else {
                                failure(SecurityError.PROFILE_MISMATCH)
                            }
                        }
                    }
                }
            }

            when (val aliasExists = keyProvider.containsKey(keyProfileId)) {
                is SecurityResult.Failure -> return aliasExists
                is SecurityResult.Success -> if (aliasExists.value) {
                    return failure(SecurityError.PROFILE_MISMATCH)
                }
            }

            when (val created = keyProvider.createKey(keyProfileId)) {
                is SecurityResult.Failure -> return created
                is SecurityResult.Success -> keyCreated = true
            }

            val aad = openPgpKeyAad(canonicalFingerprint, ownedCertificate)
            val initialized = try {
                keyProvider.prepareEncrypt(keyProfileId, aad)
            } finally {
                aad.fill(0)
            }
            when (initialized) {
                is SecurityResult.Failure -> return initialized
                is SecurityResult.Success -> prepared = initialized.value
            }
            val operation = checkNotNull(prepared)
            val iv = operation.iv
            val validIv = iv.size == IV_BYTES
            iv.fill(0)
            if (!validIv) return failure(SecurityError.CRYPTO_FAILURE)

            transferred = true
            return SecurityResult.Success(
                PendingOpenPgpKeyWrite(
                    file = file,
                    keyProvider = keyProvider,
                    keyProfileId = keyProfileId,
                    secretKey = ownedKey,
                    publicCertificate = ownedCertificate,
                    fingerprint = canonicalFingerprint,
                    prepared = operation,
                    reservation = reservation,
                ),
            )
        } catch (_: Exception) {
            return failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            if (!transferred) {
                cleanupBestEffort { prepared?.close() }
                ownedKey.close()
                ownedCertificate.fill(0)
                if (keyCreated) cleanupBestEffort { keyProvider.deleteKey(keyProfileId) }
                cleanupBestEffort { reservation.close() }
            }
        }
    }

    /**
     * Prepares replacing the stored key by a new version of the same identity, such as a key
     * edited by keyring-core. The fingerprint must equal the stored one; the Keystore alias is
     * reused and never deleted. Finalized only by the biometric cipher of this operation.
     */
    fun prepareReplace(
        protectedSecretKey: ByteArray,
        publicCertificate: ByteArray,
        fingerprint: String,
    ): SecurityResult<PendingOpenPgpKeyWrite> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        val canonicalFingerprint = canonicalFingerprint(fingerprint)
            ?: return failure(SecurityError.PROFILE_MISMATCH)
        if (protectedSecretKey.isEmpty() || protectedSecretKey.size > MAX_SECRET_KEY_BYTES ||
            publicCertificate.isEmpty() || publicCertificate.size > MAX_CERTIFICATE_BYTES
        ) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        val stored = when (val read = try {
            file.read()
        } catch (_: Exception) {
            return failure(SecurityError.STORAGE_FAILURE)
        }) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value ?: return failure(SecurityError.NOT_FOUND)
        }
        val parsed = try {
            parseEnvelope(stored)
        } finally {
            stored.fill(0)
        } ?: return failure(SecurityError.CORRUPT_RECORD)
        val sameIdentity = parsed.fingerprint == canonicalFingerprint
        parsed.clear()
        if (!sameIdentity) {
            android.util.Log.w("KryptoPassVaultStore", "Sealed replace refused: different identity")
            return failure(SecurityError.PROFILE_MISMATCH)
        }
        when (val aliasExists = keyProvider.containsKey(keyProfileId)) {
            is SecurityResult.Failure -> return aliasExists
            is SecurityResult.Success -> if (!aliasExists.value) return failure(SecurityError.PROFILE_MISMATCH)
        }

        val ownedKey = WipedBytes(protectedSecretKey.copyOf())
        val ownedCertificate = publicCertificate.copyOf()
        var transferred = false
        var prepared: PreparedAead? = null
        try {
            val aad = openPgpKeyAad(canonicalFingerprint, ownedCertificate)
            val initialized = try {
                keyProvider.prepareEncrypt(keyProfileId, aad)
            } finally {
                aad.fill(0)
            }
            when (initialized) {
                is SecurityResult.Failure -> return initialized
                is SecurityResult.Success -> prepared = initialized.value
            }
            val operation = checkNotNull(prepared)
            val iv = operation.iv
            val validIv = iv.size == IV_BYTES
            iv.fill(0)
            if (!validIv) return failure(SecurityError.CRYPTO_FAILURE)
            transferred = true
            return SecurityResult.Success(
                PendingOpenPgpKeyWrite(
                    file = file,
                    keyProvider = keyProvider,
                    keyProfileId = keyProfileId,
                    secretKey = ownedKey,
                    publicCertificate = ownedCertificate,
                    fingerprint = canonicalFingerprint,
                    prepared = operation,
                    reservation = null,
                ),
            )
        } catch (_: Exception) {
            return failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            if (!transferred) {
                cleanupBestEffort { prepared?.close() }
                ownedKey.close()
                ownedCertificate.fill(0)
            }
        }
    }

    /**
     * Prepares biometric-authenticated unlock for the expected canonical full fingerprint
     * (uppercase hexadecimal, 40 or 64 characters).
     */
    fun prepareUnlock(expectedFingerprint: String): SecurityResult<PendingOpenPgpKeyRead> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        val expected = canonicalFingerprint(expectedFingerprint)
            ?: return failure(SecurityError.PROFILE_MISMATCH)
        val stored = when (val read = try {
            file.read()
        } catch (_: Exception) {
            return failure(SecurityError.STORAGE_FAILURE)
        }) {
            is SecurityResult.Failure -> return read
            is SecurityResult.Success -> read.value
        }
        if (stored == null) {
            return when (val aliasExists = try {
                keyProvider.containsKey(keyProfileId)
            } catch (_: Exception) {
                return failure(SecurityError.BACKEND_UNAVAILABLE)
            }) {
                is SecurityResult.Failure -> aliasExists
                is SecurityResult.Success -> if (aliasExists.value) {
                    failure(SecurityError.PROFILE_MISMATCH)
                } else {
                    failure(SecurityError.NOT_FOUND)
                }
            }
        }

        val parsed = try {
            parseEnvelope(stored)
        } finally {
            stored.fill(0)
        } ?: return failure(SecurityError.CORRUPT_RECORD)
        if (parsed.fingerprint != expected) {
            parsed.clear()
            return failure(SecurityError.PROFILE_MISMATCH)
        }

        when (val aliasExists = try {
            keyProvider.containsKey(keyProfileId)
        } catch (_: Exception) {
            parsed.clear()
            return failure(SecurityError.BACKEND_UNAVAILABLE)
        }) {
            is SecurityResult.Failure -> {
                parsed.clear()
                return aliasExists
            }
            is SecurityResult.Success -> if (!aliasExists.value) {
                parsed.clear()
                return failure(SecurityError.PROFILE_MISMATCH)
            }
        }

        val aad = openPgpKeyAad(parsed.fingerprint, parsed.publicCertificate)
        val iv = parsed.iv.copyOf()
        val initialized = try {
            keyProvider.prepareDecrypt(keyProfileId, iv, aad)
        } catch (_: Exception) {
            failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            aad.fill(0)
            iv.fill(0)
        }
        return when (initialized) {
            is SecurityResult.Failure -> {
                parsed.clear()
                initialized
            }
            is SecurityResult.Success -> {
                val operation = initialized.value
                val preparedIv = try {
                    operation.iv
                } catch (_: Exception) {
                    cleanupBestEffort { operation.close() }
                    parsed.clear()
                    return failure(SecurityError.CRYPTO_FAILURE)
                }
                val sameIv = preparedIv.contentEquals(parsed.iv)
                preparedIv.fill(0)
                if (!sameIv) {
                    cleanupBestEffort { operation.close() }
                    parsed.clear()
                    failure(SecurityError.CRYPTO_FAILURE)
                } else {
                    val pendingCiphertext = parsed.ciphertext.copyOf()
                    parsed.clear()
                    SecurityResult.Success(PendingOpenPgpKeyRead(operation, pendingCiphertext))
                }
            }
        }
    }

    private fun supportsSecureStorage(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1

    private fun openPgpKeyAad(fingerprint: String, certificate: ByteArray): ByteArray {
        val domain = storageProfile.aadDomain.toByteArray(Charsets.US_ASCII)
        val fingerprintBytes = fingerprint.toByteArray(Charsets.US_ASCII)
        val certificateHash = MessageDigest.getInstance("SHA-256").digest(certificate)
        try {
            return ByteArray(domain.size + 1 + 2 + fingerprintBytes.size + certificateHash.size).also { aad ->
                var offset = 0
                domain.copyInto(aad, offset)
                offset += domain.size
                aad[offset++] = 1
                aad[offset++] = (fingerprintBytes.size ushr 8).toByte()
                aad[offset++] = fingerprintBytes.size.toByte()
                fingerprintBytes.copyInto(aad, offset)
                offset += fingerprintBytes.size
                certificateHash.copyInto(aad, offset)
            }
        } finally {
            domain.fill(0)
            fingerprintBytes.fill(0)
            certificateHash.fill(0)
        }
    }

    companion object {
        private const val MAX_SECRET_KEY_BYTES = 1024 * 1024
        private const val MAX_CERTIFICATE_BYTES = 1024 * 1024
        private const val IV_BYTES = 12
        private const val GCM_TAG_BYTES = 16
        private const val ENVELOPE_HEADER_BYTES = 4 + 1 + 2 + 4 + IV_BYTES + 4
        private val ENVELOPE_MAGIC = byteArrayOf(0x4b, 0x50, 0x4f, 0x4b) // "KPOK"
        private fun canonicalFingerprint(value: String): String? {
            if (value.length != 40 && value.length != 64) return null
            if (value.any { it !in '0'..'9' && it !in 'A'..'F' }) return null
            return value
        }

        internal fun encodeEnvelope(
            fingerprint: String,
            certificate: ByteArray,
            iv: ByteArray,
            ciphertext: ByteArray,
        ): ByteArray? {
            val fingerprintBytes = fingerprint.toByteArray(Charsets.US_ASCII)
            try {
                val maxCiphertext = MAX_SECRET_KEY_BYTES + GCM_TAG_BYTES
                val totalSize = ENVELOPE_HEADER_BYTES.toLong() + fingerprintBytes.size +
                    certificate.size + ciphertext.size
                if (fingerprintBytes.size !in setOf(40, 64) ||
                    certificate.isEmpty() || certificate.size > MAX_CERTIFICATE_BYTES ||
                    iv.size != IV_BYTES || ciphertext.size !in (GCM_TAG_BYTES + 1)..maxCiphertext ||
                    totalSize > MAX_ENVELOPE_BYTES
                ) {
                    return null
                }
                val envelope = ByteArray(totalSize.toInt())
                var offset = 0
                ENVELOPE_MAGIC.copyInto(envelope, offset)
                offset += ENVELOPE_MAGIC.size
                envelope[offset++] = ENVELOPE_VERSION.toByte()
                writeU16(envelope, offset, fingerprintBytes.size)
                offset += 2
                writeU32(envelope, offset, certificate.size)
                offset += 4
                iv.copyInto(envelope, offset)
                offset += IV_BYTES
                writeU32(envelope, offset, ciphertext.size)
                offset += 4
                fingerprintBytes.copyInto(envelope, offset)
                offset += fingerprintBytes.size
                certificate.copyInto(envelope, offset)
                offset += certificate.size
                ciphertext.copyInto(envelope, offset)
                return envelope
            } finally {
                fingerprintBytes.fill(0)
            }
        }

        private fun parseEnvelope(envelope: ByteArray): ParsedOpenPgpEnvelope? {
            if (envelope.size !in (ENVELOPE_HEADER_BYTES + 40 + 1 + GCM_TAG_BYTES + 1)..MAX_ENVELOPE_BYTES) {
                return null
            }
            if (!envelope.copyOfRange(0, ENVELOPE_MAGIC.size).contentEquals(ENVELOPE_MAGIC) ||
                envelope[4] != ENVELOPE_VERSION.toByte()
            ) {
                return null
            }
            val fingerprintLength = readU16(envelope, 5)
            val certificateLength = readU32(envelope, 7)
            val ivStart = 11
            val ciphertextLengthOffset = ivStart + IV_BYTES
            val ciphertextLength = readU32(envelope, ciphertextLengthOffset)
            if (fingerprintLength != 40 && fingerprintLength != 64) return null
            if (certificateLength !in 1..MAX_CERTIFICATE_BYTES.toLong() ||
                ciphertextLength !in (GCM_TAG_BYTES + 1).toLong()..(MAX_SECRET_KEY_BYTES + GCM_TAG_BYTES).toLong()
            ) {
                return null
            }
            val expectedSize = ENVELOPE_HEADER_BYTES.toLong() + fingerprintLength +
                certificateLength + ciphertextLength
            if (expectedSize != envelope.size.toLong()) return null

            val fingerprintStart = ENVELOPE_HEADER_BYTES
            val certificateStart = fingerprintStart + fingerprintLength
            val ciphertextStart = certificateStart + certificateLength.toInt()
            val fingerprintBytes = envelope.copyOfRange(fingerprintStart, certificateStart)
            val fingerprint = try {
                String(fingerprintBytes, Charsets.US_ASCII)
            } finally {
                fingerprintBytes.fill(0)
            }
            if (canonicalFingerprint(fingerprint) == null) return null
            return ParsedOpenPgpEnvelope(
                fingerprint = fingerprint,
                publicCertificate = envelope.copyOfRange(certificateStart, ciphertextStart),
                iv = envelope.copyOfRange(ivStart, ivStart + IV_BYTES),
                ciphertext = envelope.copyOfRange(ciphertextStart, envelope.size),
            )
        }

        private fun readU16(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        private fun writeU16(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 8).toByte()
            bytes[offset + 1] = value.toByte()
        }

        private fun readU32(bytes: ByteArray, offset: Int): Long =
            ((bytes[offset].toLong() and 0xff) shl 24) or
                ((bytes[offset + 1].toLong() and 0xff) shl 16) or
                ((bytes[offset + 2].toLong() and 0xff) shl 8) or
                (bytes[offset + 3].toLong() and 0xff)

        private fun writeU32(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 24).toByte()
            bytes[offset + 1] = (value ushr 16).toByte()
            bytes[offset + 2] = (value ushr 8).toByte()
            bytes[offset + 3] = value.toByte()
        }

        private const val ENVELOPE_VERSION = 1
        private const val MAX_ENVELOPE_BYTES = ENVELOPE_HEADER_BYTES + 64 + MAX_CERTIFICATE_BYTES +
            MAX_SECRET_KEY_BYTES + GCM_TAG_BYTES
    }
}

/** Owns secret bytes passed from a validated import until finalization or cancellation. */
class PendingOpenPgpKeyWrite internal constructor(
    private val file: AndroidAtomicOpenPgpIdentityFile,
    private val keyProvider: AeadKeyProvider,
    private val keyProfileId: ProfileId,
    private val secretKey: WipedBytes,
    private val publicCertificate: ByteArray,
    private val fingerprint: String,
    private val prepared: PreparedAead,
    /** Null when replacing an existing identity: the record and its alias already exist. */
    private val reservation: OpenPgpIdentityCreationReservation?,
) : PendingKeyRingWrite {
    private val replacing = reservation == null

    override val cryptoObject: BiometricPrompt.CryptoObject
        get() = prepared.cryptoObject

    private var finished = false

    @Synchronized
    override fun finish(authenticatedCipher: Cipher): SecurityResult<Unit> {
        if (finished) return failure(SecurityError.INVALID_OPERATION)
        finished = true
        var storageAttempted = false
        var preserveKey = false
        val result = try {
            when (val encrypted = secretKey.useBorrowed { bytes ->
                prepared.finish(authenticatedCipher, bytes)
            }) {
                is SecurityResult.Failure -> {
                    android.util.Log.w("KryptoPassVaultStore", "Sealed write: AEAD encryption failed code=${encrypted.code}")
                    encrypted
                }
                is SecurityResult.Success -> {
                    val ciphertext = encrypted.value
                    val iv = try {
                        prepared.iv
                    } catch (_: Exception) {
                        ciphertext.fill(0)
                        null
                    }
                    if (iv == null) {
                        android.util.Log.w("KryptoPassVaultStore", "Sealed write: IV unavailable")
                        failure(SecurityError.CRYPTO_FAILURE)
                    } else {
                        try {
                            val envelope = SealedOpenPgpKeyStore.encodeEnvelope(
                                fingerprint,
                                publicCertificate,
                                iv,
                                ciphertext,
                            )
                            if (envelope == null) {
                                android.util.Log.w("KryptoPassVaultStore", "Sealed write: envelope encoding rejected the sizes")
                                failure(SecurityError.CRYPTO_FAILURE)
                            } else {
                                try {
                                    storageAttempted = true
                                    (if (replacing) file.replaceAtomically(envelope) else file.createAtomically(envelope)).also { stored ->
                                        if (stored is SecurityResult.Failure) {
                                            android.util.Log.w("KryptoPassVaultStore", "Sealed write: atomic file create failed code=${stored.code}")
                                        }
                                    }
                                } finally {
                                    envelope.fill(0)
                                }
                            }
                        } finally {
                            iv.fill(0)
                            ciphertext.fill(0)
                        }
                    }
                }
            }
        } catch (error: Exception) {
            android.util.Log.w("KryptoPassVaultStore", "Sealed write: unexpected failure", error)
            failure(SecurityError.CRYPTO_FAILURE)
        }

        try {
            if (result is SecurityResult.Success<*> || replacing) {
                // A replacement reuses the alias that seals the current record; never delete it.
                preserveKey = true
            } else if (storageAttempted) {
                // AtomicFile can report failure after a rename/fsync boundary. If storage state is
                // uncertain, retain the alias so a committed record is never orphaned.
                preserveKey = when (val state = try {
                    file.read()
                } catch (_: Exception) {
                    failure(SecurityError.STORAGE_FAILURE)
                }) {
                    is SecurityResult.Failure -> true
                    is SecurityResult.Success -> {
                        val persisted = state.value
                        persisted?.fill(0)
                        persisted != null
                    }
                }
            }
            if (!preserveKey) cleanupBestEffort { keyProvider.deleteKey(keyProfileId) }
        } finally {
            cleanup()
        }
        return result
    }

    /** Cancels an unfinished first import and removes only its newly-created Keystore alias. */
    @Synchronized
    override fun close() {
        if (finished) return
        finished = true
        try {
            if (!replacing) cleanupBestEffort { keyProvider.deleteKey(keyProfileId) }
        } finally {
            cleanup()
        }
    }

    override fun toString(): String = "PendingOpenPgpKeyWrite(<redacted>)"

    private fun cleanup() {
        cleanupBestEffort { prepared.close() }
        secretKey.close()
        publicCertificate.fill(0)
        cleanupBestEffort { reservation?.close() }
    }
}

/** Holds the authenticated ciphertext until the biometric callback finalizes the operation. */
class PendingOpenPgpKeyRead internal constructor(
    private val prepared: PreparedAead,
    private val ciphertext: ByteArray,
) : AutoCloseable {
    val cryptoObject: BiometricPrompt.CryptoObject
        get() = prepared.cryptoObject

    private var finished = false

    /** The returned protected PGP block is caller-owned; wipe it after use. */
    @Synchronized
    fun finish(authenticatedCipher: Cipher): SecurityResult<ByteArray> {
        if (finished) return failure(SecurityError.INVALID_OPERATION)
        finished = true
        val result = try {
            prepared.finish(authenticatedCipher, ciphertext)
        } catch (_: Exception) {
            failure(SecurityError.CRYPTO_FAILURE)
        } finally {
            ciphertext.fill(0)
            cleanupBestEffort { prepared.close() }
        }
        if (result is SecurityResult.Success && result.value.isEmpty()) {
            result.value.fill(0)
            return failure(SecurityError.CORRUPT_RECORD)
        }
        return result
    }

    @Synchronized
    override fun close() {
        if (finished) return
        finished = true
        ciphertext.fill(0)
        cleanupBestEffort { prepared.close() }
    }

    override fun toString(): String = "PendingOpenPgpKeyRead(<redacted>)"
}

/** Redacted toString wrapper for one owned secret block. */
internal class WipedBytes(private var bytes: ByteArray?) : AutoCloseable {
    @Synchronized
    fun <T> useBorrowed(block: (ByteArray) -> SecurityResult<T>): SecurityResult<T> {
        val current = bytes ?: return failure(SecurityError.CLOSED)
        return block(current)
    }

    @Synchronized
    override fun close() {
        bytes?.fill(0)
        bytes = null
    }

    override fun toString(): String = "WipedBytes(<redacted>)"
}

private class ParsedOpenPgpEnvelope(
    val fingerprint: String,
    val publicCertificate: ByteArray,
    val iv: ByteArray,
    val ciphertext: ByteArray,
) {
    fun clear() {
        publicCertificate.fill(0)
        iv.fill(0)
        ciphertext.fill(0)
    }
}

private fun cleanupBestEffort(action: () -> Unit) {
    try {
        action()
    } catch (_: Exception) {
        // Cleanup must not prevent later wiping or reservation release.
    }
}
