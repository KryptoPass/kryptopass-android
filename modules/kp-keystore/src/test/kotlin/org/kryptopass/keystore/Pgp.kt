package org.kryptopass.keystore

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Date
import org.bouncycastle.openpgp.PGPEncryptedDataList
import org.bouncycastle.openpgp.PGPObjectFactory
import org.bouncycastle.openpgp.PGPPublicKeyEncryptedData
import org.bouncycastle.openpgp.operator.bc.BcKeyFingerprintCalculator
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.encryption_signing.EncryptionOptions
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve
import org.pgpainless.key.modification.secretkeyring.SecretKeyRingEditorInterface
import org.pgpainless.key.protection.KeyRingProtectionSettings
import org.pgpainless.key.protection.SecretKeyRingProtector
import org.pgpainless.util.Passphrase

/** What whoever borrows a key does with it, straight from the library: this module knows nothing of kp-openpgp. */
internal class Pgp {
    private val api = PGPainless()
    private val format = KeyFormat(api)

    fun encrypt(message: ByteArray, certificate: ByteArray): ByteArray = runSanitized(OpenPgpErrorCode.ENCRYPTION_FAILED) {
        val options = EncryptionOptions.get(api).addRecipient(format.parsePublicCertificate(certificate))
        val out = ByteArrayOutputStream()
        api.generateMessage().onOutputStream(out).withOptions(ProducerOptions.encrypt(options).setAsciiArmor(false)).use { it.write(message) }
        out.toByteArray()
    }

    fun decrypt(message: ByteArray, key: OpenKey): ByteArray = key.withOpenKey { open, _ ->
        val options = ConsumerOptions.get(api).addDecryptionKey(open, SecretKeyRingProtector.unprotectedKeys())
        api.processMessage().onInputStream(ByteArrayInputStream(message)).withOptions(options).use { it.readBytes() }
    }

    fun recipients(message: ByteArray): Set<Long> {
        val list = PGPObjectFactory(message, BcKeyFingerprintCalculator()).nextObject() as PGPEncryptedDataList
        return list.encryptedDataObjects.asSequence().filterIsInstance<PGPPublicKeyEncryptedData>().map { it.keyIdentifier.keyId }.toSet()
    }

    fun sign(key: OpenKey, message: ByteArray): ByteArray = key.withOpenKey { open, _ ->
        val signer = open.secretKeys.values.first { it.keyIdentifier.keyId == key.parts.first { part -> part.signs }.keyId }
        val options = SigningOptions.get(api).addDetachedSignature(SecretKeyRingProtector.unprotectedKeys(), signer, null, DocumentSignatureType.BINARY_DOCUMENT)
        val stream = api.generateMessage().onOutputStream(ByteArrayOutputStream()).withOptions(ProducerOptions.sign(options).setAsciiArmor(false))
        stream.use { it.write(message) }
        stream.result.detachedDocumentSignatures.signatures.single().signature.encoded
    }

    fun verify(certificate: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        val key = format.parsePublicCertificate(certificate)
        val options = ConsumerOptions.get(api).addVerificationCert(key).addVerificationOfDetachedSignatures(ByteArrayInputStream(signature))
        val stream = api.processMessage().onInputStream(ByteArrayInputStream(message)).withOptions(options)
        stream.use { it.readBytes() }
        return stream.metadata.isVerifiedDetachedSignedBy(key)
    }

    fun renew(locked: ByteArray, password: CharArray, days: Int) =
        edit(locked, password) { editor, protector -> editor.setExpirationDate(Date(System.currentTimeMillis() + days * 24L * 60 * 60 * 1000), protector) }

    fun revoke(locked: ByteArray, password: CharArray) = edit(locked, password) { editor, protector -> editor.revoke(protector) }

    fun revokeSubkey(locked: ByteArray, password: CharArray) = edit(locked, password) { editor, protector ->
        editor.revokeSubKey(format.parsePrivateKey(locked).secretKeys.values.single { !it.isPrimaryKey }.keyIdentifier, protector)
    }

    fun addSigningSubkey(locked: ByteArray, password: CharArray) = edit(locked, password) { editor, protector ->
        editor.addSubKey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.SIGN_DATA).build(), Passphrase(password.copyOf()), protector)
    }

    fun changePassword(locked: ByteArray, old: CharArray, new: CharArray) = edit(locked, old) { editor, _ ->
        editor.changePassphraseFromOldPassphrase(Passphrase(old.copyOf()))
            .withCustomSettings(KeyRingProtectionSettings(SymmetricKeyAlgorithm.AES_256, HashAlgorithm.SHA256, 0x60, false))
            .toNewPassphrase(Passphrase(new))
    }

    private fun edit(locked: ByteArray, password: CharArray, change: (SecretKeyRingEditorInterface, SecretKeyRingProtector) -> Unit): ByteArray {
        val key = format.parsePrivateKey(locked)
        val editor = api.modify(key)
        change(editor, SecretKeyRingProtector.unlockEachKeyWith(Passphrase(password.copyOf()), key))
        return editor.done().getEncoded()
    }
}
