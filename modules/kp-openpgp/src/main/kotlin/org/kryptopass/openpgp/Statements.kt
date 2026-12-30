package org.kryptopass.openpgp

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale
import org.kryptopass.keystore.KeyFormat
import org.kryptopass.keystore.OpenKey
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.classifyFailure
import org.kryptopass.keystore.rethrowFatal
import org.kryptopass.keystore.runSanitized
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.algorithm.RevocationState
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.key.protection.SecretKeyRingProtector
import org.pgpainless.signature.SignatureUtils

/** Signatures apart from what they sign, over something short such as the certificate of a device. */
internal class Statements(private val format: KeyFormat = KeyFormat()) {
    private val api = format.api

    /** By the key's newest signing component, which has to be open. */
    fun sign(key: OpenKey, message: ByteArray): ByteArray = key.withOpenKey { openKey, fingerprint ->
        val part = key.parts.firstOrNull { it.signs } ?: throw OpenPgpException(OpenPgpErrorCode.SIGNING_NOT_SUPPORTED)
        // Never with an older one because the newest is locked.
        if (part.keygrip !in key.openKeygrips) throw OpenPgpException(OpenPgpErrorCode.SUBKEY_LOCKED)
        val signature = try {
            val signer = openKey.secretKeys.values.first { it.keyIdentifier.keyId == part.keyId }
            val options = SigningOptions.get(api)
                .overrideHashAlgorithm(HashAlgorithm.SHA512)
                .addDetachedSignature(SecretKeyRingProtector.unprotectedKeys(), signer, null, DocumentSignatureType.BINARY_DOCUMENT)
            val stream = api.generateMessage().onOutputStream(ByteArrayOutputStream())
                .withOptions(ProducerOptions.sign(options).setAsciiArmor(false))
            stream.use { it.write(message) }
            stream.result.detachedDocumentSignatures.signatures.single().signature.encoded
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            throw OpenPgpException(classifyFailure(failure, OpenPgpErrorCode.SIGNING_FAILED))
        }
        // Checked as the other devices will.
        val certificate = runSanitized(OpenPgpErrorCode.SIGNING_FAILED) { openKey.toCertificate().encoded }
        if (!verify(certificate, fingerprint, message, signature)) throw OpenPgpException(OpenPgpErrorCode.SIGNING_FAILED)
        signature
    }

    /**
     * Whether [signature] is one detached signature of [message] made by the key [certificate] or a
     * signing subkey of it. False when the key is revoked. A key that expired later still proves what it
     * signed.
     */
    fun verify(
        certificate: ByteArray,
        expectedFingerprint: String,
        message: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (signature.isEmpty() || signature.size > MAX_SIGNATURE_BYTES) return false
        val key = format.parsePublicCertificate(certificate)
        val info = format.validateSupportedCertificate(key)
        if (info.fingerprint.fingerprint.uppercase(Locale.ROOT) != format.normalizeFingerprint(expectedFingerprint)) {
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
        format.validateSupportedCertificate(format.parsePublicCertificate(certificate)).revocationState != RevocationState.notRevoked()

    private companion object {
        const val MAX_SIGNATURE_BYTES = 8 * 1024
        val STRONG_HASHES = setOf(HashAlgorithm.SHA256, HashAlgorithm.SHA384, HashAlgorithm.SHA512).map { it.algorithmId }
    }
}
