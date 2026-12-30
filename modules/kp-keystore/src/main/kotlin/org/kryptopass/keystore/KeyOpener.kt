package org.kryptopass.keystore

import java.util.Locale
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.pgpainless.algorithm.EncryptionPurpose
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.key.info.KeyRingInfo
import org.pgpainless.util.Passphrase

/**
 * Opens a key with its password, component by component, and gives one to those that have none. It keeps nothing: what
 * is open and for how long is for [Keystore].
 */
@KeyMaterial
class KeyOpener(private val format: KeyFormat = KeyFormat()) {
    private val api = format.api

    /** Inspect exactly one protected private key before the caller requests a passphrase. */
    fun inspectPrivateKey(encodedKey: ByteArray): OpenPgpKeySummary {
        val privateKey = format.parsePrivateKey(encodedKey)
        val info = format.validatePrivateKey(privateKey)
        return format.createSummary(privateKey, info, isProtected = true)
    }

    /** Inspect exactly one public certificate without accepting secret-key packets. */
    fun inspectPublicCertificate(encodedCertificate: ByteArray): OpenPgpKeySummary {
        val certificate = format.parsePublicCertificate(encodedCertificate)
        val info = format.validateSupportedCertificate(certificate)
        return format.createSummary(certificate, info, isProtected = false)
    }

