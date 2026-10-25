package org.kryptopass.keyring

import java.util.Date
import java.util.Locale
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.openpgp.api.OpenPGPCertificate
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.exception.WrongPassphraseException
import org.pgpainless.key.OpenPgpFingerprint
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve
import org.pgpainless.key.generation.type.xdh_legacy.XDHLegacySpec
import org.pgpainless.key.info.KeyRingInfo
import org.pgpainless.key.modification.secretkeyring.SecretKeyRingEditorInterface
import org.pgpainless.key.protection.KeyRingProtectionSettings
import org.pgpainless.key.protection.SecretKeyRingProtector
import org.pgpainless.key.util.RevocationAttributes
import org.pgpainless.util.Passphrase

private const val MAX_KEY_BYTES = 1024 * 1024
private const val MAX_PASSPHRASE_CHARS = 1024

/**
 * Typed management of one OpenPGP key, the Android counterpart of Desktop's kp-keyring.
 *
 * Every operation takes validated values ([Fingerprint], [UserId], [Expiry], ...) and
 * reports failures as [KeyringError] variants rather than sentences. Storage is the
 * caller's job: mutations take the protected private key bytes and return new protected
 * bytes, so the caller decides where, and whether, to keep them. Private key material is
 * never returned unprotected, and passphrase arrays are wiped before returning.
 *
 * Operations are CPU-bound (S2K, key generation); call them off the main thread.
 */
class Keyring(private val api: PGPainless = PGPainless.getInstance()) {

    /** Public metadata of a private key or a public certificate. */
    fun inspect(encoded: ByteArray): KeyInfo = run(Step.READ) {
        val certificate = parse(encoded)
        describe(certificate, api.inspect(certificate))
    }

    /** The ASCII-armored public certificate, never including secret packets. */
    fun publicKeyArmored(encoded: ByteArray): String = run(Step.EXPORT) {
        val certificate = parse(encoded)
        val public = if (certificate is OpenPGPKey) certificate.toCertificate() else certificate
        public.toAsciiArmoredString()
    }

    fun setExpiry(key: ByteArray, passphrase: CharArray, expiry: Expiry, target: ExpiryTarget): ByteArray {
        val subkeys = target.validatedSubkeys()
        return edit(key, passphrase, Step.SET_EXPIRY) { editor, protector, info ->
            val date = expiry.date()
            if (target is ExpiryTarget.Primary) {
                editor.setExpirationDate(date, protector)
            } else {
                for (subkey in subkeys) {
                    val component = info.publicKeys.firstOrNull { fingerprintOf(it) == subkey && !it.isPrimaryKey }
                        ?: throw KeyringException(KeyringError.SubkeyNotFound)
                    editor.setExpirationDateOfSubkey(date, component.keyIdentifier, protector)
                }
            }
        }
    }

    fun addUserId(key: ByteArray, passphrase: CharArray, userId: UserId): ByteArray =
        edit(key, passphrase, Step.ADD_USER_ID) { editor, protector, info ->
            if (userId.value in info.userIds) throw KeyringException(KeyringError.UserIdAlreadyPresent)
            editor.addUserId(userId.value, protector)
        }

    fun setPrimaryUserId(key: ByteArray, passphrase: CharArray, userId: UserId): ByteArray =
        edit(key, passphrase, Step.SET_PRIMARY_USER_ID) { editor, protector, info ->
            requireActiveUserId(info, userId)
            editor.addPrimaryUserId(userId.value, protector)
        }

    fun revokeUserId(key: ByteArray, passphrase: CharArray, userId: UserId): ByteArray =
        edit(key, passphrase, Step.REVOKE_USER_ID) { editor, protector, info ->
            requireActiveUserId(info, userId)
            editor.revokeUserId(userId.value, protector)
        }

