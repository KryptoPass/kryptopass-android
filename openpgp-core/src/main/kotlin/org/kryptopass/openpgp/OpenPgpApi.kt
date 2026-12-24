package org.kryptopass.openpgp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyPacket
import org.bouncycastle.bcpg.S2K
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.api.EncryptedDataPacketType
import org.bouncycastle.openpgp.api.MessageEncryptionMechanism
import org.bouncycastle.openpgp.api.OpenPGPCertificate
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.CompressionAlgorithm
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.algorithm.EncryptionPurpose
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.algorithm.RevocationState
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.bouncycastle.extensions.hasDummyS2K
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.decryption_verification.DecryptionStream
import org.pgpainless.decryption_verification.MissingKeyPassphraseStrategy
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.exception.KeyException
import org.pgpainless.exception.MalformedOpenPgpMessageException
import org.pgpainless.exception.MessageNotIntegrityProtectedException
import org.pgpainless.exception.MissingDecryptionMethodException
import org.pgpainless.exception.ModificationDetectionException
import org.pgpainless.exception.UnacceptableAlgorithmException
import org.pgpainless.exception.WrongPassphraseException
import org.pgpainless.key.info.KeyRingInfo
import org.pgpainless.key.protection.SecretKeyRingProtector
import org.pgpainless.signature.SignatureUtils
import org.pgpainless.util.Passphrase

/** Small UI-safe summary of one OpenPGP key or certificate. */
data class OpenPgpKeySummary(
    val fingerprint: String,
    val userIds: List<String>,
    val canEncrypt: Boolean,
    val hasSecretKey: Boolean,
    val isPassphraseProtected: Boolean,
) {
    override fun toString(): String =
        "OpenPgpKeySummary(fingerprint=$fingerprint, userIdCount=${userIds.size}, " +
            "canEncrypt=$canEncrypt, hasSecretKey=$hasSecretKey, " +
            "isPassphraseProtected=$isPassphraseProtected)"
}

/** Stable, sanitized failure categories for the OpenPGP boundary. */
enum class OpenPgpErrorCode(val safeMessage: String) {
    INVALID_INPUT("The OpenPGP input is invalid."),
    INPUT_TOO_LARGE("The OpenPGP input exceeds the supported size."),
    MALFORMED_KEY("The OpenPGP key could not be read."),
    PUBLIC_KEY_ONLY("A private OpenPGP key is required."),
    SECRET_KEY_NOT_ALLOWED("A public OpenPGP certificate is required."),
    MULTIPLE_KEYS("Exactly one OpenPGP key or certificate is required."),
    KEY_NOT_PROTECTED("The private key must be protected by a passphrase."),
    UNSUPPORTED_KEY("This OpenPGP key format or key type is not supported."),
    INVALID_FINGERPRINT("A full version 4 fingerprint is required."),
    FINGERPRINT_MISMATCH("The OpenPGP fingerprint does not match the selected key."),
    WRONG_PASSPHRASE("The OpenPGP passphrase is incorrect."),
    KEY_CLOSED("The unlocked OpenPGP key has been closed."),
    PLAINTEXT_TOO_LARGE("The plaintext exceeds the supported size."),
    CIPHERTEXT_TOO_LARGE("The ciphertext exceeds the supported size."),
    OUTPUT_TOO_LARGE("The OpenPGP output exceeds the supported size."),
    RECIPIENT_NOT_ENCRYPTION_CAPABLE("The recipient certificate cannot be used for encryption."),
    CIPHERTEXT_NOT_ENCRYPTED("The OpenPGP message is not encrypted."),
    WRONG_RECIPIENT("The selected key is not a recipient of this message."),
    INTEGRITY_FAILURE("The encrypted message failed integrity verification."),
    MALFORMED_CIPHERTEXT("The encrypted message is malformed or truncated."),
    UNSUPPORTED_ALGORITHM("The OpenPGP message uses an unsupported algorithm."),
    SIGNING_NOT_SUPPORTED("This OpenPGP key cannot sign."),
    SIGNING_FAILED("The OpenPGP signing operation failed."),
    ENCRYPTION_FAILED("The OpenPGP encryption operation failed."),
    DECRYPTION_FAILED("The OpenPGP decryption operation failed."),
}

