package org.kryptopass.keystore

import java.util.Locale
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.bcpg.PublicKeyPacket
import org.bouncycastle.bcpg.S2K
import org.bouncycastle.bcpg.SecretKeyPacket
import org.bouncycastle.openpgp.api.OpenPGPCertificate
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.pgpainless.PGPainless
import org.pgpainless.bouncycastle.extensions.hasDummyS2K
import org.pgpainless.key.info.KeyRingInfo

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

/** Reads keys and certificates, and turns away the ones that KryptoPass does not work with before doing anything with them. */
@KeyMaterial
class KeyFormat(val api: PGPainless = PGPainless()) {
    fun parsePrivateKey(encodedKey: ByteArray): OpenPGPKey {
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

    fun parsePublicCertificate(encodedCertificate: ByteArray): OpenPGPCertificate {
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

    /** @param openAllowed only to look at a key before protecting it: nothing is done with one that has no passphrase. */
    fun validatePrivateKey(key: OpenPGPKey, openAllowed: Boolean = false): KeyRingInfo {
        val info = validateSupportedCertificate(key)
        val secretKeys = key.secretKeys.values.toList()
        if (secretKeys.isEmpty() || secretKeys.size != info.publicKeys.size) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        val present = secretKeys.filterNot(::isMissing)
        if (!openAllowed && present.any(::isOpen)) {
            throw OpenPgpException(OpenPgpErrorCode.KEY_NOT_PROTECTED)
        }
        validateSecretKeyProtectionCost(present.filterNot(::isOpen))
        // Not whether it can still encrypt: one that expired or was revoked goes on reading what it was sent.
        if (present.isEmpty()) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        return info
    }

    fun validateSupportedCertificate(certificate: OpenPGPCertificate): KeyRingInfo {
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

    private fun validateUserIds(info: KeyRingInfo) {
        if (info.userIds.size > MAX_USER_IDS || info.userIds.any { it.length > MAX_USER_ID_CHARS }) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        if (info.userIds.sumOf { it.length.toLong() } > MAX_TOTAL_USER_ID_CHARS) {
            throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
    }

    fun createSummary(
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

    fun normalizeFingerprint(fingerprint: String): String {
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

    companion object {
        const val MAX_KEY_BYTES: Int = 1024 * 1024
        private const val MAX_USER_IDS = 128
        private const val MAX_USER_ID_CHARS = 1024
        private const val MAX_TOTAL_USER_ID_CHARS = 8192L
        private const val MAX_KEY_COMPONENTS = 16
        private const val MAX_S2K_ITERATIONS_BYTES = 64L * 1024 * 1024
        private const val MAX_TOTAL_S2K_ITERATIONS_BYTES = 256L * 1024 * 1024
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
    }
}

internal fun isMissing(secret: OpenPGPKey.OpenPGPSecretKey) =
    secret.pgpSecretKey.run { isPrivateKeyEmpty || isExternalKey || hasDummyS2K() }

internal fun isOpen(secret: OpenPGPKey.OpenPGPSecretKey) = secret.pgpSecretKey.s2KUsage == SecretKeyPacket.USAGE_NONE
