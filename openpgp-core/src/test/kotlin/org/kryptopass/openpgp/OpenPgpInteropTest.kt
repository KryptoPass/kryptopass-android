package org.kryptopass.openpgp

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Functional GnuPG ↔ PGPainless interoperability checks with synthetic, isolated keyrings. */
class OpenPgpInteropTest {
    @Test
    fun inspectsAndUnlocksProtectedGnuPgRsaKeyAndDerivesMatchingCertificate() = withGpgHome { gpg ->
        val key = gpg.generateProtectedRsaKey()
        try {
            val engine = OpenPgpEngine()
            val summary = engine.inspectPrivateKey(key.secretKey)
            assertEquals(key.fingerprint, summary.fingerprint)
            assertTrue(summary.hasSecretKey)
            assertTrue(summary.isPassphraseProtected)
            assertTrue(summary.canEncrypt)
            assertTrue(summary.userIds.contains(key.userId))

            val derived = engine.derivePublicCertificate(key.secretKey)
            try {
                val publicSummary = engine.inspectPublicCertificate(derived)
                assertEquals(key.fingerprint, publicSummary.fingerprint)
                assertFalse(publicSummary.hasSecretKey)
                assertFalse(publicSummary.isPassphraseProtected)
                assertTrue(publicSummary.canEncrypt)
                assertEquals(summary.userIds, publicSummary.userIds)
            } finally {
                derived.fill(0)
            }

            assertOpenPgpFailure(OpenPgpErrorCode.FINGERPRINT_MISMATCH) {
                engine.unlockPrivateKey(key.secretKey, PASSPHRASE.toCharArray(), "0".repeat(40))
            }
            assertOpenPgpFailure(OpenPgpErrorCode.WRONG_PASSPHRASE) {
                engine.unlockPrivateKey(key.secretKey, "incorrect synthetic passphrase".toCharArray(), key.fingerprint)
            }
            engine.unlockPrivateKey(key.secretKey, PASSPHRASE.toCharArray(), key.fingerprint).close()
        } finally {
            key.secretKey.fill(0)
        }
    }

    @Test
    fun engineAndGnuPgExchangeExactBinaryPlaintext() = withGpgHome { gpg ->
        val key = gpg.generateProtectedRsaKey()
        val engine = OpenPgpEngine()
        val plaintext = ByteArray(257) { ((it * 73) xor (it ushr 1)).toByte() }.also {
            it[0] = 0
            it[1] = 0xff.toByte()
            it[128] = 0
        }
        try {
            val publicCertificate = engine.derivePublicCertificate(key.secretKey)
            try {
                // PGPainless encrypts a binary payload that GnuPG decrypts using only this isolated home.
                val engineCiphertext = engine.encrypt(plaintext, publicCertificate, key.fingerprint)
                try {
                    val engineCiphertextFile = gpg.write("engine-message.pgp", engineCiphertext)
                    val gpgPlaintextFile = gpg.path("engine-message.out")
                    gpg.run(
                        "--passphrase-file", gpg.passphraseFile.absolutePath,
                        "--output", gpgPlaintextFile.absolutePath, "--decrypt", engineCiphertextFile.absolutePath,
                    )
                    assertArrayEquals(plaintext, gpgPlaintextFile.readBytes())

                    // GnuPG encrypts to the synthetic key; PGPainless decrypts the resulting bytes.
                    val plaintextFile = gpg.write("fixture-plaintext.bin", plaintext)
                    val gpgCiphertextFile = gpg.path("gpg-message.pgp")
                    gpg.run(
                        "--trust-model", "always", "--recipient", key.fingerprint,
                        "--output", gpgCiphertextFile.absolutePath, "--encrypt", plaintextFile.absolutePath,
                    )
                    val unlocked = engine.unlockPrivateKey(key.secretKey, PASSPHRASE.toCharArray(), key.fingerprint)
                    try {
                        val decrypted = engine.decrypt(gpgCiphertextFile.readBytes(), unlocked)
                        try {
                            assertArrayEquals(plaintext, decrypted)
                        } finally {
                            decrypted.fill(0)
                        }
                    } finally {
                        unlocked.close()
                    }
                } finally {
                    engineCiphertext.fill(0)
                }
            } finally {
                publicCertificate.fill(0)
            }
        } finally {
            key.secretKey.fill(0)
            plaintext.fill(0)
        }
    }

