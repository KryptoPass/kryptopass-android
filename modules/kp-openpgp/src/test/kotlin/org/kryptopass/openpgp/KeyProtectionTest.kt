package org.kryptopass.openpgp

import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.api.OpenPGPKey
import org.bouncycastle.openpgp.operator.bc.BcPBESecretKeyEncryptorBuilder
import org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.kryptopass.keystore.KeyOpener
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.KeyPart.Protection
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.algorithm.OpenPGPKeyVersion
import org.pgpainless.key.generation.KeySpec
import org.pgpainless.key.generation.type.KeyType
import org.pgpainless.key.generation.type.eddsa_legacy.EdDSALegacyCurve
import org.pgpainless.key.generation.type.rsa.RsaLength
import org.pgpainless.key.generation.type.xdh_legacy.XDHLegacySpec

/** Keys whose components are not all protected alike. */
class KeyProtectionTest {
    private val keys = KeyOpener()
    private val messages = Messages()
    private val statements = Statements()
    private val message = "synthetic message".toByteArray()

    private fun open(primary: KeyType = KeyType.EDDSA_LEGACY(EdDSALegacyCurve._Ed25519), subkey: KeyType = KeyType.XDH_LEGACY(XDHLegacySpec._X25519)): OpenPGPKey =
        PGPainless.getInstance().buildKey(OpenPGPKeyVersion.v4)
            .setPrimaryKey(KeySpec.getBuilder(primary, KeyFlag.CERTIFY_OTHER, KeyFlag.SIGN_DATA))
            .addSubkey(KeySpec.getBuilder(subkey, KeyFlag.ENCRYPT_COMMS, KeyFlag.ENCRYPT_STORAGE))
            .addUserId("Synthetic <synthetic@example.invalid>").setExpirationDate(null).build()

    /** With a password only on its subkeys. */
    private fun mixed(password: String): ByteArray {
        val digests = BcPGPDigestCalculatorProvider()
        val ring = open().pgpSecretKeyRing
        return ring.secretKeys.asSequence().filter { !it.isMasterKey }.fold(ring) { now, subkey ->
            val encryptor = BcPBESecretKeyEncryptorBuilder(SymmetricKeyAlgorithmTags.AES_256, digests.get(HashAlgorithmTags.SHA256), 0x60).build(password.toCharArray())
            PGPSecretKeyRing.insertSecretKey(now, PGPSecretKey(subkey.extractPrivateKey(null), subkey.publicKey, digests.get(HashAlgorithmTags.SHA1), false, encryptor))
        }.encoded
    }

    private fun encrypted(key: ByteArray): ByteArray {
        val fingerprint = keys.inspectPrivateKey(key).fingerprint
        return messages.encrypt(message, keys.derivePublicCertificate(key), fingerprint)
    }

    private fun fails(code: OpenPgpErrorCode, action: () -> Any?) {
        val failure = try { action(); null } catch (failure: OpenPgpException) { failure }
        assertEquals(code, failure?.code)
    }

    private fun worksLocked(original: OpenPGPKey) {
        val encoded = original.getEncoded()
        assertTrue(keys.parts(encoded).all { it.protection == Protection.None })
        val locked = keys.lockOpenParts(encoded, "new password".toCharArray())
        assertTrue(keys.parts(locked).all { it.protection == Protection.Passphrase })
        assertEquals(keys.parts(encoded).map { it.keygrip }, keys.parts(locked).map { it.keygrip })
        assertArrayEquals(original.toCertificate().getEncoded(), keys.derivePublicCertificate(locked))

        val fingerprint = keys.inspectPrivateKey(locked).fingerprint
        val ciphertext = encrypted(locked)
        fails(OpenPgpErrorCode.WRONG_PASSPHRASE) { keys.unlockPrivateKey(locked, "another".toCharArray(), fingerprint) }
        keys.unlockPrivateKey(locked, "new password".toCharArray(), fingerprint).use { key ->
            assertArrayEquals(message, messages.decrypt(ciphertext, key))
            val signature = statements.sign(key, message)
            assertTrue(statements.verify(keys.derivePublicCertificate(locked), fingerprint, message, signature))
        }
    }

    @Test fun aCurveKeyWithoutPasswordGetsOne() = worksLocked(open())

    @Test fun anRsaKeyWithoutPasswordGetsOne() = worksLocked(open(KeyType.RSA(RsaLength._2048), KeyType.RSA(RsaLength._2048)))

    @Test fun nothingIsDoneWithAKeyThatIsStillOpen() {
        val encoded = open().getEncoded()
        val fingerprint = open().getEncoded().let { "0".repeat(40) }
        fails(OpenPgpErrorCode.KEY_NOT_PROTECTED) { keys.inspectPrivateKey(encoded) }
        fails(OpenPgpErrorCode.KEY_NOT_PROTECTED) { keys.session(encoded, fingerprint) }
        fails(OpenPgpErrorCode.KEY_NOT_PROTECTED) { keys.inspectPrivateKey(mixed("one")) }
    }