/** A public certificate to encrypt to, with the primary fingerprint it must have. */
class OpenPgpRecipient(val certificate: ByteArray, val fingerprint: String) {
    override fun toString(): String = "OpenPgpRecipient(<redacted>)"
}

/** An OpenPGP operation failure with no provider details or key material in its message. */
class OpenPgpException(val code: OpenPgpErrorCode) : Exception(code.safeMessage) {
    override fun toString(): String = "OpenPgpException(code=$code)"
}

/**
 * Per-instance OpenPGP operations backed by PGPainless 2 and Bouncy Castle's lightweight API.
 *
 * Input is limited to one OpenPGP v4 RSA or common ECC key/certificate (Ed25519/ECDSA with ECDH
 * encryption subkeys). Decryption buffers plaintext until PGPainless has fully consumed and
 * closed its stream, which is when integrity checks complete.
 */
class OpenPgpEngine {
    private val api = PGPainless()

    /** Inspect exactly one protected private key before the caller requests a passphrase. */
    fun inspectPrivateKey(encodedKey: ByteArray): OpenPgpKeySummary {
        val privateKey = parsePrivateKey(encodedKey)
        val info = validatePrivateKey(privateKey)
        return createSummary(privateKey, info, isProtected = true)
    }

    /** Inspect exactly one public certificate without accepting secret-key packets. */
    fun inspectPublicCertificate(encodedCertificate: ByteArray): OpenPgpKeySummary {
        val certificate = parsePublicCertificate(encodedCertificate)
        val info = validateSupportedCertificate(certificate)
        return createSummary(certificate, info, isProtected = false)
    }

    /**
     * Key IDs (primary and subkeys) of one public certificate. Public data; empty when unparsable.
     */
    fun certificateKeyIds(encodedCertificate: ByteArray): Set<Long> = try {
        val ring = org.bouncycastle.openpgp.PGPPublicKeyRing(
            ByteArrayInputStream(encodedCertificate),
            org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator(),
        )
        ring.publicKeys.asSequence().map { it.keyID }.toSet()
    } catch (_: Throwable) {
        emptySet()
    }