    @Test
    fun decryptsGnuPgMessageAddressedDirectlyToEncryptionCapablePrimaryRsaKey() = withGpgHome { gpg ->
        val key = gpg.generatePrimaryEncryptionRsaKey()
        val engine = OpenPgpEngine()
        val plaintext = ByteArray(311) { ((it * 59) xor (it ushr 2)).toByte() }.also {
            it[0] = 0
            it[1] = 0xff.toByte()
            it[it.lastIndex] = 0
        }
        val plaintextFile = gpg.write("primary-recipient-plaintext.bin", plaintext)
        val ciphertextFile = gpg.path("primary-recipient-message.pgp")
        var ciphertext: ByteArray? = null
        var unlocked: UnlockedOpenPgpKey? = null
        try {
            gpg.run(
                "--trust-model", "always", "--recipient", "${key.fingerprint}!",
                "--output", ciphertextFile.absolutePath, "--encrypt", plaintextFile.absolutePath,
            )
            ciphertext = ciphertextFile.readBytes()

            val passphrase = PASSPHRASE.toCharArray()
            val session = try {
                engine.unlockPrivateKey(key.secretKey, passphrase, key.fingerprint)
            } finally {
                passphrase.fill('\u0000')
            }
            unlocked = session
            val decrypted = engine.decrypt(ciphertext, session)
            try {
                assertArrayEquals("primary-key message round-trips", plaintext, decrypted)
            } finally {
                decrypted.fill(0)
            }
        } finally {
            unlocked?.close()
            ciphertext?.fill(0)
            plaintext.fill(0)
            key.secretKey.fill(0)
        }
    }

    @Test
    fun decryptsHistoricalMessageForExpiredEncryptionSubkeyAlongsideCurrentSubkey() = withGpgHome { gpg ->
        val key = gpg.generateExpiredAndCurrentEncryptionSubkeys()
        val engine = OpenPgpEngine()
        val subkeys = gpg.secretSubkeysFor(key.fingerprint)
        val expiredSubkey = subkeys.singleOrNull { it.validity == "e" }
        val currentSubkey = subkeys.singleOrNull { it.validity != "e" }
        assertTrue("synthetic fixture has one expired encryption subkey", expiredSubkey != null)
        assertTrue("synthetic fixture has one current encryption subkey", currentSubkey != null)

        val plaintext = ByteArray(509) { ((it * 47) xor (it ushr 1) xor 0x5a).toByte() }
        var ciphertext: ByteArray? = null
        var unlocked: UnlockedOpenPgpKey? = null
        try {
            val encryptedFile = gpg.encryptAtHistoricalTime(
                plaintext,
                checkNotNull(expiredSubkey).fingerprint,
                "expired-subkey-message",
            )
            ciphertext = encryptedFile.readBytes()

            val passphrase = PASSPHRASE.toCharArray()
            val session = try {
                engine.unlockPrivateKey(key.secretKey, passphrase, key.fingerprint)
            } finally {
                passphrase.fill('\u0000')
            }
            unlocked = session
            val decrypted = engine.decrypt(ciphertext, session)
            try {
                assertArrayEquals("expired-subkey message round-trips", plaintext, decrypted)
            } finally {
                decrypted.fill(0)
            }
        } finally {
            unlocked?.close()
            ciphertext?.fill(0)
            plaintext.fill(0)
            key.secretKey.fill(0)
        }
    }

    @Test
    fun decryptBufferGrowsPastInitialCapacityAndAtMaximumPlaintextLimit() = withGpgHome { gpg ->
        val key = gpg.generateProtectedRsaKey()
        val engine = OpenPgpEngine()
        val plaintexts = listOf(
            ByteArray(8 * 1024 + 1) { ((it * 73) xor (it ushr 3)).toByte() },
            ByteArray(OpenPgpEngine.MAX_PLAINTEXT_BYTES) { ((it * 37) xor (it ushr 5) xor 0xa5).toByte() },
        )
        val ciphertexts = mutableListOf<ByteArray>()
        var publicCertificate: ByteArray? = null
        var unlocked: UnlockedOpenPgpKey? = null
        try {
            val certificate = engine.derivePublicCertificate(key.secretKey)
            publicCertificate = certificate
            plaintexts.forEach { plaintext ->
                ciphertexts += engine.encrypt(plaintext, certificate, key.fingerprint)
            }

            val passphrase = PASSPHRASE.toCharArray()
            val session = try {
                engine.unlockPrivateKey(key.secretKey, passphrase, key.fingerprint)
            } finally {
                passphrase.fill('\u0000')
            }
            unlocked = session

            ciphertexts.forEachIndexed { index, ciphertext ->
                val decrypted = engine.decrypt(ciphertext, session)
                try {
                    assertArrayEquals("message ${plaintexts[index].size} bytes round-trips", plaintexts[index], decrypted)
                } finally {
                    decrypted.fill(0)
                }
            }
        } finally {
            unlocked?.close()
            ciphertexts.forEach { it.fill(0) }
            plaintexts.forEach { it.fill(0) }
            publicCertificate?.fill(0)
            key.secretKey.fill(0)
        }
    }

