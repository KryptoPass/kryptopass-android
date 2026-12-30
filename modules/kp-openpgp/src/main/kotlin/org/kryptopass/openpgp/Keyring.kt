package org.kryptopass.openpgp

import java.util.Date
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.openpgp.api.OpenPGPCertificate
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.algorithm.OpenPGPKeyVersion
import org.pgpainless.algorithm.SymmetricKeyAlgorithm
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
import org.pgpainless.signature.subpackets.SelfSignatureSubpackets
import org.pgpainless.util.Passphrase

private const val MAX_KEY_BYTES = 1024 * 1024
private const val MAX_PASSPHRASE_CHARS = 1024
private const val EXPIRY_TRIES = 3

/** How much it costs to try one password: 32 MiB of SHA-256 for each component, as OpenPGP encodes it. The library's
 * own default is 64 KiB. The vault admits 256 MiB in all, so this leaves room for eight components. */
private const val PASSWORD_COST = 0xF0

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
internal class Keyring(private val api: PGPainless = PGPainless.getInstance()) {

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

    /** A private key as text, just as protected as it was. */
    fun armored(key: ByteArray): ByteArray = run(Step.EXPORT) {
        (parse(key) as? OpenPGPKey ?: throw KeyringException(KeyringError.NoSecretMaterial)).toAsciiArmoredString().toByteArray(Charsets.US_ASCII)
    }

    /**
     * A new protected private key: Ed25519 to certify and sign, and a Curve25519 subkey to encrypt.
     * Version 4, the one every KryptoPass device and GnuPG read.
     */
    fun create(userId: UserId, passphrase: CharArray, expiry: Expiry): ByteArray {
        try {
            if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) {
                throw KeyringException(KeyringError.InvalidInput(InvalidInput.PASSPHRASE))
            }
            val secret = Passphrase(passphrase.copyOf())
            val key = try {
                run(Step.CREATE) {
                    api.buildKey(OpenPGPKeyVersion.v4)
                        .setPrimaryKey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.CERTIFY_OTHER, KeyFlag.SIGN_DATA))
                        .addSubkey(KeySpec.getBuilder(KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE))
                        .addUserId(userId.value)
                        // Without this call the library gives it an expiry of its own.
                        .setExpirationDate(expiry.date())
                        .setPassphrase(secret)
                        .build()
                        .getEncoded()
                }
            } finally {
                secret.clear()
            }
            // The library chooses how it protects a new key; this leaves it as the vault demands.
            return changePassphrase(key, passphrase.copyOf(), passphrase.copyOf())
        } finally {
            passphrase.fill('\u0000')
        }
    }

    /**
     * OpenPGP dates the signatures by seconds: with another one of the same second, the old expiry can go on counting. So
     * it looks at what came out, and does it again a second later.
     */
    fun setExpiry(key: ByteArray, passphrase: CharArray, expiry: Expiry, target: ExpiryTarget): ByteArray {
        val subkeys = target.validatedSubkeys()
        val date = expiry.date()
        try {
            repeat(EXPIRY_TRIES) { time ->
                if (time > 0) Thread.sleep(1_000)
                val edited = signExpiry(key, passphrase.copyOf(), date, target, subkeys)
                val now = inspect(edited)
                val got = if (target is ExpiryTarget.Primary) listOf(now.expiresAt) else now.subkeys.filter { it.fingerprint in subkeys }.map { it.expiresAt }
                if (got.all { sameSecond(it, date) }) return edited
            }
            throw KeyringException(KeyringError.Failed(Step.SET_EXPIRY))
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private fun sameSecond(one: Date?, other: Date?) =
        if (one == null || other == null) one == other else kotlin.math.abs(one.time - other.time) <= 1_000

    private fun signExpiry(key: ByteArray, passphrase: CharArray, date: Date?, target: ExpiryTarget, subkeys: List<Fingerprint>): ByteArray =
        edit(key, passphrase, Step.SET_EXPIRY) { editor, protector, info ->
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
        // Before editing, which wipes the one that it is given.
        val subkeyPassphrase = Passphrase(passphrase.copyOf())
        try {
            return edit(key, passphrase, Step.ADD_SUBKEY) { editor, protector, _ ->
                val builder = when (usage) {
                    SubkeyUsage.ENCRYPT -> KeySpec.getBuilder(
                        KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE,
                    )
                    SubkeyUsage.SIGN -> KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.SIGN_DATA)
                    SubkeyUsage.AUTHENTICATE -> KeySpec.getBuilder(
                        KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.AUTHENTICATION,
                    )
                }
                val now = Date()
                val until = expiry.date(now)
                // In its first signature: another one in the same second would not count, as OpenPGP dates them by seconds.
                val signed = object : SelfSignatureSubpackets.Callback {
                    override fun modifyHashedSubpackets(hashedSubpackets: SelfSignatureSubpackets) {
                        if (until != null) hashedSubpackets.setKeyExpirationTime(now, until)
                    }
                }
                editor.addSubKey(builder.setKeyCreationDate(now).build(), subkeyPassphrase, signed, protector)
            }
        } finally {
            subkeyPassphrase.clear()
        }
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
        // Before editing, which wipes the one that it is given.
        val old = Passphrase(oldPassphrase.copyOf())
        try {
            if (newPassphrase.isEmpty() || newPassphrase.size > MAX_PASSPHRASE_CHARS) {
                throw KeyringException(KeyringError.InvalidInput(InvalidInput.PASSPHRASE))
            }
            return edit(key, oldPassphrase, Step.CHANGE_PASSPHRASE) { editor, _, _ ->
                val new = Passphrase(newPassphrase.copyOf())
                try {
                    editor.changePassphraseFromOldPassphrase(old)
                        .withCustomSettings(KeyRingProtectionSettings(SymmetricKeyAlgorithm.AES_256, HashAlgorithm.SHA256, PASSWORD_COST, false))
                        .toNewPassphrase(new)
                } finally {
                    new.clear()
                }
            }
        } finally {
            old.clear()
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
        if (info.isRevoked(userId.value)) throw KeyringException(KeyringError.UserIdRevoked)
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
        val subkeys = info.publicKeys.map { component ->
            val flags = info.getKeyFlagsOf(component.keyIdentifier)
            val expires = if (component.isPrimaryKey) info.primaryKeyExpirationDate
            else subkeyExpiry(info, component)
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
                    revoked = info.isRevoked(id),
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

    /** Of a revoked key the library does not say it, and throws an error that nobody would catch. */
    private fun subkeyExpiry(info: KeyRingInfo, subkey: OpenPGPCertificate.OpenPGPComponentKey): Date? = try {
        info.getSubkeyExpirationDate(subkey.keyIdentifier)
    } catch (_: AssertionError) {
        subkey.pgpPublicKey.validSeconds.takeIf { it > 0 }?.let { Date(subkey.creationTime.time + it * 1000) }
    }

    /** The library counts a revoked one among the valid. As in GnuPG, a later signature brings it back. */
    private fun KeyRingInfo.isRevoked(userId: String): Boolean {
        val revoked = getUserIdRevocation(userId) ?: return false
        val signed = getLatestUserIdCertification(userId) ?: return true
        return !signed.creationTime.after(revoked.creationTime)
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
        else -> "OpenPGP $algorithm"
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