    /** GnuPG identifiers derived locally from the primary key and every subkey. */
    fun certificateKeyGrips(encodedCertificate: ByteArray): Set<String> = runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
        val certificate = parsePublicCertificate(encodedCertificate)
        certificate.pgpPublicKeyRing.publicKeys.asSequence().map { keyGrip(it) }.toSet()
    }

    /** Only components actually opened by this passphrase may share its remembered value. */
    fun verifiedKeyGrips(encodedKey: ByteArray, passphrase: CharArray, expectedFingerprint: String): Set<String> {
        val key = parsePrivateKey(encodedKey)
        val info = validatePrivateKey(key)
        if (info.fingerprint.fingerprint.uppercase(Locale.ROOT) != normalizeFingerprint(expectedFingerprint)) {
            throw OpenPgpException(OpenPgpErrorCode.FINGERPRINT_MISMATCH)
        }
        val copy = passphrase.copyOf()
        try {
            val decryptor = org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyDecryptorBuilder(
                org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider(),
            ).build(copy)
            return key.pgpSecretKeyRing.secretKeys.asSequence().filter { !it.isPrivateKeyEmpty }.mapNotNull { secret ->
                try {
                    if (secret.extractPrivateKey(decryptor) != null) keyGrip(secret.publicKey) else null
                } catch (_: PGPException) { null }
            }.toSet()
        } finally { copy.fill('\u0000') }
    }

    private fun keyGrip(key: org.bouncycastle.openpgp.PGPPublicKey): String {
        Curve25519Keygrip.of(key)?.let { return it }
        val bcpg = key.publicKeyPacket.key
        // libgcrypt hashes the RSA modulus as a signed MPI: a 0x00 is prepended when its top bit
        // is set. Bouncy Castle hashes the unsigned bytes, which gives another keygrip than
        // gpg-agent sends. BigInteger.toByteArray() is exactly the signed form.
        if (bcpg is org.bouncycastle.bcpg.RSAPublicBCPGKey) {
            return java.security.MessageDigest.getInstance("SHA-1").digest(bcpg.modulus.toByteArray())
                .joinToString("") { "%02X".format(it) }
        }
        val digest = org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider()
            .get(org.bouncycastle.bcpg.HashAlgorithmTags.SHA1)
        return org.bouncycastle.gpg.KeyGripCalculator(digest).calculateKeygrip(bcpg)
            .joinToString("") { "%02X".format(it) }
    }

    /**
     * Key IDs the message is addressed to, read from its public-key encrypted session key packets
     * without any secret. Null when they cannot be known (hidden recipient, malformed, not encrypted).
     */
    fun messageRecipientKeyIds(ciphertext: ByteArray): Set<Long>? = try {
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

    /** Derive the public certificate bytes from exactly one supported protected private key. */
    fun derivePublicCertificate(encodedKey: ByteArray): ByteArray {
        val privateKey = parsePrivateKey(encodedKey)
        validatePrivateKey(privateKey)
        return runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
            val publicCertificate = privateKey.toCertificate().encoded
            if (publicCertificate.size > MAX_KEY_BYTES) {
                publicCertificate.fill(0)
                throw OpenPgpException(OpenPgpErrorCode.OUTPUT_TOO_LARGE)
            }
            publicCertificate
        }
    }

    /**
     * Open decryption components once, including historical subkeys and capable primary keys.
     * Current encryption keys must open with the entered passphrase. The closable memory session
     * never changes the protected input or retains the passphrase.
     */
    fun unlockPrivateKey(
        encodedKey: ByteArray,
        passphrase: CharArray,
        expectedFingerprint: String,
    ): UnlockedOpenPgpKey {
        val privateKey = parsePrivateKey(encodedKey)
        val info = validatePrivateKey(privateKey)
        val expected = normalizeFingerprint(expectedFingerprint)
        val actual = info.fingerprint.fingerprint.uppercase(Locale.ROOT)
        if (expected != actual) {
            throw OpenPgpException(OpenPgpErrorCode.FINGERPRINT_MISMATCH)
        }
        if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) {
            throw OpenPgpException(OpenPgpErrorCode.WRONG_PASSPHRASE)
        }

        val requiredEncryptionKeys = info.getEncryptionSubkeys(EncryptionPurpose.ANY)
            .map { it.keyIdentifier }.toSet()
        // Decryption also admits historical subkeys and encryption-capable primary keys.
        val usableSecretKeys = info.decryptionSubkeys.map { component ->
            privateKey.secretKeys[component.keyIdentifier]
                ?: throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        val matchResults = mutableListOf<Boolean>()
        var sessionRing = privateKey.pgpSecretKeyRing
        try {
            for (secretKey in usableSecretKeys) {
                val passphraseCopy = passphrase.copyOf()
                try {
                    val opened = try { secretKey.unlock(passphraseCopy) } catch (_: PGPException) { null }
                    if (secretKey.keyIdentifier in requiredEncryptionKeys) {
                        matchResults += (opened != null)
                    }
                    if (opened != null) {
                        // Keep only the usable decryption components open, without paying S2K
                        // again for every record. This ring is never serialized or persisted.
                        sessionRing = PGPSecretKeyRing.insertSecretKey(
                            sessionRing,
                            opened.removePassphrase().pgpSecretKey,
                        )
                    }
                } finally {
                    passphraseCopy.fill('\u0000')
                }
            }
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            throw OpenPgpException(classifyFailure(failure, OpenPgpErrorCode.WRONG_PASSPHRASE))
        }

        if (matchResults.none { it }) {
            throw OpenPgpException(OpenPgpErrorCode.WRONG_PASSPHRASE)
        }
        if (matchResults.any { !it }) {
            // This API deliberately supports one entered passphrase for the usable encryption keys.
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }

        return try {
            UnlockedOpenPgpKey(OpenPGPKey(sessionRing, api.implementation), actual)
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            throw OpenPgpException(classifyFailure(failure, OpenPgpErrorCode.UNSUPPORTED_KEY))
        }
    }

    /**
     * One detached signature over a short statement, such as a device certificate, by the key's newest
     * signing component. The passphrase is only used here; the caller owns and wipes it.
     */
    fun signStatement(
        encodedKey: ByteArray,
        passphrase: CharArray,
        expectedFingerprint: String,
        message: ByteArray,
    ): ByteArray {
        // Also checks the format, the protection cost and the passphrase.
        unlockPrivateKey(encodedKey, passphrase, expectedFingerprint).close()
        val privateKey = parsePrivateKey(encodedKey)
        val info = validatePrivateKey(privateKey)
        val signer = info.signingSubkeys.maxByOrNull { it.creationTime }
            ?.let { privateKey.secretKeys[it.keyIdentifier] }
            ?: throw OpenPgpException(OpenPgpErrorCode.SIGNING_NOT_SUPPORTED)
        val secret = Passphrase(passphrase.copyOf())
        val signature = try {
            val options = SigningOptions.get(api)
                .overrideHashAlgorithm(HashAlgorithm.SHA512)
                .addDetachedSignature(
                    SecretKeyRingProtector.unlockAnyKeyWith(secret), signer, null, DocumentSignatureType.BINARY_DOCUMENT,
                )
            val stream = api.generateMessage().onOutputStream(ByteArrayOutputStream())
                .withOptions(ProducerOptions.sign(options).setAsciiArmor(false))
            stream.use { it.write(message) }
            stream.result.detachedDocumentSignatures.signatures.single().signature.encoded
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            throw OpenPgpException(classifyFailure(failure, OpenPgpErrorCode.SIGNING_FAILED))
        } finally {
            secret.clear()
        }
        // Checked as the other devices will.
        if (!verifyStatement(derivePublicCertificate(encodedKey), expectedFingerprint, message, signature)) {
            throw OpenPgpException(OpenPgpErrorCode.SIGNING_FAILED)
        }
        return signature
    }

    /**
     * Whether [signature] is one detached signature of [message] made by the key [certificate] or a
     * signing subkey of it. False when the key is revoked. A key that expired later still proves what it
     * signed.
     */
    fun verifyStatement(
        certificate: ByteArray,
        expectedFingerprint: String,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (signature.isEmpty() || signature.size > MAX_SIGNATURE_BYTES) return false
        val key = parsePublicCertificate(certificate)
        val info = validateSupportedCertificate(key)
        if (info.fingerprint.fingerprint.uppercase(Locale.ROOT) != normalizeFingerprint(expectedFingerprint)) {
            throw OpenPgpException(OpenPgpErrorCode.FINGERPRINT_MISMATCH)
        }
        if (info.revocationState != RevocationState.notRevoked()) return false
        return try {
            val detached = SignatureUtils.readSignatures(signature).singleOrNull() ?: return false
            val options = ConsumerOptions.get(api)
                .addVerificationCert(key)
                .addVerificationOfDetachedSignature(detached)
            val stream = api.processMessage().onInputStream(ByteArrayInputStream(message)).withOptions(options)
            stream.use { it.copyTo(ByteArrayOutputStream()) }
            val metadata = stream.metadata
            val verified = metadata.verifiedDetachedSignatures.singleOrNull() ?: return false
            metadata.rejectedDetachedSignatures.isEmpty() &&
                verified.signature.hashAlgorithm in STRONG_HASHES &&
                metadata.isVerifiedDetachedSignedBy(key)
        } catch (failure: Throwable) {
            // Input that cannot be read as a signature is only an unproven statement.
            rethrowFatal(failure)
            false
        }
    }

    /** Whether the primary key of a public certificate is revoked. */
    fun isRevoked(certificate: ByteArray): Boolean =
        validateSupportedCertificate(parsePublicCertificate(certificate)).revocationState != RevocationState.notRevoked()

    /** Encrypt to a pinned public certificate using AES-256 and an integrity-protected v1 packet. */
    fun encrypt(
        plaintext: ByteArray,
        recipientCertificate: ByteArray,
        expectedFingerprint: String,
    ): ByteArray = encrypt(plaintext, listOf(OpenPgpRecipient(recipientCertificate, expectedFingerprint)))

    /** Encrypts for exactly [recipients], each checked against its expected fingerprint. */
    fun encrypt(plaintext: ByteArray, recipients: List<OpenPgpRecipient>): ByteArray =
        encryptBounded(plaintext, recipients, MAX_PLAINTEXT_BYTES, MAX_CIPHERTEXT_BYTES)

    /** OpenPGP container for a vault backup; item-sized limits remain unchanged. */
    fun encryptBackup(plaintext: ByteArray, recipients: List<OpenPgpRecipient>): ByteArray =
        encryptBounded(plaintext, recipients, MAX_BACKUP_PLAINTEXT_BYTES, MAX_BACKUP_CIPHERTEXT_BYTES)

    private fun encryptBounded(plaintext: ByteArray, recipients: List<OpenPgpRecipient>, maxPlaintext: Int, maxCiphertext: Int): ByteArray {
        if (plaintext.size > maxPlaintext) {
            throw OpenPgpException(OpenPgpErrorCode.PLAINTEXT_TOO_LARGE)
        }
        if (recipients.isEmpty()) throw OpenPgpException(OpenPgpErrorCode.RECIPIENT_NOT_ENCRYPTION_CAPABLE)
        val certificates = recipients.map { wanted ->
            val recipient = parsePublicCertificate(wanted.certificate)
            val info = validateSupportedCertificate(recipient)
            val expected = normalizeFingerprint(wanted.fingerprint)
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
    fun decrypt(ciphertext: ByteArray, key: UnlockedOpenPgpKey): ByteArray =
        decryptBounded(ciphertext, key, MAX_PLAINTEXT_BYTES, MAX_CIPHERTEXT_BYTES)

    /** Opens a bounded backup only after the OpenPGP integrity check succeeds. */
    fun decryptBackup(ciphertext: ByteArray, key: UnlockedOpenPgpKey): ByteArray =
        decryptBounded(ciphertext, key, MAX_BACKUP_PLAINTEXT_BYTES, MAX_BACKUP_CIPHERTEXT_BYTES)

    private fun decryptBounded(ciphertext: ByteArray, key: UnlockedOpenPgpKey, maxPlaintext: Int, maxCiphertext: Int): ByteArray {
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

    private fun parsePrivateKey(encodedKey: ByteArray): OpenPGPKey {
        validateInput(encodedKey, MAX_KEY_BYTES)
        val inputCopy = encodedKey.copyOf()
        return try {
            val parsed = runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
                api.readKey().parseKeysOrCertificates(inputCopy)
            }
            if (parsed.isEmpty()) {
                throw OpenPgpException(OpenPgpErrorCode.MALFORMED_KEY)
            }
            if (parsed.size != 1) {
                throw OpenPgpException(OpenPgpErrorCode.MULTIPLE_KEYS)
            }
            parsed.single() as? OpenPGPKey
                ?: throw OpenPgpException(OpenPgpErrorCode.PUBLIC_KEY_ONLY)
        } finally {
            inputCopy.fill(0)
        }
    }

    private fun parsePublicCertificate(encodedCertificate: ByteArray): OpenPGPCertificate {
        validateInput(encodedCertificate, MAX_KEY_BYTES)
        val inputCopy = encodedCertificate.copyOf()
        return try {
            val parsed = runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
                api.readKey().parseKeysOrCertificates(inputCopy)
            }
            if (parsed.isEmpty()) {
                throw OpenPgpException(OpenPgpErrorCode.MALFORMED_KEY)
            }
            if (parsed.size != 1) {
                throw OpenPgpException(OpenPgpErrorCode.MULTIPLE_KEYS)
            }
            val certificate = parsed.single()
            if (certificate.isSecretKey) {
                throw OpenPgpException(OpenPgpErrorCode.SECRET_KEY_NOT_ALLOWED)
            }
            certificate
        } finally {
            inputCopy.fill(0)
        }
    }

    private fun validatePrivateKey(key: OpenPGPKey): KeyRingInfo {
        val info = validateSupportedCertificate(key)
        val secretKeys = key.secretKeys.values.toList()
        if (secretKeys.isEmpty() || secretKeys.size != info.publicKeys.size) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        if (secretKeys.any { !it.isLocked }) {
            throw OpenPgpException(OpenPgpErrorCode.KEY_NOT_PROTECTED)
        }
        validateSecretKeyProtectionCost(secretKeys)
        if (
            secretKeys.any {
                val packet = it.pgpSecretKey
                packet.isExternalKey || packet.hasDummyS2K()
            }
        ) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        val encryptionSubkeys = info.getEncryptionSubkeys(EncryptionPurpose.ANY)
        if (encryptionSubkeys.isEmpty()) {
            throw OpenPgpException(OpenPgpErrorCode.RECIPIENT_NOT_ENCRYPTION_CAPABLE)
        }
        if (encryptionSubkeys.any { key.secretKeys[it.keyIdentifier] == null }) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        return info
    }

    private fun validateSupportedCertificate(certificate: OpenPGPCertificate): KeyRingInfo {
        val info = runSanitized(OpenPgpErrorCode.MALFORMED_KEY) { api.inspect(certificate) }
        if (info.version.numeric != PublicKeyPacket.VERSION_4) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        val primaryAlgorithm = info.primaryKey.pgpPublicKey.algorithm
        if (
            primaryAlgorithm !in PRIMARY_ALGORITHMS ||
                info.publicKeys.size > MAX_KEY_COMPONENTS ||
                info.publicKeys.any {
                    val algorithm = it.pgpPublicKey.algorithm
                    it.pgpPublicKey.version != PublicKeyPacket.VERSION_4 ||
                        algorithm !in RSA_ALGORITHMS &&
                            algorithm !in SIGNING_SUBKEY_ALGORITHMS &&
                            algorithm != PublicKeyAlgorithmTags.ECDH
                }
        ) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        validateUserIds(info)
        return info
    }

    /** Reject attacker-controlled KDF work before asking PGPainless to verify a passphrase. */
    private fun validateSecretKeyProtectionCost(
        secretKeys: List<OpenPGPKey.OpenPGPSecretKey>,
    ) {
        if (secretKeys.size > MAX_KEY_COMPONENTS) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        var totalIterations = 0L
        for (secretKey in secretKeys) {
            val s2k = secretKey.pgpSecretKey.s2K
                ?: throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
            if (s2k.type != S2K.SALTED_AND_ITERATED) {
                // In particular, reject Argon2 before any library path can allocate memory for it.
                throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
            }
            val iterations = s2k.iterationCount
            if (iterations <= 0L || iterations > MAX_S2K_ITERATIONS_BYTES) {
                throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
            }
            totalIterations += iterations
            if (totalIterations > MAX_TOTAL_S2K_ITERATIONS_BYTES) {
                throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
            }
        }
    }

    private fun createSummary(
        certificate: OpenPGPCertificate,
        info: KeyRingInfo,
        isProtected: Boolean,
    ): OpenPgpKeySummary =
        OpenPgpKeySummary(
            fingerprint = info.fingerprint.fingerprint.uppercase(Locale.ROOT),
            userIds = info.userIds.toList(),
            canEncrypt = info.isUsableForEncryption,
            hasSecretKey = certificate.isSecretKey,
            isPassphraseProtected = isProtected,
        )

    private fun validateUserIds(info: KeyRingInfo) {
        if (info.userIds.size > MAX_USER_IDS || info.userIds.any { it.length > MAX_USER_ID_CHARS }) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        if (info.userIds.sumOf { it.length.toLong() } > MAX_TOTAL_USER_ID_CHARS) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
    }

    private fun normalizeFingerprint(fingerprint: String): String {
        if (!FULL_V4_FINGERPRINT.matches(fingerprint)) {
            throw OpenPgpException(OpenPgpErrorCode.INVALID_FINGERPRINT)
        }
        return fingerprint.uppercase(Locale.ROOT)
    }

    private fun validateInput(bytes: ByteArray, maxBytes: Int) {
        if (bytes.isEmpty()) {
            throw OpenPgpException(OpenPgpErrorCode.INVALID_INPUT)
        }
        if (bytes.size > maxBytes) {
            throw OpenPgpException(OpenPgpErrorCode.INPUT_TOO_LARGE)
        }
    }

    private inline fun <T> runSanitized(
        fallback: OpenPgpErrorCode,
        operation: () -> T,
    ): T =
        try {
            operation()
        } catch (failure: OpenPgpException) {
            throw failure
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            throw OpenPgpException(classifyFailure(failure, fallback))
        }

    private fun classifyFailure(
        failure: Throwable,
        fallback: OpenPgpErrorCode,
    ): OpenPgpErrorCode {
        var current: Throwable? = failure
        var depth = 0
        while (current != null && depth++ < MAX_CAUSE_DEPTH) {
            when (current) {
                is WrongPassphraseException -> return OpenPgpErrorCode.WRONG_PASSPHRASE
                is MissingDecryptionMethodException -> return OpenPgpErrorCode.WRONG_RECIPIENT
                is MessageNotIntegrityProtectedException,
                is ModificationDetectionException -> return OpenPgpErrorCode.INTEGRITY_FAILURE
                is UnacceptableAlgorithmException -> return OpenPgpErrorCode.UNSUPPORTED_ALGORITHM
                is MalformedOpenPgpMessageException -> return OpenPgpErrorCode.MALFORMED_CIPHERTEXT
                is KeyException -> return OpenPgpErrorCode.RECIPIENT_NOT_ENCRYPTION_CAPABLE
            }
            current = current.cause
        }
        return fallback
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

    private fun rethrowFatal(failure: Throwable) {
        when (failure) {
            is VirtualMachineError -> throw failure
            is ThreadDeath -> throw failure
            is LinkageError -> throw failure
        }
        if (failure is InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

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

    companion object {
        const val MAX_PLAINTEXT_BYTES: Int = 1024 * 1024
        const val MAX_CIPHERTEXT_BYTES: Int = 2 * 1024 * 1024
        const val MAX_BACKUP_PLAINTEXT_BYTES: Int = 64 * 1024 * 1024
        const val MAX_BACKUP_CIPHERTEXT_BYTES: Int = 128 * 1024 * 1024 + 256 * 1024
        const val MAX_KEY_BYTES: Int = 1024 * 1024

        private const val MAX_SIGNATURE_BYTES = 8 * 1024
        private val STRONG_HASHES =
            setOf(HashAlgorithm.SHA256, HashAlgorithm.SHA384, HashAlgorithm.SHA512).map { it.algorithmId }
        private const val MAX_PASSPHRASE_CHARS = 4096
        private const val COPY_BUFFER_BYTES = 8192
        private const val MAX_USER_IDS = 128
        private const val MAX_USER_ID_CHARS = 1024
        private const val MAX_TOTAL_USER_ID_CHARS = 8192L
        private const val MAX_KEY_COMPONENTS = 16
        private const val MAX_S2K_ITERATIONS_BYTES = 64L * 1024 * 1024
        private const val MAX_TOTAL_S2K_ITERATIONS_BYTES = 256L * 1024 * 1024
        private const val MAX_CAUSE_DEPTH = 16
        private val FULL_V4_FINGERPRINT = Regex("^[0-9A-Fa-f]{40}$")
        @Suppress("DEPRECATION")
        private val RSA_ALGORITHMS =
            setOf(
                PublicKeyAlgorithmTags.RSA_GENERAL,
                PublicKeyAlgorithmTags.RSA_ENCRYPT,
                PublicKeyAlgorithmTags.RSA_SIGN,
            )
        private val PRIMARY_ALGORITHMS =
            RSA_ALGORITHMS +
                PublicKeyAlgorithmTags.ECDSA +
                PublicKeyAlgorithmTags.EDDSA_LEGACY
        private val SIGNING_SUBKEY_ALGORITHMS =
            setOf(PublicKeyAlgorithmTags.ECDSA, PublicKeyAlgorithmTags.EDDSA_LEGACY)
        private val ALLOWED_SYMMETRIC_ALGORITHMS = setOf(7, 8, 9)
    }
}

/** Sensitive session for the selected key. It exposes no key material and redacts toString(). */
class UnlockedOpenPgpKey internal constructor(
    key: OpenPGPKey,
    /** Canonical uppercase fingerprint of the identity this session opened; public metadata. */
    val fingerprint: String,
) : AutoCloseable {
    private val lock = Any()
    private var key: OpenPGPKey? = key

    internal fun <T> withOpenKey(
        operation: (OpenPGPKey, String) -> T,
    ): T = synchronized(lock) {
        val openKey = key ?: throw OpenPgpException(OpenPgpErrorCode.KEY_CLOSED)
        operation(openKey, fingerprint)
    }

    override fun close() {
        synchronized(lock) {
            // Bouncy Castle's key objects cannot be wiped in place; drop the session reference.
            key = null
        }
    }

    override fun toString(): String = "UnlockedOpenPgpKey(redacted)"
}