    @Test
    fun oneUnlockedSessionDecryptsManyDistinctMessagesAndStillChecksIntegrityAndClose() = withGpgHome { gpg ->
        val key = gpg.generateProtectedRsaKey()
        val engine = OpenPgpEngine()
        val plaintexts = (0 until SESSION_MESSAGE_COUNT).map { messageIndex ->
            ByteArray(1_024 + messageIndex * 13) { byteIndex ->
                ((messageIndex * 31 + byteIndex * 73) xor (byteIndex ushr 2)).toByte()
            }.also { it[0] = messageIndex.toByte() }
        }
        val ciphertexts = mutableListOf<ByteArray>()
        val decryptedMessages = mutableListOf<ByteArray>()
        var publicCertificate: ByteArray? = null
        var unlocked: UnlockedOpenPgpKey? = null
        try {
            val certificate = engine.derivePublicCertificate(key.secretKey)
            publicCertificate = certificate
            for (plaintext in plaintexts) {
                ciphertexts += engine.encrypt(plaintext, certificate, key.fingerprint)
            }
            // Exercise a recipient packet with a hidden key ID alongside normal PGPainless output.
            val hiddenRecipientPlaintext = gpg.write("session-hidden-recipient-plaintext.bin", plaintexts.last())
            val hiddenRecipientCiphertext = gpg.path("session-hidden-recipient-message.pgp")
            gpg.run(
                "--trust-model", "always", "--throw-keyids", "--recipient", key.fingerprint,
                "--output", hiddenRecipientCiphertext.absolutePath, "--encrypt",
                hiddenRecipientPlaintext.absolutePath,
            )
            ciphertexts.removeAt(ciphertexts.lastIndex).fill(0)
            ciphertexts += hiddenRecipientCiphertext.readBytes()

            val passphrase = PASSPHRASE.toCharArray()
            val unlockStarted = System.nanoTime()
            val session = try {
                engine.unlockPrivateKey(key.secretKey, passphrase, key.fingerprint)
            } finally {
                passphrase.fill('\u0000')
            }
            unlocked = session
            val unlockNanos = System.nanoTime() - unlockStarted

            val decryptStarted = System.nanoTime()
            for (ciphertext in ciphertexts) {
                decryptedMessages += engine.decrypt(ciphertext, session)
            }
            val decryptNanos = System.nanoTime() - decryptStarted

            assertEquals(SESSION_MESSAGE_COUNT, decryptedMessages.size)
            plaintexts.indices.forEach { index ->
                assertArrayEquals("message $index round-trips in one session", plaintexts[index], decryptedMessages[index])
            }

            val corrupted = ciphertexts.last().copyOf().also {
                it[it.lastIndex] = (it.last().toInt() xor 0x40).toByte()
            }
            try {
                assertOpenPgpFailureOneOf(
                    setOf(
                        OpenPgpErrorCode.INTEGRITY_FAILURE,
                        OpenPgpErrorCode.MALFORMED_CIPHERTEXT,
                        OpenPgpErrorCode.DECRYPTION_FAILED,
                    ),
                ) { engine.decrypt(corrupted, session) }
            } finally {
                corrupted.fill(0)
            }

            session.close()
            assertOpenPgpFailure(OpenPgpErrorCode.KEY_CLOSED) {
                engine.decrypt(ciphertexts.first(), session)
            }

            println(
                "OpenPGP session batch: messages=${ciphertexts.size}, " +
                    "unlockMs=${unlockNanos / 1_000_000.0}, " +
                    "totalDecryptMs=${decryptNanos / 1_000_000.0}",
            )
        } finally {
            unlocked?.close()
            decryptedMessages.forEach { it.fill(0) }
            ciphertexts.forEach { it.fill(0) }
            plaintexts.forEach { it.fill(0) }
            publicCertificate?.fill(0)
            key.secretKey.fill(0)
        }
    }

