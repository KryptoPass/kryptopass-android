package org.kryptopass.openpgp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import org.bouncycastle.openpgp.api.EncryptedDataPacketType
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism
import org.kryptopass.keystore.KeyFormat
import org.kryptopass.keystore.MAX_CAUSE_DEPTH
import org.kryptopass.keystore.OpenKey
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.classifyFailure
import org.kryptopass.keystore.rethrowFatal
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.CompressionAlgorithm
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.decryption_verification.DecryptionStream
import org.pgpainless.decryption_verification.MissingKeyPassphraseStrategy
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.key.protection.SecretKeyRingProtector

/** A public certificate to encrypt to, with the primary fingerprint it must have. */
class OpenPgpRecipient(val certificate: ByteArray, val fingerprint: String) {
    override fun toString(): String = "OpenPgpRecipient(<redacted>)"
}

/**
 * Encrypts to certificates and decrypts with a key that is already open. A plaintext is only returned after the
 * library has read the whole message and closed it, which is when its integrity is checked.
 */
internal class Messages(private val format: KeyFormat = KeyFormat()) {
    private val api = format.api

    /** Encrypt to a pinned public certificate using AES-256 and an integrity-protected v1 packet. */
    fun encrypt(
        plaintext: ByteArray,
        recipientCertificate: ByteArray,
        expectedFingerprint: String,
    ): ByteArray = encrypt(plaintext, listOf(OpenPgpRecipient(recipientCertificate, expectedFingerprint)))

    /** Encrypts for exactly [recipients], each checked against its expected fingerprint. */
    fun encrypt(plaintext: ByteArray, recipients: List<OpenPgpRecipient>): ByteArray =
        encryptBounded(plaintext, recipients, MAX_PLAINTEXT_BYTES, MAX_CIPHERTEXT_BYTES)

    /** For a backup of the vault or a pack of icons, which can be much larger than an item. */
    fun encryptLarge(plaintext: ByteArray, recipients: List<OpenPgpRecipient>): ByteArray =
        encryptBounded(plaintext, recipients, MAX_LARGE_PLAINTEXT_BYTES, MAX_LARGE_CIPHERTEXT_BYTES)

    private fun encryptBounded(plaintext: ByteArray, recipients: List<OpenPgpRecipient>, maxPlaintext: Int, maxCiphertext: Int): ByteArray {
        if (plaintext.size > maxPlaintext) {
            throw OpenPgpException(OpenPgpErrorCode.PLAINTEXT_TOO_LARGE)
        }
        if (recipients.isEmpty()) throw OpenPgpException(OpenPgpErrorCode.RECIPIENT_NOT_ENCRYPTION_CAPABLE)
        val certificates = recipients.map { wanted ->
            val recipient = format.parsePublicCertificate(wanted.certificate)
            val info = format.validateSupportedCertificate(recipient)
            val expected = format.normalizeFingerprint(wanted.fingerprint)
            val actual = info.fingerprint.fingerprint.uppercase(Locale.ROOT)
            if (expected != actual) {
                throw OpenPgpException(OpenPgpErrorCode.FINGERPRINT_MISMATCH)
            }
            if (!info.isUsableForEncryption) {
                throw OpenPgpException(OpenPgpErrorCode.RECIPIENT_NOT_ENCRYPTION_CAPABLE)
            }
            recipient
        }

        val plaintextCopy = plaintext.copyOf()
        val output = WipingBoundedBuffer(maxCiphertext)
        var encryptionStream: OutputStream? = null
        return try {
            val encryptionOptions = EncryptionOptions.get(api)
            certificates.forEach { encryptionOptions.addRecipient(it) }
            encryptionOptions.overrideEncryptionMechanism(
                MessageEncryptionMechanism.integrityProtected(SymmetricKeyAlgorithm.AES_256.algorithmId),
            )
            val producerOptions =
                ProducerOptions.encrypt(encryptionOptions)
                    .setAsciiArmor(false)
                    .overrideCompressionAlgorithm(CompressionAlgorithm.UNCOMPRESSED)
            encryptionStream = api.generateMessage().onOutputStream(output).withOptions(producerOptions)
            encryptionStream.write(plaintextCopy)
            encryptionStream.close()
            encryptionStream = null
            if (output.exceededLimit) {
                throw OpenPgpException(OpenPgpErrorCode.OUTPUT_TOO_LARGE)
            }
            output.copyResult()
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            if (failure is OpenPgpException) throw failure
            if (output.exceededLimit) {
                throw OpenPgpException(OpenPgpErrorCode.OUTPUT_TOO_LARGE)
            }
            throw OpenPgpException(classifyFailure(failure, OpenPgpErrorCode.ENCRYPTION_FAILED))
        } finally {
            try {
                encryptionStream?.close()
            } catch (_: Throwable) {
                // The original failure is returned without provider details.
            }
            plaintextCopy.fill(0)
            output.wipe()
        }
    }

