package org.kryptopass.keystore

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The cases of README.md, with invented keys and a finger that is not one. */
class KeystoreTest {
    private val directory: File = Files.createTempDirectory("kp-keystore-").toFile()
    private val phone = Phone(directory)
    private val person = Person()
    private val opener = KeyOpener()
    private val pgp = Pgp()
    private val message = "synthetic message".toByteArray()
    private var store = fresh()

    /** The app started again: only the disk is left. */
    private fun fresh() = phone.keystore(person)

    @After fun clean() { directory.deleteRecursively() }

    private fun test(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }

    private fun <T> KeyAnswer<T>.done(): T = when (this) {
        is KeyAnswer.Done -> value
        is KeyAnswer.Failed -> throw AssertionError("Failed", cause)
        else -> throw AssertionError("Not done: $this")
    }

    private fun locked(password: String) = opener.lockOpenParts(openKey(), password.toCharArray())
    private suspend fun kept(password: String) = store.protect(locked(password), Protection.Password(password.toCharArray())).done()
    private suspend fun state(at: Int = 0) = (store.load() as KeyList.Ready).keys[at].state
    private suspend fun finger(key: ProtectedKey) = store.fingerState(key).done()
    private fun encrypted(key: ProtectedKey) = pgp.encrypt(message, key.certificate)

    private suspend fun reads(key: ProtectedKey) {
        val ciphertext = encrypted(key)
        assertArrayEquals(message, store.use(key, Need.Read(pgp.recipients(ciphertext))) { pgp.decrypt(ciphertext, it.opened) }.done())
    }

    private suspend fun signs(key: ProtectedKey) {
        val signature = store.use(key, Need.Sign) { pgp.sign(it.opened, message) }.done()
        assertTrue(pgp.verify(key.certificate, message, signature))
    }

    @Test fun isOpenUntilItIsLocked() = test {
        assertEquals(KeyList.Ready(emptyList()), store.load())
        val key = kept("one")
        assertEquals(KeyState.Open, state())
        reads(key); signs(key)
        assertEquals(emptyList<String>(), person.asked)
        store.lockAll()
        assertEquals(KeyState.Locked, state())
        person.passwords += listOf("wrong", "one")
        reads(key); reads(key); signs(key)
        assertEquals(listOf("password", "password"), person.asked)
        assertEquals(listOf(false, true), person.asks.map { it.wrong })
    }

    @Test fun isKeptAfterStartingAgain() = test {
        val encoded = locked("one")
        val key = store.protect(encoded, Protection.Password("one".toCharArray())).done()
        // Whoever brought it clears theirs.
        encoded.fill(0)
        store.lockAll()
        person.passwords += "one"
        reads(key)
        store = fresh()
        assertEquals(KeyState.Locked, state())
        person.passwords += "one"
        reads(key)
    }

    @Test fun theWrongPasswordKeepsNothing() = test {
        assertEquals(KeyAnswer.WrongPassword, store.protect(locked("one"), Protection.Password("two".toCharArray())))
        assertEquals(KeyList.Ready(emptyList()), store.load())
        assertEquals(emptyList<File>(), phone.files)
    }

    @Test fun neverWritesAPartWithoutPassword() = test {
        assertTrue(store.protect(openKey(), Protection.AsItIs) is KeyAnswer.Failed)
        assertTrue(store.protect(openKey("one"), Protection.AsItIs) is KeyAnswer.Failed)
        assertEquals(emptyList<File>(), phone.files)
        val key = kept("one")
        val before = phone.files.single().readBytes()
        assertTrue(store.replace(key, openKey()) is KeyAnswer.Failed)
        assertArrayEquals(before, phone.files.single().readBytes())
    }

    @Test fun aKeyWithoutPasswordCanGetOne() = test {
        val key = store.protect(openKey(), Protection.Password("new".toCharArray())).done()
        assertTrue(key.hasPassword)
        assertTrue(key.parts.all { it.protection == KeyPart.Protection.Passphrase })
        store.lockAll()
        person.passwords += "new"
        reads(key); signs(key)
    }

    @Test fun aKeyWithoutPasswordOpensOnlyWithTheFinger() = test {
        val key = store.protect(openKey(), Protection.Finger).done()
        assertFalse(key.hasPassword)
        store = fresh(); person.forgetAsked()
        reads(key); signs(key)
        assertEquals(listOf("finger"), person.asked)
        assertEquals(KeyAnswer.OnlyFinger, store.forget(key))
        store.lockAll()
        person.refusals += 7
        assertEquals(KeyAnswer.Refused(7, "code 7"), store.unlock(key))
        person.refusals += 10
        assertEquals(KeyAnswer.Cancelled, store.unlock(key))
        reads(key)
    }