    @Test
    fun gnuPgEd25519AndCurve25519KeysInteroperateWhenHostGnuPgSupportsThem() = withGpgHome { gpg ->
        val key = gpg.generateCurve25519Key()
        val engine = OpenPgpEngine()
        val plaintext = ByteArray(83) { ((it * 19) xor 0xa5).toByte() }
        try {
            val summary = engine.inspectPrivateKey(key.secretKey)
            assertEquals(key.fingerprint, summary.fingerprint)
            assertTrue(summary.hasSecretKey)
            assertTrue(summary.isPassphraseProtected)
            assertTrue(summary.canEncrypt)

            val publicCertificate = engine.derivePublicCertificate(key.secretKey)
            try {
                assertEquals(key.fingerprint, engine.inspectPublicCertificate(publicCertificate).fingerprint)
                val engineCiphertext = engine.encrypt(plaintext, publicCertificate, key.fingerprint)
                try {
                    val protectedMessage = gpg.write("curve-engine-message.pgp", engineCiphertext)
                    val decryptedByGpg = gpg.path("curve-engine-message.out")
                    gpg.run(
                        "--passphrase-file", gpg.passphraseFile.absolutePath,
                        "--output", decryptedByGpg.absolutePath, "--decrypt", protectedMessage.absolutePath,
                    )
                    assertArrayEquals(plaintext, decryptedByGpg.readBytes())

                    val plaintextFile = gpg.write("curve-plaintext.bin", plaintext)
                    val gpgCiphertext = gpg.path("curve-gpg-message.pgp")
                    gpg.run(
                        "--trust-model", "always", "--recipient", key.fingerprint,
                        "--output", gpgCiphertext.absolutePath, "--encrypt", plaintextFile.absolutePath,
                    )
                    val unlocked = engine.unlockPrivateKey(key.secretKey, PASSPHRASE.toCharArray(), key.fingerprint)
                    try {
                        val decryptedByEngine = engine.decrypt(gpgCiphertext.readBytes(), unlocked)
                        try {
                            assertArrayEquals(plaintext, decryptedByEngine)
                        } finally {
                            decryptedByEngine.fill(0)
                        }
                    } finally {
                        unlocked.close()
                    }
                } finally {
                    engineCiphertext.fill(0)
                }
            } finally {
                publicCertificate.fill(0)
            }
        } finally {
            key.secretKey.fill(0)
            plaintext.fill(0)
        }
    }

    @Test
    fun rejectsPublicOnlyMultipleAndUnprotectedKeyMaterial() = withGpgHome { gpg ->
        val protected = gpg.generateProtectedRsaKey()
        val unprotected = gpg.generateUnprotectedRsaKey()
        val engine = OpenPgpEngine()
        val publicCertificate = gpg.exportPublic(protected.fingerprint)
        val multipleSecretKeys = gpg.exportSecretKeys()
        val unprotectedSecretKey = gpg.exportSecretKey(unprotected.fingerprint)
        try {
            assertOpenPgpFailure(OpenPgpErrorCode.PUBLIC_KEY_ONLY) {
                engine.unlockPrivateKey(publicCertificate, PASSPHRASE.toCharArray(), protected.fingerprint)
            }
            assertOpenPgpFailure(OpenPgpErrorCode.MULTIPLE_KEYS) {
                engine.inspectPrivateKey(multipleSecretKeys)
            }
            assertOpenPgpFailure(OpenPgpErrorCode.KEY_NOT_PROTECTED) {
                engine.inspectPrivateKey(unprotectedSecretKey)
            }
        } finally {
            protected.secretKey.fill(0)
            unprotected.secretKey.fill(0)
            publicCertificate.fill(0)
            multipleSecretKeys.fill(0)
            unprotectedSecretKey.fill(0)
        }
    }

    @Test
    fun rejectsWrongRecipientPlaintextCorruptionTruncationAndClosedSession() = withGpgHome { gpg ->
        val protected = gpg.generateProtectedRsaKey()
        val other = gpg.generateUnprotectedRsaKey()
        val engine = OpenPgpEngine()
        val publicCertificate = engine.derivePublicCertificate(protected.secretKey)
        val plaintext = "synthetic interop payload with binary tail\u0000\u00ff".toByteArray(Charsets.UTF_8)
        val engineCiphertext = engine.encrypt(plaintext, publicCertificate, protected.fingerprint)
        try {
            val plaintextFile = gpg.write("wrong-recipient-plaintext.bin", plaintext)
            val otherCiphertextFile = gpg.path("other-recipient.pgp")
            gpg.run(
                "--trust-model", "always", "--recipient", other.fingerprint,
                "--output", otherCiphertextFile.absolutePath, "--encrypt", plaintextFile.absolutePath,
            )
            val unlocked = engine.unlockPrivateKey(protected.secretKey, PASSPHRASE.toCharArray(), protected.fingerprint)
            try {
                assertOpenPgpFailure(OpenPgpErrorCode.FINGERPRINT_MISMATCH) {
                    engine.encrypt(plaintext, publicCertificate, other.fingerprint)
                }
                assertOpenPgpFailureOneOf(
                    setOf(
                        OpenPgpErrorCode.CIPHERTEXT_NOT_ENCRYPTED,
                        OpenPgpErrorCode.MALFORMED_CIPHERTEXT,
                        OpenPgpErrorCode.DECRYPTION_FAILED,
                    ),
                ) {
                    engine.decrypt(plaintext, unlocked)
                }
                val plainPacket = gpg.path("plaintext-packet.pgp")
                gpg.run("--output", plainPacket.absolutePath, "--store", plaintextFile.absolutePath)
                assertOpenPgpFailure(OpenPgpErrorCode.CIPHERTEXT_NOT_ENCRYPTED) {
                    engine.decrypt(plainPacket.readBytes(), unlocked)
                }
                assertOpenPgpFailure(OpenPgpErrorCode.WRONG_RECIPIENT) {
                    engine.decrypt(otherCiphertextFile.readBytes(), unlocked)
                }

                val corrupted = engineCiphertext.copyOf().also {
                    it[it.lastIndex] = (it.last().toInt() xor 0x40).toByte()
                }
                try {
                    assertOpenPgpFailureOneOf(
                        setOf(OpenPgpErrorCode.INTEGRITY_FAILURE, OpenPgpErrorCode.MALFORMED_CIPHERTEXT,
                            OpenPgpErrorCode.DECRYPTION_FAILED),
                    ) { engine.decrypt(corrupted, unlocked) }
                } finally {
                    corrupted.fill(0)
                }
                val truncated = engineCiphertext.copyOf(engineCiphertext.size - 7)
                try {
                    assertOpenPgpFailureOneOf(
                        setOf(OpenPgpErrorCode.INTEGRITY_FAILURE, OpenPgpErrorCode.MALFORMED_CIPHERTEXT,
                            OpenPgpErrorCode.DECRYPTION_FAILED),
                    ) { engine.decrypt(truncated, unlocked) }
                } finally {
                    truncated.fill(0)
                }
            } finally {
                unlocked.close()
            }
            val closed = engine.unlockPrivateKey(protected.secretKey, PASSPHRASE.toCharArray(), protected.fingerprint)
            closed.close()
            assertOpenPgpFailure(OpenPgpErrorCode.KEY_CLOSED) {
                engine.decrypt(engineCiphertext, closed)
            }
        } finally {
            protected.secretKey.fill(0)
            other.secretKey.fill(0)
            publicCertificate.fill(0)
            plaintext.fill(0)
            engineCiphertext.fill(0)
        }
    }