    /**
     * Decrypt only encrypted messages for this unlocked key. PGPainless must drain and close the
     * stream successfully before the plaintext array is made visible to the caller.
     */
    fun decrypt(ciphertext: ByteArray, key: OpenKey): ByteArray =
        decryptBounded(ciphertext, key, MAX_PLAINTEXT_BYTES, MAX_CIPHERTEXT_BYTES)

    /** Opens one of [encryptLarge] only after the OpenPGP integrity check succeeds. */
    fun decryptLarge(ciphertext: ByteArray, key: OpenKey): ByteArray =
        decryptBounded(ciphertext, key, MAX_LARGE_PLAINTEXT_BYTES, MAX_LARGE_CIPHERTEXT_BYTES)

    private fun decryptBounded(ciphertext: ByteArray, key: OpenKey, maxPlaintext: Int, maxCiphertext: Int): ByteArray {
        if (ciphertext.size > maxCiphertext) {
            throw OpenPgpException(OpenPgpErrorCode.CIPHERTEXT_TOO_LARGE)
        }
        val ciphertextCopy = ciphertext.copyOf()
        val output = WipingBoundedBuffer(maxPlaintext)
        val transferBuffer = ByteArray(COPY_BUFFER_BYTES)
        return try {
            key.withOpenKey { openKey, expectedFingerprint ->
                var decryptionStream: DecryptionStream? = null
                try {
                    val options =
                        ConsumerOptions.get(api)
                            .addDecryptionKey(openKey, SecretKeyRingProtector.unprotectedKeys())
                            .setMissingKeyPassphraseStrategy(
                                MissingKeyPassphraseStrategy.THROW_EXCEPTION,
                            )
                            .setVerifyIntendedRecipients(true)
                    @Suppress("DEPRECATION")
                    options.setIgnoreMDCErrors(false)

                    decryptionStream =
                        api.processMessage()
                            .onInputStream(ByteArrayInputStream(ciphertextCopy))
                            .withOptions(options)
                    while (true) {
                        val count = decryptionStream.read(transferBuffer)
                        if (count < 0) break
                        if (count == 0) continue
                        output.write(transferBuffer, 0, count)
                    }
                    decryptionStream.close()
                    val metadata = decryptionStream.metadata
                    verifyDecryptionMetadata(metadata, expectedFingerprint)
                    if (output.exceededLimit) {
                        throw OpenPgpException(OpenPgpErrorCode.OUTPUT_TOO_LARGE)
                    }
                    output.copyResult()
                } catch (failure: Throwable) {
                    rethrowFatal(failure)
                    if (failure is OpenPgpException) throw failure
                    if (output.exceededLimit) {
                        throw OpenPgpException(OpenPgpErrorCode.OUTPUT_TOO_LARGE)
                    }
                    val locked = key.locked().map { it.keyID }.toSet()
                    if (locked.isNotEmpty() && recipients(ciphertextCopy).orEmpty().any { it in locked }) {
                        throw OpenPgpException(OpenPgpErrorCode.SUBKEY_LOCKED)
                    }
                    throw OpenPgpException(classifyDecryptionFailure(failure))
                } finally {
                    try {
                        decryptionStream?.close()
                    } catch (_: Throwable) {
                        // Do not replace the sanitized error with a provider exception.
                    }
                }
            }
        } finally {
            ciphertextCopy.fill(0)
            transferBuffer.fill(0)
            output.wipe()
        }
    }

