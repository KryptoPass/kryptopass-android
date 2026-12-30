package org.kryptopass.openpgp

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.keystore.FingerState
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.KeyList
import org.kryptopass.keystore.KeyOpener
import org.kryptopass.keystore.KeyState
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.keystore.Person
import org.kryptopass.keystore.Phone
import org.kryptopass.keystore.ProtectedKey
import org.kryptopass.keystore.Protection
import org.kryptopass.keystore.openKey

/** The operations asking for the key by themselves, with invented keys and a finger that is not one. */
class OpenPgpTest {
    private val directory: File = Files.createTempDirectory("kp-openpgp-").toFile()
    private val phone = Phone(directory)
    private val person = Person()
    private var keystore = phone.keystore(person)
    private var pgp = OpenPgp(keystore)
    private val message = "synthetic message".toByteArray()
    private val ada = UserId.parse("Synthetic <synthetic@example.invalid>")

    private fun startAgain() { keystore = phone.keystore(person); pgp = OpenPgp(keystore) }

    @After fun clean() { directory.deleteRecursively() }

    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }

    private fun <T> KeyAnswer<T>.done(): T = when (this) {
        is KeyAnswer.Done -> value
        is KeyAnswer.Failed -> throw AssertionError("Failed", cause)
        else -> throw AssertionError("Not done: $this")
    }

    private suspend fun created(password: String = "one", expiry: Expiry = Expiry.Never) = pgp.create(ada, password.toCharArray(), expiry).done()
    private suspend fun now(at: Int = 0): ProtectedKey = (keystore.load() as KeyList.Ready).keys[at]
    private fun encrypted(key: ProtectedKey, text: ByteArray = message) = pgp.encrypt(text, listOf(OpenPgpRecipient(key.certificate, key.fingerprint)))

    @Test fun createsAndKeeps() = test {
        val password = "one".toCharArray()
        val key = pgp.create(ada, password, Expiry.fromDays(10)).done()
        assertTrue("The password is wiped", password.all { it == '\u0000' })
        assertEquals(KeyState.Open, key.state)
        assertArrayEquals(message, pgp.decrypt(encrypted(key), key).done())
        assertEquals(emptyList<String>(), person.asked)
        startAgain()
        person.passwords += "one"
        assertArrayEquals(message, pgp.decrypt(encrypted(key), now()).done())
        assertEquals("synthetic@example.invalid", pgp.inspect(key.certificate).userIds.single().email)
    }

    @Test fun aWholeListIsAskedForOnce() = test {
        val key = created()
        val texts = List(20) { "synthetic $it".toByteArray() }
        val list = texts.map { encrypted(key, it) }
        keystore.lockAll()
        person.passwords += "one"
        val read = pgp.reading(key) { reader -> list.map { assertEquals(1, reader.recipients(it).size); reader.decrypt(it) } }.done()
        texts.zip(read).forEach { (text, got) -> assertArrayEquals(text, got) }
        assertEquals(listOf("password"), person.asked)
    }

    @Test fun signsWhatOthersCanCheck() = test {
        val key = created()
        val signatures = pgp.signing(key) { signer -> List(3) { signer.sign(message) } }.done() + pgp.signStatement(message, key).done()
        signatures.forEach { assertTrue(pgp.verifyStatement(key.certificate, key.fingerprint, message, it)) }
        assertFalse(pgp.verifyStatement(key.certificate, key.fingerprint, "another".toByteArray(), signatures[0]))
    }

    @Test fun saysWhyItWasNotDone() = test {
        val key = created()
        val ciphertext = encrypted(key)
        keystore.lockAll()
        person.passwords += null
        assertEquals(KeyAnswer.Cancelled, pgp.decrypt(ciphertext, key))
        keystore.pinentry = null
        assertEquals(KeyAnswer.NeedsPerson, pgp.signStatement(message, key))
        assertEquals(KeyAnswer.NeedsPerson, pgp.renew(key, Expiry.Never))
        keystore.pinentry = person
        person.passwords += "one"
        assertEquals(KeyAnswer.Locked, pgp.reading(key) { reader -> reader.decrypt(ciphertext); keystore.lockAll(); reader.decrypt(ciphertext) })
        person.passwords += "one"
        val broken = pgp.decrypt(ciphertext.copyOf(ciphertext.size - 5), key)
        assertTrue((broken as KeyAnswer.Failed).cause is OpenPgpException)
    }

    @Test fun isRenewed() = test {
        val key = created(expiry = Expiry.fromDays(10))
        pgp.renew(key, Expiry.fromDays(100)).done()
        val info = pgp.inspect(now().certificate)
        assertTrue(info.expiresAt!!.time > System.currentTimeMillis() + 99L * 24 * 60 * 60 * 1000)
        assertTrue(info.canEncrypt)
        pgp.renew(now(), Expiry.Never).done()
        assertNull(pgp.inspect(now().certificate).expiresAt)
        assertEquals(emptyList<String>(), person.asked)
    }

    @Test fun theSubkeysThatExpireAreRenewedToo() = test {
        val keyring = Keyring()
        var encoded = keyring.create(ada, "one".toCharArray(), Expiry.Never)
        encoded = keyring.addSubkey(encoded, "one".toCharArray(), SubkeyUsage.SIGN, Expiry.fromDays(5))
        encoded = keyring.addSubkey(encoded, "one".toCharArray(), SubkeyUsage.AUTHENTICATE, Expiry.fromDays(5))
        encoded = keyring.revokeSubkey(encoded, "one".toCharArray(), keyring.inspect(encoded).subkeys.single { it.canAuthenticate }.fingerprint)
        val key = keystore.protect(encoded, Protection.Password("one".toCharArray())).done()
        pgp.renew(key, Expiry.fromDays(100)).done()
        val info = pgp.inspect(now().certificate)
        val later = System.currentTimeMillis() + 99L * 24 * 60 * 60 * 1000
        assertTrue(info.subkeys.single { !it.primary && it.canSign }.expiresAt!!.time > later)
        assertNull("One without an expiry does not get one", info.subkeys.single { it.canEncrypt }.expiresAt)
        assertTrue(info.subkeys.single { it.canAuthenticate }.run { revoked && expiresAt!!.time < later })
    }

    @Test fun aRevokedKeyOnlyReads() = test {
        val key = created()
        val before = encrypted(key)
        pgp.revoke(key).done()
        assertTrue(pgp.isRevoked(now().certificate) && pgp.inspect(now().certificate).revoked)
        assertArrayEquals(message, pgp.decrypt(before, now()).done())
        assertTrue(pgp.signStatement(message, now()) is KeyAnswer.Failed)
        assertTrue(pgp.revoke(now()) is KeyAnswer.Failed)
    }

    @Test fun changesThePasswordAlsoForTheFinger() = test {
        val key = created()
        keystore.remember(key).done(); person.forgetAsked()
        val new = "two".toCharArray()
        pgp.changePassword(key, new).done()
        assertTrue("The password is wiped", new.all { it == '\u0000' })
        assertEquals(listOf("finger"), person.forgetAsked())
        assertEquals(FingerState.Ready, keystore.fingerState(key).done())
        startAgain()
        assertEquals(KeyAnswer.WrongPassword, keystore.unlock(now(), "one".toCharArray()))
        keystore.unlock(now(), "two".toCharArray()).done()
        assertArrayEquals(message, pgp.decrypt(encrypted(now()), now()).done())
    }

    @Test fun createsAnotherWithTheSamePassword() = test {
        val first = created()
        val second = pgp.createLike(first, UserId.parse("Other <other@example.invalid>"), Expiry.Never).done()
        keystore.lockAll()
        person.passwords += "one"
        keystore.unlock(first).done()
        assertArrayEquals(message, pgp.decrypt(encrypted(second), second).done())
        assertEquals("One password opens both", listOf("password"), person.asked)
        // Nobody knows the password of this one, so nobody could open the new one.
        val finger = keystore.protect(openKey(), Protection.Finger).done()
        assertEquals(KeyAnswer.OnlyFinger, pgp.createLike(finger, ada, Expiry.Never))
    }

    @Test fun whatIsExportedIsStillLocked() = test {
        val key = created()
        val text = pgp.armored(keystore.export(key).done())
        assertTrue(text.decodeToString().startsWith("-----BEGIN PGP PRIVATE KEY BLOCK-----"))
        assertTrue(pgp.hasPassword(text) && pgp.hasPassword(openKey("sub")))
        assertFalse(pgp.hasPassword(openKey()))
        val opener = KeyOpener()
        try { opener.unlockPrivateKey(text, "two".toCharArray(), key.fingerprint); throw AssertionError() } catch (failure: OpenPgpException) {
            assertEquals(OpenPgpErrorCode.WRONG_PASSPHRASE, failure.code)
        }
        opener.unlockPrivateKey(text, "one".toCharArray(), key.fingerprint).close()
        // And what others get is never private.
        assertTrue(pgp.publicKeyArmored(text).startsWith("-----BEGIN PGP PUBLIC KEY BLOCK-----"))
        try { pgp.publicCertificate(text); throw AssertionError() } catch (failure: OpenPgpException) {
            assertEquals(OpenPgpErrorCode.SECRET_KEY_NOT_ALLOWED, failure.code)
        }
        assertNotNull(pgp.publicCertificate(key.certificate))
    }
}