    @Test
    fun rejectsOversizedKeyPlaintextAndCiphertextBeforeProcessing() = withGpgHome { gpg ->
        val key = gpg.generateProtectedRsaKey()
        val engine = OpenPgpEngine()
        try {
            assertOpenPgpFailure(OpenPgpErrorCode.INVALID_INPUT) { engine.inspectPrivateKey(byteArrayOf()) }
            assertOpenPgpFailure(OpenPgpErrorCode.INPUT_TOO_LARGE) {
                engine.inspectPrivateKey(ByteArray(OpenPgpEngine.MAX_KEY_BYTES + 1))
            }
            assertOpenPgpFailure(OpenPgpErrorCode.PLAINTEXT_TOO_LARGE) {
                engine.encrypt(ByteArray(OpenPgpEngine.MAX_PLAINTEXT_BYTES + 1), byteArrayOf(1), "0".repeat(40))
            }
            val unlocked = engine.unlockPrivateKey(key.secretKey, PASSPHRASE.toCharArray(), key.fingerprint)
            try {
                assertOpenPgpFailure(OpenPgpErrorCode.CIPHERTEXT_TOO_LARGE) {
                    engine.decrypt(ByteArray(OpenPgpEngine.MAX_CIPHERTEXT_BYTES + 1), unlocked)
                }
            } finally {
                unlocked.close()
            }
        } finally {
            key.secretKey.fill(0)
        }
    }

    @Test
    fun statementsAreProvenBothWaysWithGnuPg() = withGpgHome { gpg ->
        val engine = OpenPgpEngine()
        val message = "device certificate".toByteArray()
        for (key in listOf(gpg.generateProtectedRsaKey(), gpg.generateCurve25519Key())) {
            val certificate = gpg.exportPublic(key.fingerprint)
            fun proven(signature: ByteArray, text: ByteArray = message) =
                engine.verifyStatement(certificate, key.fingerprint, text, signature)

            val ours = engine.signStatement(key.secretKey, PASSPHRASE.toCharArray(), key.fingerprint, message)
            val text = gpg.write("statement", message)
            gpg.run("--verify", gpg.write("ours.sig", ours).path, text.path)
            assertTrue(proven(ours))
            assertFalse(proven(ours, "another".toByteArray()))
            assertFalse("only one signature", proven(ours + ours))
            assertFalse(proven(ByteArray(40) { 7 }))

            fun theirs(name: String, vararg options: String): ByteArray {
                val out = gpg.path(name)
                gpg.run(*options, "--passphrase-file", gpg.passphraseFile.path, "--local-user", key.fingerprint,
                    "--output", out.path, "--detach-sign", text.path)
                return out.readBytes()
            }
            assertTrue(proven(theirs("theirs.sig", "--digest-algo", "SHA256")))
            assertFalse("a weak hash", proven(theirs("weak.sig", "--digest-algo", "SHA224")))
            assertOpenPgpFailure(OpenPgpErrorCode.WRONG_PASSPHRASE) {
                engine.signStatement(key.secretKey, "wrong".toCharArray(), key.fingerprint, message)
            }
        }
    }