    /** Adds a Curve25519 subkey for the usage; the new subkey keeps the key's passphrase. */
    fun addSubkey(key: ByteArray, passphrase: CharArray, usage: SubkeyUsage, expiry: Expiry): ByteArray {
        val expiryPassphrase = passphrase.copyOf()
        val before = run(Step.ADD_SUBKEY) { api.inspect(parse(key)).publicKeys.map { fingerprintOf(it) }.toSet() }
        val added = edit(key, passphrase, Step.ADD_SUBKEY) { editor, protector, _ ->
            val spec = when (usage) {
                SubkeyUsage.ENCRYPT -> KeySpec.getBuilder(
                    KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE,
                )
                SubkeyUsage.SIGN -> KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.SIGN_DATA)
                SubkeyUsage.AUTHENTICATE -> KeySpec.getBuilder(
                    KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.AUTHENTICATION,
                )
            }
            val subkeyPassphrase = Passphrase(expiryPassphrase.copyOf())
            try {
                editor.addSubKey(spec.build(), subkeyPassphrase, protector)
            } finally {
                subkeyPassphrase.clear()
            }
        }
        if (expiry is Expiry.Never) {
            expiryPassphrase.fill('\u0000')
            return added
        }
        // The key spec cannot carry an expiry, so the new subkey gets it in a second edit.
        val created = run(Step.ADD_SUBKEY) {
            api.inspect(parse(added)).publicKeys.map { fingerprintOf(it) }.single { it !in before }
        }
        return setExpiry(added, expiryPassphrase, expiry, ExpiryTarget.Subkeys(listOf(created)))
    }

    fun revokeSubkey(key: ByteArray, passphrase: CharArray, subkey: Fingerprint): ByteArray =
        edit(key, passphrase, Step.REVOKE_SUBKEY) { editor, protector, info ->
            val component = info.publicKeys.firstOrNull { fingerprintOf(it) == subkey && !it.isPrimaryKey }
                ?: throw KeyringException(KeyringError.SubkeyNotFound)
            if (component.pgpPublicKey.hasRevocation()) throw KeyringException(KeyringError.AlreadyRevoked)
            editor.revokeSubKey(component.keyIdentifier, protector)
        }

    /**
     * Re-protects every secret component with [newPassphrase], using iterated-and-salted S2K
     * so the stricter vault unlock path keeps accepting the key.
     */
    fun changePassphrase(key: ByteArray, oldPassphrase: CharArray, newPassphrase: CharArray): ByteArray {
        try {
            if (newPassphrase.isEmpty() || newPassphrase.size > MAX_PASSPHRASE_CHARS) {
                throw KeyringException(KeyringError.InvalidInput(InvalidInput.PASSPHRASE))
            }
            return edit(key, oldPassphrase, Step.CHANGE_PASSPHRASE) { editor, _, _ ->
                val old = Passphrase(oldPassphrase.copyOf())
                val new = Passphrase(newPassphrase.copyOf())
                try {
                    editor.changePassphraseFromOldPassphrase(old)
                        .withCustomSettings(KeyRingProtectionSettings.secureDefaultSettings())
                        .toNewPassphrase(new)
                } finally {
                    old.clear()
                    new.clear()
                }
            }
        } finally {
            newPassphrase.fill('\u0000')
        }
    }

    /** An armored revocation certificate to keep offline; the key itself is not revoked. */
    fun revocationCertificate(key: ByteArray, passphrase: CharArray): String {
        val (privateKey, protector, secret) = unlock(key, passphrase, Step.REVOCATION_CERTIFICATE)
        try {
            return run(Step.REVOCATION_CERTIFICATE) {
                api.modify(privateKey)
                    .createMinimalRevocationCertificate(protector, keyRevocation())
                    .toAsciiArmoredString()
            }
        } finally {
            secret.clear()
        }
    }

    /** Revokes the key itself. Publishing the revocation is a separate, explicit step. */
    fun revokeKey(key: ByteArray, passphrase: CharArray): ByteArray =
        edit(key, passphrase, Step.REVOKE_KEY) { editor, protector, info ->
            if (info.revocationDate != null) throw KeyringException(KeyringError.AlreadyRevoked)
            editor.revoke(protector, keyRevocation())
        }

    private fun keyRevocation(): RevocationAttributes =
        RevocationAttributes.createKeyRevocation()
            .withReason(RevocationAttributes.Reason.KEY_RETIRED)
            .withoutDescription()

    private fun requireActiveUserId(info: KeyRingInfo, userId: UserId) {
        if (userId.value !in info.userIds) throw KeyringException(KeyringError.UserIdNotFound)
        if (userId.value !in info.validAndExpiredUserIds) throw KeyringException(KeyringError.UserIdRevoked)
    }

    private fun edit(
        key: ByteArray,
        passphrase: CharArray,
        step: Step,
        change: (SecretKeyRingEditorInterface, SecretKeyRingProtector, KeyRingInfo) -> Unit,
    ): ByteArray {
        val (privateKey, protector, secret) = unlock(key, passphrase, step)
        try {
            return run(step) {
                val editor = api.modify(privateKey)
                change(editor, protector, api.inspect(privateKey))
                editor.done().getEncoded()
            }
        } finally {
            secret.clear()
        }
    }

    /** Parses a protected private key and checks the passphrase opens it before editing. */
    private fun unlock(key: ByteArray, passphrase: CharArray, step: Step): Triple<OpenPGPKey, SecretKeyRingProtector, Passphrase> {
        try {
            if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) {
                throw KeyringException(KeyringError.InvalidInput(InvalidInput.PASSPHRASE))
            }
            val parsed = run(step) { parse(key) }
            val privateKey = parsed as? OpenPGPKey ?: throw KeyringException(KeyringError.NoSecretMaterial)
            val secret = Passphrase(passphrase.copyOf())
            val protector = SecretKeyRingProtector.unlockEachKeyWith(secret, privateKey)
            try {
                // Fail fast with a typed error instead of a half-applied edit.
                privateKey.primarySecretKey.unlock(secret.getChars())
            } catch (failure: Exception) {
                secret.clear()
                throw KeyringException(KeyringError.WrongPassphrase, failure)
            }
            return Triple(privateKey, protector, secret)
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private fun parse(encoded: ByteArray): OpenPGPCertificate {
        if (encoded.isEmpty() || encoded.size > MAX_KEY_BYTES) throw KeyringException(KeyringError.MalformedKey)
        val parsed = api.readKey().parseKeysOrCertificates(encoded.copyOf())
        return parsed.singleOrNull() ?: throw KeyringException(KeyringError.MalformedKey)
    }

    private fun describe(certificate: OpenPGPCertificate, info: KeyRingInfo): KeyInfo {
        val now = Date()
        val primaryUserId = info.getPossiblyExpiredPrimaryUserId()
        val valid = info.validAndExpiredUserIds.toSet()
        val subkeys = info.publicKeys.map { component ->
            val flags = info.getKeyFlagsOf(component.keyIdentifier)
            val expires = if (component.isPrimaryKey) info.primaryKeyExpirationDate
            else info.getSubkeyExpirationDate(component.keyIdentifier)
            SubkeyInfo(
                fingerprint = fingerprintOf(component),
                primary = component.isPrimaryKey,
                algorithm = algorithmName(component.pgpPublicKey.algorithm, component.pgpPublicKey.bitStrength),
                createdAt = component.creationTime,
                expiresAt = expires,
                canEncrypt = KeyFlag.ENCRYPT_COMMS in flags || KeyFlag.ENCRYPT_STORAGE in flags,
                canSign = KeyFlag.SIGN_DATA in flags,
                canCertify = KeyFlag.CERTIFY_OTHER in flags,
                canAuthenticate = KeyFlag.AUTHENTICATION in flags,
                revoked = component.pgpPublicKey.hasRevocation(),
                expired = expires != null && expires.before(now),
            )
        }
        val expiresAt = info.primaryKeyExpirationDate
        return KeyInfo(
            fingerprint = Fingerprint.parse(info.fingerprint.toString()),
            userIds = info.userIds.map { id ->
                UserIdInfo(
                    id = id,
                    name = id.substringBefore('<').trim().ifEmpty { null },
                    email = id.substringAfter('<', "").substringBefore('>', "").trim().ifEmpty { null },
                    primary = id == primaryUserId,
                    revoked = id !in valid,
                )
            },
            subkeys = subkeys,
            hasSecret = certificate.isSecretKey,
            canEncrypt = info.isUsableForEncryption,
            canSign = info.isUsableForSigning,
            canCertify = info.isUsableForThirdPartyCertification,
            canAuthenticate = subkeys.any { it.canAuthenticate && !it.revoked && !it.expired },
            revoked = info.revocationDate != null,
            expired = expiresAt != null && expiresAt.before(now),
            createdAt = info.creationDate,
            expiresAt = expiresAt,
        )
    }

    private fun fingerprintOf(component: OpenPGPCertificate.OpenPGPComponentKey): Fingerprint =
        Fingerprint.parse(OpenPgpFingerprint.of(component.pgpPublicKey).toString())

    private fun algorithmName(algorithm: Int, bits: Int): String = when (algorithm) {
        PublicKeyAlgorithmTags.RSA_GENERAL, PublicKeyAlgorithmTags.RSA_ENCRYPT, PublicKeyAlgorithmTags.RSA_SIGN -> "RSA $bits"
        PublicKeyAlgorithmTags.EDDSA_LEGACY, PublicKeyAlgorithmTags.Ed25519 -> "Ed25519"
        PublicKeyAlgorithmTags.Ed448 -> "Ed448"
        PublicKeyAlgorithmTags.ECDH -> if (bits in 255..256) "Cv25519" else "ECDH $bits"
        PublicKeyAlgorithmTags.X25519 -> "X25519"
        PublicKeyAlgorithmTags.X448 -> "X448"
        PublicKeyAlgorithmTags.ECDSA -> "ECDSA $bits"
        else -> "Algoritmo $algorithm".lowercase(Locale.ROOT).replaceFirstChar { it.uppercase() }
    }

    private inline fun <T> run(step: Step, block: () -> T): T = try {
        block()
    } catch (failure: KeyringException) {
        throw failure
    } catch (failure: WrongPassphraseException) {
        throw KeyringException(KeyringError.WrongPassphrase, failure)
    } catch (failure: Exception) {
        throw KeyringException(
            if (step == Step.READ) KeyringError.MalformedKey else KeyringError.Failed(step),
            failure,
        )
    }
}