    @Test fun aKeyWithoutPasswordIsLostWithTheFingers() = test {
        val key = store.protect(openKey(), Protection.Finger).done()
        store.lockAll(); phone.finger.changes()
        assertEquals(KeyAnswer.Lost, store.unlock(key))
        assertEquals(KeyAnswer.Lost, store.unlockWithFinger(key))
        // It is said, and nothing is deleted.
        assertEquals(1, (fresh().load() as KeyList.Ready).keys.size)
        store.remove(key).done()
        assertEquals(emptyList<File>(), phone.files)
    }

    @Test fun withoutTheFingerItIsNotKept() = test {
        person.refusals += 10
        assertEquals(KeyAnswer.Cancelled, store.protect(openKey(), Protection.Finger))
        phone.finger.removed()
        assertEquals(KeyAnswer.NoFinger, store.protect(openKey(), Protection.Finger))
        assertEquals(emptyList<File>(), phone.files)
        assertEquals(KeyList.Ready(emptyList()), store.load())
    }

    @Test fun eachPartIsAskedForOnlyWhenItIsNeeded() = test {
        val key = store.protect(openKey("sub"), Protection.Finger).done()
        assertEquals(KeyState.Partial, state())
        assertTrue(key.hasPassword)
        store.lockAll(); person.forgetAsked()
        person.passwords += "sub"
        reads(key)
        assertEquals(listOf("password"), person.forgetAsked())
        assertEquals(KeyState.Partial, state())
        signs(key)
        assertEquals(listOf("finger"), person.forgetAsked())
        assertEquals(KeyState.Open, state())
        // Both passwords, and the one that nobody knows is not lost.
        store.remember(key).done()
        store.lockAll(); person.forgetAsked()
        reads(key); signs(key)
        assertEquals(listOf("finger"), person.asked)
    }

    @Test fun theFingerOpensOnlyIfItIsOn() = test {
        val key = kept("one")
        assertEquals(FingerState.Off, finger(key))
        assertEquals(1, phone.files.size)
        store.lockAll()
        assertEquals(KeyAnswer.NotRemembered(FingerState.Off), store.unlockWithFinger(key))
        person.passwords += "one"
        store.remember(key).done()
        assertEquals(listOf("password", "finger"), person.forgetAsked())
        store = fresh()
        reads(key)
        assertEquals(listOf("finger"), person.forgetAsked())
        store.lockAll()
        store.unlockWithFinger(key).done()
        store.forget(key).done()
        assertEquals(FingerState.Off, finger(key))
        assertEquals(1, phone.files.size)
    }

    @Test fun afterTheFingerComesThePassword() = test {
        val key = kept("one")
        store.remember(key).done(); store.lockAll(); person.forgetAsked()
        person.refusals += 7; person.passwords += "one"
        reads(key)
        assertEquals(listOf("finger", "password"), person.asked)
        assertEquals(7, person.asks.last().finger?.code)
        assertEquals(FingerState.Ready, finger(key))
    }

    @Test fun newFingersAreAskedForAfterThePassword() = test {
        val key = kept("one")
        store.remember(key).done(); store.lockAll(); phone.finger.changes(); person.forgetAsked()
        assertEquals(FingerState.FingersChanged, finger(key))
        person.passwords += "one"
        reads(key)
        assertEquals(listOf("password", "finger"), person.forgetAsked())
        assertEquals(FingerState.Ready, finger(key))
        // The same with a screen of its own, and this time the person does not want it.
        store.lockAll(); phone.finger.changes(); person.refusals += 10
        store.unlock(key, "one".toCharArray()).done()
        assertEquals(FingerState.Off, finger(key))
    }

    @Test fun aTypedPasswordIsCheckedAlsoWhenItIsOpen() = test {
        val key = kept("one")
        assertEquals(KeyAnswer.WrongPassword, store.unlock(key, "two".toCharArray()))
        store.unlock(key, "one".toCharArray()).done()
        store.lockAll()
        assertEquals(KeyAnswer.WrongPassword, store.unlock(key, "two".toCharArray()))
        assertEquals(KeyState.Locked, state())
    }