    @Test
    fun anotherOrARevokedKeyProvesNothing() = withGpgHome { gpg ->
        val engine = OpenPgpEngine()
        val message = "device certificate".toByteArray()
        val key = gpg.generateCurve25519Key()
        val other = gpg.generateProtectedRsaKey()
        val signature = engine.signStatement(key.secretKey, PASSPHRASE.toCharArray(), key.fingerprint, message)
        assertFalse(engine.verifyStatement(gpg.exportPublic(other.fingerprint), other.fingerprint, message, signature))

        assertFalse(engine.isRevoked(gpg.exportPublic(key.fingerprint)))
        // GnuPG leaves the certificate it made with the key disarmed by a leading colon.
        val prepared = gpg.path("openpgp-revocs.d/${key.fingerprint}.rev").readText()
        gpg.run("--import", gpg.write("revoke.asc", prepared.replace(":-----BEGIN", "-----BEGIN").toByteArray()).path)
        val revoked = gpg.exportPublic(key.fingerprint)
        assertTrue(engine.isRevoked(revoked))
        assertFalse(engine.verifyStatement(revoked, key.fingerprint, message, signature))
    }

    @Test
    fun oneSigningSubkeyIsEnough() = withGpgHome { gpg ->
        val engine = OpenPgpEngine()
        val message = "device certificate".toByteArray()
        val key = gpg.generateCurve25519Key()
        gpg.run("--passphrase-file", gpg.passphraseFile.path, "--quick-add-key", key.fingerprint, "ed25519", "sign", "0")
        val secret = gpg.exportSecretKey(key.fingerprint)
        val signature = engine.signStatement(secret, PASSPHRASE.toCharArray(), key.fingerprint, message)
        assertTrue(engine.verifyStatement(gpg.exportPublic(key.fingerprint), key.fingerprint, message, signature))
        gpg.run("--verify", gpg.write("sub.sig", signature).path, gpg.write("statement", message).path)
        Unit
    }

    private fun withGpgHome(block: (GpgHome) -> Unit) {
        assumeTrue("GnuPG is required for real interoperability tests", GpgHome.isAvailable())
        GpgHome().use(block)
    }

    private fun assertOpenPgpFailure(expected: OpenPgpErrorCode, operation: () -> Any?) {
        val failure = try {
            operation()
            null
        } catch (exception: OpenPgpException) {
            exception
        }
        assertTrue("expected sanitized OpenPGP error $expected", failure != null)
        assertEquals(expected, failure?.code)
    }

    private fun assertOpenPgpFailureOneOf(expected: Set<OpenPgpErrorCode>, operation: () -> Any?) {
        val failure = try {
            operation()
            null
        } catch (exception: OpenPgpException) {
            exception
        }
        assertTrue("expected a sanitized OpenPGP error from $expected", failure != null)
        assertTrue("unexpected sanitized OpenPGP error ${failure?.code}", failure?.code?.let { it in expected } == true)
    }

    private data class SyntheticKey(val userId: String, val fingerprint: String, val secretKey: ByteArray)

    private data class SyntheticSubkey(val fingerprint: String, val validity: String)

    private class GpgHome : AutoCloseable {
        private val directory = Files.createTempDirectory("kryptopass-gpg-interop-").toFile()
        val passphraseFile = File(directory, "synthetic-passphrase")
        private var commandNumber = 0

        init {
            setPermissions(directory, OWNER_ONLY_DIRECTORY)
            passphraseFile.writeText(PASSPHRASE, Charsets.UTF_8)
            setPermissions(passphraseFile, OWNER_ONLY_FILE)
        }

        fun generateProtectedRsaKey(): SyntheticKey {
            val userId = "KryptoPass synthetic interop <interop@example.invalid>"
            run("--passphrase-file", passphraseFile.absolutePath,
                "--quick-generate-key", userId, "rsa2048", "cert,sign", "0")
            val fingerprint = fingerprintFor(userId)
            run("--passphrase-file", passphraseFile.absolutePath,
                "--quick-add-key", fingerprint, "rsa2048", "encr", "0")
            return SyntheticKey(userId, fingerprint, exportSecretKey(fingerprint))
        }

        fun generatePrimaryEncryptionRsaKey(): SyntheticKey {
            val userId = "KryptoPass synthetic primary encryption <primary@example.invalid>"
            run(
                "--passphrase-file", passphraseFile.absolutePath,
                "--quick-generate-key", userId, "rsa2048", "cert,sign,encr", "0",
            )
            val fingerprint = fingerprintFor(userId)
            run(
                "--passphrase-file", passphraseFile.absolutePath,
                "--quick-add-key", fingerprint, "rsa2048", "encr", "0",
            )
            return SyntheticKey(userId, fingerprint, exportSecretKey(fingerprint))
        }