    private fun verifyDecryptionMetadata(
        metadata: org.pgpainless.decryption_verification.MessageMetadata,
        expectedFingerprint: String,
    ) {
        val mechanisms = metadata.encryptionMechanisms.asSequence().toList()
        if (!metadata.isEncrypted || mechanisms.isEmpty()) {
            throw OpenPgpException(OpenPgpErrorCode.CIPHERTEXT_NOT_ENCRYPTED)
        }
        if (
            mechanisms.any {
                it.mode != EncryptedDataPacketType.SEIPDv1 &&
                    it.mode != EncryptedDataPacketType.SEIPDv2
            }
        ) {
            throw OpenPgpException(OpenPgpErrorCode.INTEGRITY_FAILURE)
        }
        if (
            mechanisms.any {
                it.symmetricKeyAlgorithm !in ALLOWED_SYMMETRIC_ALGORITHMS
            }
        ) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_ALGORITHM)
        }
        val decryptionKey = metadata.decryptionKey
        if (decryptionKey == null) {
            throw OpenPgpException(OpenPgpErrorCode.WRONG_RECIPIENT)
        }
        val actualFingerprint =
            decryptionKey.certificateFingerprint.fingerprint.uppercase(Locale.ROOT)
        if (actualFingerprint != expectedFingerprint) {
            throw OpenPgpException(OpenPgpErrorCode.WRONG_RECIPIENT)
        }
    }

    /**
     * Key IDs the message is addressed to, read from its public-key encrypted session key packets
     * without any secret. Null when they cannot be known (hidden recipient, malformed, not encrypted).
     */
    fun recipients(ciphertext: ByteArray): Set<Long>? = try {
        val factory = org.bouncycastle.openpgp.PGPObjectFactory(
            org.bouncycastle.openpgp.PGPUtil.getDecoderStream(ByteArrayInputStream(ciphertext)),
            org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator(),
        )
        var list: org.bouncycastle.openpgp.PGPEncryptedDataList? = null
        var guard = 0
        while (list == null && guard++ < 4) {
            when (val obj = factory.nextObject()) {
                null -> break
                is org.bouncycastle.openpgp.PGPEncryptedDataList -> list = obj
            }
        }
        val ids = HashSet<Long>()
        var known = list != null
        list?.encryptedDataObjects?.forEach { data ->
            if (data is org.bouncycastle.openpgp.PGPPublicKeyEncryptedData) {
                val id = data.keyIdentifier
                if (id.isWildcard) known = false else ids += id.keyId
            }
        }
        if (known && ids.isNotEmpty()) ids else null
    } catch (_: Throwable) {
        null
    }

    private fun classifyDecryptionFailure(failure: Throwable): OpenPgpErrorCode {
        val classified = classifyFailure(failure, OpenPgpErrorCode.DECRYPTION_FAILED)
        if (classified != OpenPgpErrorCode.DECRYPTION_FAILED) return classified

        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth++ < MAX_CAUSE_DEPTH) {
            if (current is EOFException || current is IOException) {
                return OpenPgpErrorCode.INTEGRITY_FAILURE
            }
            current = current.cause
        }
        return classified
    }

    companion object {
        const val MAX_PLAINTEXT_BYTES: Int = 1024 * 1024
        const val MAX_CIPHERTEXT_BYTES: Int = 2 * 1024 * 1024
        const val MAX_LARGE_PLAINTEXT_BYTES: Int = 64 * 1024 * 1024
        const val MAX_LARGE_CIPHERTEXT_BYTES: Int = 128 * 1024 * 1024 + 256 * 1024
        private val ALLOWED_SYMMETRIC_ALGORITHMS = setOf(7, 8, 9)
    }
}

private const val COPY_BUFFER_BYTES = 8192

private class WipingBoundedBuffer(private val maxBytes: Int) :
    ByteArrayOutputStream(minOf(maxBytes, COPY_BUFFER_BYTES)) {
    var exceededLimit: Boolean = false
        private set

    override fun write(value: Int) {
        ensureCapacityFor(1)
        super.write(value)
    }

    override fun write(source: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || length > source.size - offset) {
            throw IndexOutOfBoundsException()
        }
        ensureCapacityFor(length)
        super.write(source, offset, length)
    }

    fun copyResult(): ByteArray = toByteArray()

    fun wipe() {
        buf.fill(0)
        reset()
    }

    private fun ensureCapacityFor(length: Int) {
        if (length > maxBytes - count) {
            exceededLimit = true
            throw IOException("OpenPGP output limit exceeded.")
        }
        val required = count + length
        if (required > buf.size) {
            val previous = buf
            buf = previous.copyOf(minOf(maxBytes, maxOf(required, previous.size * 2)))
            previous.fill(0)
        }
    }
}