    @Test fun lockingWhileAskingWins() = test {
        val key = kept("one")
        store.remember(key).done()
        // The prompt of the finger, and then the password.
        for (refusal in listOf(null, 7)) {
            store.lockAll(); person.forgetAsked()
            var takenAway = false
            val shown = CompletableDeferred<Unit>()
            person.refusals.clear(); refusal?.let { person.refusals += it }
            person.meanwhile = { if (person.asked.last() == "password" || refusal == null) { shown.complete(Unit); try { awaitCancellation() } finally { takenAway = true } } }
            runBlocking(Dispatchers.Default) {
                val answer = async { store.unlock(key) }
                shown.await()
                store.lockAll()
                assertEquals(KeyAnswer.Locked, answer.await())
            }
            person.meanwhile = {}
            assertTrue(takenAway)
            assertEquals(KeyState.Locked, state())
        }
    }

    @Test fun lockingWhileItIsUsedWins() = test {
        val key = kept("one")
        val ciphertext = encrypted(key)
        assertEquals(KeyAnswer.Locked, store.use(key, Need.Read()) { pgp.decrypt(ciphertext, it.opened); store.lockAll(); pgp.decrypt(ciphertext, it.opened) })
        person.passwords += "one"
        assertEquals(KeyAnswer.Locked, store.use(key, Need.Change) { it.change { _, _ -> }; store.lockAll(); it.change { _, _ -> } })
    }

    @Test fun whatWasLentIsOfNoUseAfterwards() = test {
        val key = kept("one")
        val ciphertext = encrypted(key)
        lateinit var lent: OneUseKey
        lateinit var opened: OpenKey
        store.use(key, Need.Read()) { lent = it; opened = it.opened }.done()
        try { lent.opened; fail() } catch (_: IllegalStateException) {}
        try { pgp.decrypt(ciphertext, opened); fail() } catch (_: OpenPgpException) {}
        // The password is only for changing it.
        assertTrue(store.use(key, Need.Read()) { it.change { _, _ -> } } is KeyAnswer.Failed)
        val failed = store.use(key, Need.Read()) { throw IllegalArgumentException() }
        assertTrue((failed as KeyAnswer.Failed).cause is IllegalArgumentException)
        reads(key)
    }

    @Test fun withNobodyInFrontItDoesNotAsk() = test {
        val key = kept("one")
        store.pinentry = null
        reads(key)
        store.lockAll()
        assertEquals(KeyAnswer.NeedsPerson, store.unlock(key))
    }

    @Test fun severalAtOnceAskOnce() = test {
        val key = kept("one")
        store.lockAll()
        person.passwords += "one"
        runBlocking(Dispatchers.Default) { List(8) { async { reads(key) } }.awaitAll() }
        assertEquals(listOf("password"), person.asked)
    }

    @Test fun aKeyIsRenewedAndChangesPassword() = test {
        val key = kept("one")
        store.remember(key).done()
        val renewed = store.use(key, Need.Change) { it.change { locked, password -> pgp.renew(locked, password, 30) } }.done()
        store.replace(key, renewed).done()
        assertEquals(FingerState.Ready, finger(key))
        reads(key)
        val changed = store.use(key, Need.Change) { it.change { locked, password -> pgp.changePassword(locked, password, "two".toCharArray()) } }.done()
        assertEquals(KeyAnswer.WrongPassword, store.replace(key, changed, "three".toCharArray()))
        person.forgetAsked()
        store.replace(key, changed, "two".toCharArray()).done()
        assertEquals(listOf("finger"), person.forgetAsked())
        reads(key)
        store = fresh()
        reads(key)
        assertEquals(listOf("finger"), person.forgetAsked())
        store.lockAll()
        assertEquals(KeyAnswer.WrongPassword, store.unlock(key, "one".toCharArray()))
        store.unlock(key, "two".toCharArray()).done()
    }

    @Test fun aRevokedKeyStillReadsWhatItHad() = test {
        val whole = kept("one"); val subkey = kept("two")
        val ciphertexts = listOf(whole, subkey).map(::encrypted)
        store.replace(whole, store.use(whole, Need.Change) { it.change { locked, password -> pgp.revoke(locked, password) } }.done()).done()
        store.replace(subkey, store.use(subkey, Need.Change) {
            it.change { locked, password -> pgp.revokeSubkey(locked, password) }
        }.done()).done()
        store = fresh()
        val keys = (store.load() as KeyList.Ready).keys
        person.passwords += listOf("one", "two")
        keys.zip(ciphertexts).forEach { (key, ciphertext) ->
            assertArrayEquals(message, store.use(key, Need.Read()) { pgp.decrypt(ciphertext, it.opened) }.done())
            // Nothing new goes to it.
            try { encrypted(key); fail() } catch (_: OpenPgpException) {}
        }
        assertTrue(store.use(keys[0], Need.Sign) { pgp.sign(it.opened, message) } is KeyAnswer.Failed)
        signs(keys[1])
    }