        fun generateExpiredAndCurrentEncryptionSubkeys(): SyntheticKey {
            val userId = "KryptoPass synthetic historical subkey <history@example.invalid>"
            run(
                "--faked-system-time", HISTORICAL_KEY_CREATION_TIME,
                "--passphrase-file", passphraseFile.absolutePath,
                "--quick-generate-key", userId, "rsa2048", "cert,sign", "0",
            )
            val fingerprint = fingerprintFor(userId)
            run(
                "--faked-system-time", HISTORICAL_KEY_CREATION_TIME,
                "--passphrase-file", passphraseFile.absolutePath,
                "--quick-add-key", fingerprint, "rsa2048", "encr", "1d",
            )
            run(
                "--faked-system-time", CURRENT_SUBKEY_CREATION_TIME,
                "--passphrase-file", passphraseFile.absolutePath,
                "--quick-add-key", fingerprint, "rsa2048", "encr", "0",
            )
            return SyntheticKey(userId, fingerprint, exportSecretKey(fingerprint))
        }

        fun generateUnprotectedRsaKey(): SyntheticKey {
            val userId = "KryptoPass synthetic unprotected <unprotected@example.invalid>"
            run("--passphrase", "", "--quick-generate-key", userId, "rsa2048", "cert,sign", "0")
            val fingerprint = fingerprintFor(userId)
            run("--passphrase", "", "--quick-add-key", fingerprint, "rsa2048", "encr", "0")
            return SyntheticKey(userId, fingerprint, exportSecretKey(fingerprint))
        }

        fun generateCurve25519Key(): SyntheticKey {
            val userId = "KryptoPass synthetic curve interop <curve@example.invalid>"
            run("--passphrase-file", passphraseFile.absolutePath,
                "--quick-generate-key", userId, "ed25519", "cert,sign", "0")
            val fingerprint = fingerprintFor(userId)
            run("--passphrase-file", passphraseFile.absolutePath,
                "--quick-add-key", fingerprint, "cv25519", "encr", "0")
            return SyntheticKey(userId, fingerprint, exportSecretKey(fingerprint))
        }

        fun exportSecretKeys(): ByteArray = exportToMemory("--export-secret-keys")

        fun exportSecretKey(fingerprint: String): ByteArray =
            exportToMemory("--export-secret-keys", fingerprint)

        fun secretSubkeysFor(fingerprint: String): List<SyntheticSubkey> {
            val listing = run("--with-colons", "--fingerprint", "--list-secret-keys", fingerprint)
            val subkeys = mutableListOf<SyntheticSubkey>()
            var pendingValidity: String? = null
            for (line in listing.lineSequence()) {
                val fields = line.split(':')
                when (fields.firstOrNull()) {
                    "ssb" -> pendingValidity = fields.getOrNull(1)
                    "fpr" -> {
                        val validity = pendingValidity
                        if (validity != null) {
                            val subkeyFingerprint = fields.getOrNull(9)
                            if (subkeyFingerprint?.matches(Regex("[0-9A-Fa-f]{40}")) == true) {
                                subkeys += SyntheticSubkey(subkeyFingerprint.uppercase(), validity)
                            }
                            pendingValidity = null
                        }
                    }
                }
            }
            return subkeys
        }

        fun encryptAtHistoricalTime(plaintext: ByteArray, recipientFingerprint: String, name: String): File {
            val plaintextFile = write("$name.bin", plaintext)
            val ciphertextFile = path("$name.pgp")
            run(
                "--faked-system-time", HISTORICAL_ENCRYPTION_TIME,
                "--trust-model", "always", "--recipient", "$recipientFingerprint!",
                "--output", ciphertextFile.absolutePath, "--encrypt", plaintextFile.absolutePath,
            )
            return ciphertextFile
        }

        fun exportPublic(fingerprint: String): ByteArray =
            exportToMemory("--export", fingerprint)

        fun write(name: String, contents: ByteArray): File = path(name).also { it.writeBytes(contents) }

        fun path(name: String): File = File(directory, name)

        fun run(vararg arguments: String): String {
            val log = File(directory, "command-${++commandNumber}.log")
            val command = listOf(
                "gpg", "--homedir", directory.absolutePath, "--batch", "--no-tty", "--yes",
                "--no-options", "--pinentry-mode", "loopback",
            ) + arguments
            val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start()
            if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                process.waitFor(5, TimeUnit.SECONDS)
                throw AssertionError("isolated GnuPG command timed out")
            }
            if (process.exitValue() != 0) {
                // GnuPG diagnostics contain synthetic fixture metadata only; never include file contents.
                throw AssertionError(
                    "isolated GnuPG command failed with exit ${process.exitValue()}: " +
                        log.readLines().takeLast(6).joinToString(" | "),
                )
            }
            return log.readText(Charsets.UTF_8)
        }

