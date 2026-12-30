package org.kryptopass.openpgp

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.keystore.KeyOpener
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.Phone

class PublicKeysTest {
    private val directory: File = Files.createTempDirectory("kp-public-keys-").toFile()
    private val phone = Phone(directory)
    private val keyring = Keyring()
    private var people = PublicKeys(phone)

    @After fun clean() { directory.deleteRecursively() }

    private fun created(name: String) = keyring.create(UserId.parse("$name <$name@example.invalid>"), "one".toCharArray(), Expiry.Never)
    private fun certificate(key: ByteArray) = KeyOpener().derivePublicCertificate(key)

    private suspend fun startAgain() { people = PublicKeys(phone).also { it.load() } }

    @Test fun keepsVerifiesAndDeletes() = runBlocking {
        val ada = people.add(certificate(created("ada")))
        val eve = people.add(certificate(created("eve")))
        assertFalse(ada.verified)
        people.verify(ada.fingerprint)
        startAgain()
        assertEquals(mapOf(ada.fingerprint to true, eve.fingerprint to false), people.all.value.associate { it.fingerprint to it.verified })
        people.delete(ada.fingerprint)
        startAgain()
        assertEquals(listOf(eve.fingerprint), people.all.value.map { it.fingerprint })
    }

    @Test fun anOldCopyDoesNotUndoARevocation() = runBlocking {
        val key = created("ada")
        val old = certificate(key)
        val kept = people.add(old)
        people.verify(kept.fingerprint)
        people.add(certificate(keyring.revokeKey(key, "one".toCharArray())))
        assertTrue(keyring.inspect(people.all.value.single().certificate).revoked)
        people.add(old)
        startAgain()
        assertTrue(keyring.inspect(people.all.value.single().certificate).revoked)
        assertTrue(people.all.value.single().verified)
    }

    @Test fun neverKeepsAPrivateKey() = runBlocking {
        val failure = try { people.add(created("ada")); null } catch (failure: OpenPgpException) { failure }
        assertEquals(OpenPgpErrorCode.SECRET_KEY_NOT_ALLOWED, failure?.code)
        assertTrue(people.all.value.isEmpty())
        assertFalse(File(directory, "public-keys").exists())
    }

    @Test fun aDamagedOneDoesNotTakeTheOthers() = runBlocking {
        val ada = people.add(certificate(created("ada")))
        val eve = people.add(certificate(created("eve")))
        val files = File(directory, "public-keys")
        // The certificate of another person under this name would pass for hers.
        File(files, eve.fingerprint).copyTo(File(files, ada.fingerprint), overwrite = true)
        startAgain()
        assertEquals(listOf(eve.fingerprint), people.all.value.map { it.fingerprint })
        assertTrue(File(files, ada.fingerprint).exists())
    }
}