    @Test fun eachPasswordOpensOnlyItsParts() {
        val encoded = mixed("one")
        assertEquals(setOf(Protection.None, Protection.Passphrase), keys.parts(encoded).map { it.protection }.toSet())
        val locked = keys.lockOpenParts(encoded, "two".toCharArray())
        val fingerprint = keys.inspectPrivateKey(locked).fingerprint
        val parts = keys.parts(locked)
        val ciphertext = encrypted(locked)
        keys.session(locked, fingerprint).use { key ->
            assertEquals(parts.filter { it.decrypts }.map { it.keygrip }.toSet(), keys.unlock(key, "one".toCharArray()))
            assertArrayEquals(message, messages.decrypt(ciphertext, key))
            fails(OpenPgpErrorCode.SUBKEY_LOCKED) { statements.sign(key, message) }
            assertEquals(parts.filter { it.primary }.map { it.keygrip }.toSet(), keys.unlock(key, "two".toCharArray()))
            statements.sign(key, message)
            assertEquals(parts.map { it.keygrip }.toSet(), key.openKeygrips)
        }
        keys.session(locked, fingerprint).use { key ->
            keys.unlock(key, "two".toCharArray())
            fails(OpenPgpErrorCode.SUBKEY_LOCKED) { messages.decrypt(ciphertext, key) }
            statements.sign(key, message)
        }
    }

    @Test fun aLentKeyIsOfNoUseAfterwards() {
        val locked = keys.lockOpenParts(open().getEncoded(), "one".toCharArray())
        val ciphertext = encrypted(locked)
        keys.unlockPrivateKey(locked, "one".toCharArray(), keys.inspectPrivateKey(locked).fingerprint).use { key ->
            val lent = key.lend()
            assertArrayEquals(message, messages.decrypt(ciphertext, lent))
            lent.close()
            fails(OpenPgpErrorCode.KEY_CLOSED) { messages.decrypt(ciphertext, lent) }
            fails(OpenPgpErrorCode.KEY_CLOSED) { statements.sign(lent, message) }
            assertArrayEquals(message, messages.decrypt(ciphertext, key))
            val again = key.lend()
            key.close()
            fails(OpenPgpErrorCode.KEY_CLOSED) { messages.decrypt(ciphertext, again) }
        }
    }

    @Test fun gnupgTakesWhatWeLocked() = gpg { run ->
        val locked = keys.lockOpenParts(open().getEncoded(), "one".toCharArray())
        val fingerprint = keys.inspectPrivateKey(locked).fingerprint
        run(locked, listOf("--passphrase", "one", "--import"))
        assertArrayEquals(message, run(encrypted(locked), listOf("--passphrase", "one", "--decrypt")))
        val signature = run(message, listOf("--passphrase", "one", "--local-user", fingerprint, "--detach-sign"))
        assertTrue(statements.verify(keys.derivePublicCertificate(locked), fingerprint, message, signature))
    }

    @Test fun withoutThePrimaryItStillReads() = gpg { run ->
        val locked = keys.lockOpenParts(open().getEncoded(), "one".toCharArray())
        val fingerprint = keys.inspectPrivateKey(locked).fingerprint
        run(locked, listOf("--passphrase", "one", "--import"))
        val subkeys = run(ByteArray(0), listOf("--passphrase", "one", "--export-secret-subkeys", fingerprint))
        assertEquals(Protection.Missing, keys.parts(subkeys).single { it.primary }.protection)
        keys.unlockPrivateKey(subkeys, "one".toCharArray(), fingerprint).use { key ->
            assertArrayEquals(message, messages.decrypt(encrypted(locked), key))
            fails(OpenPgpErrorCode.SIGNING_NOT_SUPPORTED) { statements.sign(key, message) }
        }
    }

    @Test fun anExpiredKeyStillReads() = gpg { run ->
        val then = listOf("--faked-system-time", "20200101T000000!", "--passphrase", "one")
        run(ByteArray(0), then + listOf("--quick-generate-key", "Old <old@example.invalid>", "ed25519", "cert,sign", "1y"))
        val fingerprint = run(ByteArray(0), listOf("--with-colons", "--list-secret-keys")).decodeToString().lineSequence().first { it.startsWith("fpr:") }.split(':')[9]
        run(ByteArray(0), then + listOf("--quick-add-key", fingerprint, "cv25519", "encr", "1y"))
        val ciphertext = run(message, listOf("--faked-system-time", "20200601T000000!", "--recipient", fingerprint, "--encrypt"))
        val expired = run(ByteArray(0), listOf("--passphrase", "one", "--export-secret-keys", fingerprint))
        assertTrue(keys.parts(expired).any { it.decrypts })
        keys.unlockPrivateKey(expired, "one".toCharArray(), fingerprint).use { assertArrayEquals(message, messages.decrypt(ciphertext, it)) }
    }

    /** An isolated GnuPG: what goes in, and its arguments. */
    private fun gpg(test: (run: (ByteArray, List<String>) -> ByteArray) -> Unit) {
        assumeTrue(runCatching { ProcessBuilder("gpg", "--version").redirectErrorStream(true).redirectOutput(File("/dev/null")).start().waitFor() == 0 }.getOrDefault(false))
        val home = Files.createTempDirectory("kp-gpg-").toFile()
        try {
            home.setReadable(false, false); home.setWritable(false, false); home.setExecutable(false, false)
            home.setReadable(true); home.setWritable(true); home.setExecutable(true)
            val input = File(home, "input"); val output = File(home, "output"); val log = File(home, "log")
            test { given, arguments ->
                input.writeBytes(given)
                val process = ProcessBuilder(listOf("gpg", "--homedir", home.path, "--batch", "--no-options", "--pinentry-mode", "loopback", "--trust-model", "always") + arguments)
                    .redirectInput(input).redirectOutput(output).redirectError(log).start()
                assertTrue("gpg took too long", process.waitFor(30, TimeUnit.SECONDS))
                assertEquals(log.readText(), 0, process.exitValue())
                output.readBytes()
            }
        } finally {
            ProcessBuilder("gpgconf", "--homedir", home.path, "--kill", "gpg-agent").start().waitFor(10, TimeUnit.SECONDS)
            home.deleteRecursively()
        }
    }
}