        private fun fingerprintFor(userId: String): String {
            val listing = run("--with-colons", "--fingerprint", "--list-secret-keys", userId)
            val fingerprints = listing.lineSequence()
                .filter { it.startsWith("fpr:") }
                .mapNotNull { line ->
                    line.split(':').getOrNull(9)?.takeIf { it.matches(Regex("[0-9A-Fa-f]{40}")) }
                }
                .toList()
            assertTrue("GnuPG generated a v4 OpenPGP fingerprint", fingerprints.isNotEmpty())
            return fingerprints.first().uppercase()
        }

        /** Capture binary exports directly from stdout; private key bytes never become a file. */
        private fun exportToMemory(vararg exportArguments: String): ByteArray {
            val log = File(directory, "command-${++commandNumber}.log")
            val command = listOf(
                "gpg", "--homedir", directory.absolutePath, "--batch", "--no-tty", "--yes",
                "--no-options", "--pinentry-mode", "loopback", "--passphrase-file",
                passphraseFile.absolutePath, "--output", "-",
            ) + exportArguments
            val process = ProcessBuilder(command).redirectError(log).start()
            process.outputStream.close()
            val reader = Executors.newSingleThreadExecutor()
            val captured = reader.submit<ByteArray> { process.inputStream.use { it.readBytes() } }
            return try {
                if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    captured.cancel(true)
                    throw AssertionError("isolated GnuPG export timed out")
                }
                val bytes = captured.get(5, TimeUnit.SECONDS)
                if (process.exitValue() != 0) {
                    bytes.fill(0)
                    throw AssertionError(
                        "isolated GnuPG export failed with exit ${process.exitValue()}: " +
                            log.readLines().takeLast(6).joinToString(" | "),
                    )
                }
                assertTrue("synthetic GnuPG key export is within engine bounds", bytes.size <= OpenPgpEngine.MAX_KEY_BYTES)
                bytes
            } finally {
                reader.shutdownNow()
            }
        }

        override fun close() {
            // Terminate only the agent tied to this temporary home before removing it.
            try {
                val cleanupLog = File(directory, "agent-cleanup.log")
                val process = ProcessBuilder(
                    "gpgconf", "--homedir", directory.absolutePath, "--kill", "gpg-agent",
                ).redirectErrorStream(true).redirectOutput(cleanupLog).start()
                if (!process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) process.destroyForcibly()
            } catch (_: Exception) {
                // The private temporary home is still removed below if its agent exited already.
            }
            directory.deleteRecursively()
        }

        companion object {
            private const val COMMAND_TIMEOUT_SECONDS = 90L
            private const val HISTORICAL_KEY_CREATION_TIME = "20200101T000000!"
            private const val HISTORICAL_ENCRYPTION_TIME = "20200101T120000!"
            private const val CURRENT_SUBKEY_CREATION_TIME = "20200103T000000!"
            private val OWNER_ONLY_DIRECTORY = setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            )
            private val OWNER_ONLY_FILE = setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
            )

            fun isAvailable(): Boolean = try {
                val temporaryHome = Files.createTempDirectory("kryptopass-gpg-probe-").toFile()
                try {
                    setPermissions(temporaryHome, OWNER_ONLY_DIRECTORY)
                    val output = File(temporaryHome, "version.log")
                    val process = ProcessBuilder(
                        "gpg", "--no-options", "--homedir", temporaryHome.absolutePath, "--version",
                    ).redirectErrorStream(true).redirectOutput(output).start()
                    if (!process.waitFor(5, TimeUnit.SECONDS)) {
                        process.destroyForcibly()
                        false
                    } else {
                        process.exitValue() == 0
                    }
                } finally {
                    temporaryHome.deleteRecursively()
                }
            } catch (_: Exception) {
                false
            }

            private fun setPermissions(file: File, permissions: Set<PosixFilePermission>) {
                try {
                    Files.setPosixFilePermissions(file.toPath(), permissions)
                } catch (_: UnsupportedOperationException) {
                    file.setReadable(false, false)
                    file.setWritable(false, false)
                    file.setExecutable(false, false)
                    if (PosixFilePermission.OWNER_READ in permissions) file.setReadable(true, true)
                    if (PosixFilePermission.OWNER_WRITE in permissions) file.setWritable(true, true)
                    if (PosixFilePermission.OWNER_EXECUTE in permissions) file.setExecutable(true, true)
                }
            }
        }
    }

    private companion object {
        const val PASSPHRASE = "synthetic test passphrase only"
        const val SESSION_MESSAGE_COUNT = 64
    }
}