    /** GnuPG identifiers derived locally from the primary key and every subkey. */
    fun certificateKeyGrips(encodedCertificate: ByteArray): Set<String> = runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
        val certificate = format.parsePublicCertificate(encodedCertificate)
        certificate.pgpPublicKeyRing.publicKeys.asSequence().map { keyGrip(it) }.toSet()
    }

    /** The components of one private key, whether or not they have a passphrase. */
    fun parts(encodedKey: ByteArray): List<KeyPart> {
        val key = format.parsePrivateKey(encodedKey)
        return parts(key, format.validatePrivateKey(key, openAllowed = true))
    }

    private fun parts(key: OpenPGPKey, info: KeyRingInfo): List<KeyPart> = runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
        val decrypts = info.decryptionSubkeys.map { it.keyIdentifier.keyId }.toSet()
            // Of a revoked key the library says none, but what it was sent before is still for them.
            .ifEmpty { key.secretKeys.values.filter { saysThatItEncrypts(it.pgpSecretKey.publicKey) }.map { it.keyIdentifier.keyId }.toSet() }
        val encrypts = info.getEncryptionSubkeys(EncryptionPurpose.ANY).map { it.keyIdentifier.keyId }.toSet()
        val present = key.secretKeys.values.filterNot(::isMissing).map { it.keyIdentifier.keyId }.toSet()
        val signer = info.signingSubkeys.filter { it.keyIdentifier.keyId in present }.maxByOrNull { it.creationTime }?.keyIdentifier?.keyId
        key.secretKeys.values.map { secret ->
            val id = secret.keyIdentifier.keyId
            KeyPart(
                keyGrip(secret.pgpSecretKey.publicKey), id, secret.isPrimaryKey, id in decrypts, id in encrypts, id == signer,
                when {
                    isMissing(secret) -> KeyPart.Protection.Missing
                    isOpen(secret) -> KeyPart.Protection.None
                    else -> KeyPart.Protection.Passphrase
                },
            )
        }
    }

    private fun saysThatItEncrypts(key: PGPPublicKey): Boolean {
        val encrypt = KeyFlag.ENCRYPT_COMMS.flag or KeyFlag.ENCRYPT_STORAGE.flag
        return key.signatures.asSequence().any { (it.hashedSubPackets?.keyFlags ?: 0) and encrypt != 0 }
    }

    /**
     * The same key with [passphrase] on every component that had none. The others stay as they were, and so do its
     * identity and its signatures. It is checked before returning: nothing comes out of here open.
     */
    fun lockOpenParts(encodedKey: ByteArray, passphrase: CharArray): ByteArray {
        if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) throw OpenPgpException(OpenPgpErrorCode.INVALID_INPUT)
        val key = format.parsePrivateKey(encodedKey)
        format.validatePrivateKey(key, openAllowed = true)
        val open = key.secretKeys.values.filter { !isMissing(it) && isOpen(it) }
        val digests = org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider()
        val locked = runSanitized(OpenPgpErrorCode.UNSUPPORTED_KEY) {
            open.fold(key.pgpSecretKeyRing) { ring, component ->
                val secret = component.pgpSecretKey
                val copy = passphrase.copyOf()
                try {
                    val encryptor = org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder(
                        SymmetricKeyAlgorithmTags.AES_256, digests.get(org.bouncycastle.bcpg.HashAlgorithmTags.SHA256), PASSPHRASE_COST,
                    ).build(copy)
                    val protected = PGPSecretKey(
                        secret.extractPrivateKey(null), secret.publicKey,
                        digests.get(org.bouncycastle.bcpg.HashAlgorithmTags.SHA1), secret.isMasterKey, encryptor,
                    )
                    PGPSecretKeyRing.insertSecretKey(ring, protected)
                } finally {
                    copy.fill('\u0000')
                }
            }.encoded
        }
        val fingerprint = key.pgpSecretKeyRing.publicKey.fingerprint.joinToString("") { "%02X".format(it) }
        session(locked, fingerprint).use { session ->
            val wanted = open.map { keyGrip(it.pgpSecretKey.publicKey) }.toSet()
            if (!unlock(session, passphrase).containsAll(wanted)) throw OpenPgpException(OpenPgpErrorCode.UNSUPPORTED_KEY)
        }
        return locked
    }

    /** Derive the public certificate bytes from exactly one supported protected private key. */
    fun derivePublicCertificate(encodedKey: ByteArray): ByteArray {
        val privateKey = format.parsePrivateKey(encodedKey)
        format.validatePrivateKey(privateKey)
        return runSanitized(OpenPgpErrorCode.MALFORMED_KEY) {
            val publicCertificate = privateKey.toCertificate().encoded
            if (publicCertificate.size > KeyFormat.MAX_KEY_BYTES) {
                publicCertificate.fill(0)
                throw OpenPgpException(OpenPgpErrorCode.OUTPUT_TOO_LARGE)
            }
            publicCertificate
        }
    }

    /**
     * A session of one key with everything still locked. The protected input is checked and never changed.
     */
    fun session(encodedKey: ByteArray, expectedFingerprint: String): UnlockedOpenPgpKey {
        val privateKey = format.parsePrivateKey(encodedKey)
        val info = format.validatePrivateKey(privateKey)
        val actual = info.fingerprint.fingerprint.uppercase(Locale.ROOT)
        if (format.normalizeFingerprint(expectedFingerprint) != actual) {
            throw OpenPgpException(OpenPgpErrorCode.FINGERPRINT_MISMATCH)
        }
        val (missing, present) = OpenPGPKey(withoutRevocations(privateKey.pgpSecretKeyRing), api.implementation).secretKeys.values.partition(::isMissing)
        // The library stops at a component that it cannot open even if another one decrypts.
        val ring = missing.map { it.pgpSecretKey }.filter { !it.isMasterKey }.fold(present.first().openPGPKey.pgpSecretKeyRing, PGPSecretKeyRing::removeSecretKey)
        return UnlockedOpenPgpKey(ring, present, parts(privateKey, info), actual) { OpenPGPKey(it, api.implementation) }
    }

    /**
     * For a session, that is only in memory: the library does not read with a revoked key, and what it was sent before is
     * still its own. Whether it signs is in the [KeyPart]s, that come from the key as it is; nothing is encrypted with this.
     */
    private fun withoutRevocations(ring: PGPSecretKeyRing): PGPSecretKeyRing = ring.secretKeys.asSequence().fold(ring) { now, secret ->
        val revocations = secret.publicKey.signatures.asSequence()
            .filter { it.signatureType == PGPSignature.KEY_REVOCATION || it.signatureType == PGPSignature.SUBKEY_REVOCATION }.toList()
        if (revocations.isEmpty()) now
        else PGPSecretKeyRing.insertSecretKey(now, PGPSecretKey.replacePublicKey(secret, revocations.fold(secret.publicKey) { key, revocation -> PGPPublicKey.removeCertification(key, revocation) ?: key }))
    }

    /** A [session] with what this passphrase opens. */
    fun unlockPrivateKey(encodedKey: ByteArray, passphrase: CharArray, expectedFingerprint: String): UnlockedOpenPgpKey {
        val session = session(encodedKey, expectedFingerprint)
        var opened = false
        try {
            opened = unlock(session, passphrase).isNotEmpty()
            if (!opened) throw OpenPgpException(OpenPgpErrorCode.WRONG_PASSPHRASE)
            return session
        } finally {
            if (!opened) session.close()
        }
    }

    /**
     * Opens in memory every component of [session], past subkeys included, whose passphrase is this
     * one. Each component of a key may have its own, as in GnuPG: the rest stay locked. The passphrase is not kept.
     * @return the keygrips opened now; none if it opens nothing that was locked.
     */
    fun unlock(session: UnlockedOpenPgpKey, passphrase: CharArray): Set<String> {
        if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) return emptySet()
        return try {
            session.open { component -> openWith(component, passphrase) }.map { keyGrip(it) }.toSet()
        } catch (failure: Throwable) {
            rethrowFatal(failure)
            if (failure is OpenPgpException) throw failure
            throw OpenPgpException(classifyFailure(failure, OpenPgpErrorCode.WRONG_PASSPHRASE))
        }
    }

    private fun openWith(component: OpenPGPKey.OpenPGPSecretKey, passphrase: CharArray): OpenPGPKey.OpenPGPPrivateKey? {
        val copy = passphrase.copyOf()
        return try { component.unlock(copy) } catch (_: PGPException) { null } finally { copy.fill('\u0000') }
    }

    private companion object {
        const val MAX_PASSPHRASE_CHARS = 4096
        /** 32 MiB of SHA-256 to try one passphrase, as OpenPGP encodes it. The same as in kp-openpgp. */
        const val PASSPHRASE_COST = 0xF0
    }
}
