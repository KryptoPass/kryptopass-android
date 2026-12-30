package org.kryptopass.keystore

import android.content.ContextWrapper
import android.security.keystore.KeyPermanentlyInvalidatedException
import java.io.File
import java.security.InvalidAlgorithmParameterException
import java.security.UnrecoverableKeyException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.algorithm.OpenPGPKeyVersion
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve
import org.pgpainless.key.generation.type.xdh_legacy.XDHLegacySpec

/** A phone with nothing but a folder and a finger. */
class Phone(private val directory: File) : ContextWrapper(null) {
    val finger = FakeFinger()

    /** The app started again: only the disk is left. */
    fun keystore(pinentry: Pinentry?) = Keystore(this, finger.sealing).also { it.pinentry = pinentry }

    override fun getNoBackupFilesDir() = directory
    val files get() = File(directory, "keystore").listFiles().orEmpty().sortedBy { it.name }
}

/** What happens to the fingers of the phone. */
class FakeFinger {
    internal val sealing = SoftSealing()

    /** What Android does when a finger is added. */
    fun changes() { sealing.broken = true }
    /** All of them removed. */
    fun removed() { sealing.delete(); sealing.enrolled = false }
}

/** As the one of the Keystore, but the finger is of the [Person]. */
internal class SoftSealing : SealingKey {
    var enrolled = true
    private var key: SecretKey? = null
    var broken = false

    override fun exists() = key != null
    override fun delete() { key = null; broken = false }
    override fun create() {
        if (!enrolled) throw InvalidAlgorithmParameterException()
        key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    }
    override fun encryptor(): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, good()) }
    override fun decryptor(iv: ByteArray): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, good(), GCMParameterSpec(128, iv)) }
    private fun good() = if (broken) throw KeyPermanentlyInvalidatedException() else key ?: throw UnrecoverableKeyException("missing")
}

/** Answers what it was told, in order, and writes down what it was asked. */
class Person : Pinentry {
    val passwords = ArrayDeque<String?>()
    /** The code of Android for each prompt; null accepts. Without any left, accepts. */
    val refusals = ArrayDeque<Int?>()
    val asked = ArrayList<String>()
    val asks = ArrayList<Ask>()
    /** Before answering. */
    var meanwhile: suspend () -> Unit = {}

    override suspend fun password(ask: Ask): CharArray? {
        asked += "password"; asks += ask
        meanwhile()
        check(passwords.isNotEmpty()) { "Nobody expected to be asked for a password" }
        return passwords.removeFirst()?.toCharArray()
    }

    override suspend fun finger(ask: Ask, cipher: Cipher): FingerAnswer {
        asked += "finger"; asks += ask
        meanwhile()
        return refusals.removeFirstOrNull()?.let { FingerAnswer.Refused(it, "code $it") } ?: FingerAnswer.Accepted(cipher)
    }

    fun forgetAsked(): List<String> = asked.toList().also { asked.clear(); asks.clear() }
}

/** A key without a password, or with one only on its subkeys. */
fun openKey(subkeys: String? = null): ByteArray {
    val ring = PGPainless.getInstance().buildKey(OpenPGPKeyVersion.v4)
        .setPrimaryKey(KeySpec.getBuilder(KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), KeyFlag.CERTIFY_OTHER, KeyFlag.SIGN_DATA))
        .addSubkey(KeySpec.getBuilder(KeyType.XDH_LEGACY(XDHLegacySpec._X25519), KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE))
        .addUserId("Synthetic <synthetic@example.invalid>").setExpirationDate(null).build().pgpSecretKeyRing
    if (subkeys == null) return ring.encoded
    val digests = BcPGPDigestCalculatorProvider()
    return ring.secretKeys.asSequence().filter { !it.isMasterKey }.fold(ring) { now, subkey ->
        val encryptor = BcPBESecretKeyEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256, digests.get(HashAlgorithmTags.SHA256), 0x60).build(subkeys.toCharArray())
        PGPSecretKeyRing.insertSecretKey(now, PGPSecretKey(subkey.extractPrivateKey(null), subkey.publicKey, digests.get(HashAlgorithmTags.SHA1), false, encryptor))
    }.encoded
}