    @Test fun aSubkeyAddedToAKeyWithoutPasswordIsOfTheFinger() = test {
        val key = store.protect(openKey(), Protection.Finger).done()
        val more = store.use(key, Need.Change) { it.change { locked, password -> pgp.addSigningSubkey(locked, password) } }.done()
        store.replace(key, more).done()
        val now = (store.load() as KeyList.Ready).keys.single()
        assertEquals(3, now.fingerOnly.size)
        store = fresh(); person.forgetAsked()
        signs(now); reads(now)
        assertEquals(listOf("finger"), person.asked)
    }

    @Test fun whatIsExportedOpensWithItsPassword() = test {
        val key = kept("one")
        store.lockAll()
        val exported = store.export(key).done()
        assertEquals(emptyList<String>(), person.asked)
        opener.unlockPrivateKey(exported, "one".toCharArray(), key.fingerprint).close()
        // Outside this phone nobody could open it.
        assertEquals(KeyAnswer.OnlyFinger, store.export(store.protect(openKey(), Protection.Finger).done()))
    }

    @Test fun severalKeysDoNotMix() = test {
        val first = kept("one"); val second = kept("two")
        val keys = List(8) { store.protect(locked("many"), Protection.AsItIs).done() }
        assertEquals(10, (store.load() as KeyList.Ready).keys.size)
        store = fresh()
        assertEquals(listOf(first, second).map { it.fingerprint } + keys.map { it.fingerprint }, (store.load() as KeyList.Ready).keys.map { it.fingerprint })
        person.passwords += listOf("one", "two", "many")
        reads(first)
        assertEquals(listOf(KeyState.Open, KeyState.Locked), listOf(state(0), state(1)))
        reads(second); store.lock(first)
        assertEquals(listOf(KeyState.Locked, KeyState.Open), listOf(state(0), state(1)))
        // The same password for others is typed once.
        reads(keys[0]); reads(keys[1])
        assertEquals(List(3) { "password" }, person.asked)
        store.remove(second).done()
        assertEquals(9, (fresh().load() as KeyList.Ready).keys.size)
        assertTrue(store.unlock(second) is KeyAnswer.Failed)
        assertTrue(store.protect(locked("one").also { store.protect(it, Protection.AsItIs).done() }, Protection.AsItIs) is KeyAnswer.Failed)
    }

    @Test fun neverSaysThatAKeyIsStillOpenWhileLocking() = test {
        kept("one"); kept("two")
        var seen: List<KeyState>? = null
        runBlocking(Dispatchers.Default) {
            val watch = launch { store.keys.collect { now -> if (seen != null) seen = seen!! + (now as KeyList.Ready).keys.map { it.state } } }
            seen = emptyList()
            store.lockAll()
            watch.cancel()
        }
        assertFalse(KeyState.Open in seen!!)
        assertEquals(listOf(KeyState.Locked, KeyState.Locked), listOf(state(0), state(1)))
    }

    @Test fun damagedIsNotEmpty() = test {
        kept("one")
        val file = phone.files.single()
        val good = file.readBytes()
        val bad = good.copyOf(good.size - 1)
        file.writeBytes(bad)
        store = fresh()
        assertTrue(store.load() is KeyList.Damaged)
        assertTrue(store.protect(locked("two"), Protection.AsItIs) is KeyAnswer.Failed)
        assertArrayEquals(bad, phone.files.single().readBytes())
        file.writeBytes(good)
        assertTrue(store.load() is KeyList.Ready)
    }

    @Test fun theFileOfAnotherKeyDoesNotOpen() = test {
        val first = kept("one"); val second = kept("two")
        store.remember(first).done(); store.remember(second).done()
        val files = phone.files.filter { it.name.startsWith("finger-") }.associateBy { it.name.removePrefix("finger-") }
        files.getValue(first.fingerprint).copyTo(files.getValue(second.fingerprint), overwrite = true)
        store = fresh()
        assertFalse(store.unlockWithFinger(second) is KeyAnswer.Done)
        assertEquals(KeyState.Locked, state(1))
    }
}
