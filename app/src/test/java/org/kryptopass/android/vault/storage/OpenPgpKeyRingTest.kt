package org.kryptopass.android.vault.storage

import androidx.biometric.BiometricPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.android.security.AeadKeyProvider
import org.kryptopass.android.security.PreparedAead
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Ring behaviour over an in-memory record file and a software AES-GCM stand-in for Keystore. */
class OpenPgpKeyRingTest {
    private val file = MemoryRingFile()
    private val keys = FakeKeys()
    private val ring = OpenPgpKeyRing(file, keys, OpenPgpKeyStoreProfile.NORMAL)

    @Test
    fun firstIdentityIsSealedInTheRingWithOneAuthentication() {
        assertEquals(emptyList<String>(), held())
        assertEquals(AddIdentityOutcome.Added, add(1))

        assertEquals(1, keys.authentications)
        val record = file.record!!
        assertArrayEquals("KPRG".toByteArray(), record.copyOf(4))
        assertEquals(1, record[4].toInt())
        assertFalse(String(record, Charsets.ISO_8859_1).contains(String(secretKey(1), Charsets.ISO_8859_1)))
        assertEquals(listOf(fingerprint(1)), held())
        assertFalse(file.marked)
        assertFalse(file.reserved)
        val blocks = unlock()
        assertArrayEquals(secretKey(1), blocks.single().bytes)
        blocks.wipeAll()
    }

    @Test
    fun holdsEightInOrderAndRefusesDuplicatesAndANinth() {
        (1..8).forEach { assertEquals(AddIdentityOutcome.Added, add(it)) }
        assertEquals((1..8).map(::fingerprint), held())
        val before = file.record!!.copyOf()

        assertEquals(AddIdentityOutcome.Refused(AddIdentityRefusal.DUPLICATE), add(3))
        assertEquals(AddIdentityOutcome.Refused(AddIdentityRefusal.LIMIT), add(9))
        assertArrayEquals(before, file.record)
        assertEquals(1, keys.createCalls)
        unlock().also { blocks -> (1..8).forEach { assertArrayEquals(secretKey(it), blocks[it - 1].bytes) } }.wipeAll()
    }

    @Test
    fun replaceRememberAndRemoveKeepTheOtherBlocks() {
        (1..3).forEach { add(it) }
        var blocks = unlock()
        val remembered = RememberedPassphrase("pw".toByteArray(), true, setOf("A".repeat(40)), emptyList())
        commit(success(ring.prepareRemembered(blocks, mapOf(fingerprint(2) to remembered))))
        blocks = unlock()
        commit(success(ring.prepareReplace(blocks, fingerprint(3), byteArrayOf(7, 7), byteArrayOf(8))))
        blocks = unlock()
        assertArrayEquals(byteArrayOf(7, 7), blocks[2].bytes)
        commit(success(ring.prepareRemove(blocks, fingerprint(1))))

        assertEquals(listOf(fingerprint(2), fingerprint(3)), held())
        blocks = unlock()
        assertArrayEquals(secretKey(2), blocks[0].bytes)
        assertArrayEquals("pw".toByteArray(), blocks[0].remembered!!.bytes)
        assertNull(blocks[1].remembered)
        blocks.wipeAll()
    }

    @Test
    fun cancelledOrFailedFirstWriteLeavesNothingButAnUncertainOneKeepsItsKey() {
        assertEquals(AddIdentityOutcome.Cancelled, runBlocking { add(1) { null } })
        assertNothingStored()

        file.failNextWrite = true
        assertEquals(AddIdentityOutcome.Failed(SecurityError.STORAGE_FAILURE), add(1))
        assertNothingStored()

        file.writeThenFailNextWrite = true
        assertEquals(AddIdentityOutcome.Failed(SecurityError.STORAGE_FAILURE), add(1))
        assertTrue(keys.hasKey())
        assertEquals(listOf(fingerprint(1)), held())
        assertFalse(file.marked)
    }

    @Test
    fun failedReplacementKeepsTheAliasAndThePreviousSet() {
        add(1)
        val before = file.record!!.copyOf()
        file.failNextWrite = true

        assertEquals(AddIdentityOutcome.Failed(SecurityError.STORAGE_FAILURE), add(2))
        assertEquals(AddIdentityOutcome.Cancelled, runBlocking { add(2) { null } })

        assertArrayEquals(before, file.record)
        assertTrue(keys.hasKey())
        assertEquals(listOf(fingerprint(1)), held())
    }

    @Test
    fun aFirstWriteCutOffByProcessDeathIsCleanedUpAndCanBeRetried() {
        file.marked = true
        keys.createKey(OpenPgpKeyStoreProfile.NORMAL.keyProfileId)

        assertEquals(emptyList<String>(), held())
        assertNothingStored()
        assertEquals(AddIdentityOutcome.Added, add(1))
    }

    @Test
    fun aFirstWriteInProgressIsNotDisturbed() {
        val outcome = runBlocking {
            add(1) { crypto ->
                assertEquals(emptyList<String>(), held())
                assertTrue(keys.hasKey())
                assertEquals(SecurityResult.Failure(SecurityError.INVALID_OPERATION), ring.removeAll())
                keys.authorize(crypto)
            }
        }
        assertEquals(AddIdentityOutcome.Added, outcome)
        assertEquals(listOf(fingerprint(1)), held())
    }

    @Test
    fun removingTheLastIdentityDeletesRecordThenAliasAndResumesAfterAnInterruption() {
        add(1)
        keys.failNextDelete = true

        assertEquals(SecurityResult.Failure(SecurityError.BACKEND_UNAVAILABLE), ring.removeAll())
        assertNull(file.record)
        assertTrue(keys.hasKey())

        assertEquals(emptyList<String>(), held())
        assertNothingStored()
        assertEquals(AddIdentityOutcome.Added, add(2))
        assertEquals(SecurityResult.Success(Unit), ring.removeAll())
        assertNothingStored()
    }

    @Test
    fun aRemovalCutOffBeforeTheRecordWasDeletedKeepsTheKeys() {
        add(1)
        file.marked = true

        assertEquals(listOf(fingerprint(1)), held())
        assertTrue(keys.hasKey())
        assertFalse(file.marked)
    }

    @Test
    fun unexplainedAliasOrRecordIsRefusedWithoutRepair() {
        keys.createKey(OpenPgpKeyStoreProfile.NORMAL.keyProfileId)
        assertEquals(SecurityResult.Failure(SecurityError.PROFILE_MISMATCH), ring.readIdentities())
        assertEquals(AddIdentityOutcome.Failed(SecurityError.PROFILE_MISMATCH), add(1))
        assertTrue(keys.hasKey())

        keys.deleteKey(OpenPgpKeyStoreProfile.NORMAL.keyProfileId)
        add(1)
        keys.deleteKey(OpenPgpKeyStoreProfile.NORMAL.keyProfileId)
        val record = file.record!!.copyOf()
        assertEquals(SecurityResult.Failure(SecurityError.PROFILE_MISMATCH), ring.readIdentities())
        assertArrayEquals(record, file.record)
        assertEquals(2, keys.createCalls)
    }

    @Test
    fun otherVersionsAndTamperedRecordsFailWithoutBeingRewritten() {
        add(1)
        val good = file.record!!.copyOf()

        file.record = good.copyOf().also { it[4] = 2 }
        assertEquals(SecurityResult.Failure(SecurityError.CORRUPT_RECORD), ring.readIdentities())

        val tampered = good.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        file.record = tampered
        val read = success(ring.prepareUnlockAll())
        val cipher = keys.authorize(read.cryptoObject)
        assertEquals(SecurityResult.Failure(SecurityError.CRYPTO_FAILURE), read.finish(cipher))
        assertArrayEquals(tampered, file.record)
        assertTrue(keys.hasKey())
    }

    @Test
    fun aWritePreparedBeforeAnotherOneIsRejected() {
        add(1)
        val blocks = unlock()
        val stale = success(ring.prepareReplace(blocks, fingerprint(1), byteArrayOf(9), byteArrayOf(9)))
        val staleCipher = keys.authorize(stale.cryptoObject)
        add(2)

        assertEquals(SecurityResult.Failure(SecurityError.INVALID_OPERATION), stale.finish(staleCipher))
        assertEquals(listOf(fingerprint(1), fingerprint(2)), held())
    }

    @Test
    fun secretPayloadBuffersAreWiped() {
        add(1)
        add(2)
        unlock().wipeAll()
        success(ring.prepareReplace(unlock(), fingerprint(1), byteArrayOf(9), byteArrayOf(9))).close()

        assertTrue(keys.secretBuffers.size >= 3)
        assertTrue(keys.secretBuffers.all { buffer -> buffer.all { it == 0.toByte() } })
    }

    @Test
    fun anInvalidatedKeyOrAnotherProfileNeverOpensOrReplacesTheRecord() {
        add(1)
        val record = file.record!!.copyOf()
        keys.nextDecryptFailure = SecurityError.KEY_INVALIDATED
        assertEquals(SecurityResult.Failure(SecurityError.KEY_INVALIDATED), ring.prepareUnlockAll())

        val other = OpenPgpKeyRing(file, keys, OpenPgpKeyStoreProfile.SYNTHETIC_DEBUG)
        val read = success(other.prepareUnlockAll())
        assertEquals(
            SecurityResult.Failure(SecurityError.CRYPTO_FAILURE),
            read.finish(keys.authorize(read.cryptoObject)),
        )
        assertArrayEquals(record, file.record)
        assertEquals(1, keys.createCalls)
    }

    @Test
    fun anUnauthenticatedCipherWritesNothing() {
        assertEquals(
            AddIdentityOutcome.Failed(SecurityError.AUTHENTICATION_REQUIRED),
            runBlocking { add(1) { it.cipher } },
        )
        assertNothingStored()
    }

    @Test
    fun aFailingCloseStillDeletesTheNewKeyAndReleasesTheReservation() {
        keys.closeThrows = true

        assertEquals(AddIdentityOutcome.Cancelled, runBlocking { add(1) { null } })
        assertNothingStored()
    }

    private fun fingerprint(index: Int) = index.toString().padStart(40, '0')

    private fun secretKey(index: Int) = ByteArray(64) { (index * 17 + it).toByte() }

    private suspend fun add(index: Int, authenticate: suspend (BiometricPrompt.CryptoObject) -> Cipher?) =
        ring.addIdentity(secretKey(index), byteArrayOf(index.toByte(), 1), fingerprint(index), authenticate)

    private fun add(index: Int): AddIdentityOutcome = runBlocking { add(index) { keys.authorize(it) } }

    private fun held() = success(ring.readIdentities()).map { it.fingerprint }

    private fun unlock(): List<ProtectedKeyBlock> {
        val read = success(ring.prepareUnlockAll())
        return success(read.finish(keys.authorize(read.cryptoObject)))
    }

    private fun commit(write: PendingKeyRingWrite) {
        success(write.finish(keys.authorize(write.cryptoObject)))
    }

    private fun assertNothingStored() {
        assertNull(file.record)
        assertFalse(keys.hasKey())
        assertFalse(file.marked)
        assertFalse(file.reserved)
    }

    private fun <T> success(result: SecurityResult<T>): T {
        assertNotNull(result)
        return when (result) {
            is SecurityResult.Success -> result.value
            is SecurityResult.Failure -> error("Expected success, got ${result.code}")
        }
    }

    private class MemoryRingFile : KeyRingFile {
        var record: ByteArray? = null
        var marked = false
        var reserved = false
        var failNextWrite = false
        var writeThenFailNextWrite = false

        override fun read(): SecurityResult<ByteArray?> = SecurityResult.Success(record?.copyOf())

        override fun reserve(): SecurityResult<KeyRingReservation> {
            if (reserved) return SecurityResult.Failure(SecurityError.INVALID_OPERATION)
            reserved = true
            return SecurityResult.Success(object : KeyRingReservation {
                private var closed = false
                override fun close() {
                    if (!closed) reserved = false
                    closed = true
                }
            })
        }

        override fun create(record: ByteArray) = write(record, replacing = false)

        override fun replace(record: ByteArray) = write(record, replacing = true)

        private fun write(value: ByteArray, replacing: Boolean): SecurityResult<Unit> {
            if ((record != null) != replacing) {
                return SecurityResult.Failure(if (replacing) SecurityError.NOT_FOUND else SecurityError.ALREADY_EXISTS)
            }
            if (failNextWrite) {
                failNextWrite = false
                return SecurityResult.Failure(SecurityError.STORAGE_FAILURE)
            }
            record = value.copyOf()
            if (writeThenFailNextWrite) {
                writeThenFailNextWrite = false
                return SecurityResult.Failure(SecurityError.STORAGE_FAILURE)
            }
            return SecurityResult.Success(Unit)
        }

        override fun delete(): SecurityResult<Unit> {
            record = null
            return SecurityResult.Success(Unit)
        }

        override fun markUnsealedAlias(): SecurityResult<Unit> {
            marked = true
            return SecurityResult.Success(Unit)
        }

        override fun unsealedAliasMarked() = marked

        override fun clearUnsealedAliasMark() {
            marked = false
        }
    }

    private class FakeKeys : AeadKeyProvider {
        private var key: ByteArray? = null
        private val prepared = mutableListOf<FakePrepared>()
        val secretBuffers = mutableListOf<ByteArray>()
        var createCalls = 0
        var authentications = 0
        var failNextDelete = false
        var closeThrows = false
        var nextDecryptFailure: SecurityError? = null

        fun hasKey() = key != null

        fun authorize(crypto: BiometricPrompt.CryptoObject): Cipher {
            authentications++
            val operation = prepared.first { it.cryptoObject === crypto }
            operation.authorized = true
            return operation.cipher
        }

        override fun containsKey(profileId: ProfileId): SecurityResult<Boolean> = SecurityResult.Success(hasKey())

        override fun createKey(profileId: ProfileId): SecurityResult<Unit> {
            if (hasKey()) return SecurityResult.Failure(SecurityError.PROFILE_MISMATCH)
            createCalls++
            key = ByteArray(32).also(SecureRandom()::nextBytes)
            return SecurityResult.Success(Unit)
        }

        override fun prepareEncrypt(profileId: ProfileId, aad: ByteArray) =
            prepare(Cipher.ENCRYPT_MODE, ByteArray(12).also(SecureRandom()::nextBytes), aad)

        override fun prepareDecrypt(profileId: ProfileId, iv: ByteArray, aad: ByteArray) =
            nextDecryptFailure?.let { error ->
                nextDecryptFailure = null
                SecurityResult.Failure(error)
            } ?: prepare(Cipher.DECRYPT_MODE, iv, aad)

        override fun deleteKey(profileId: ProfileId): SecurityResult<Unit> {
            if (failNextDelete) {
                failNextDelete = false
                return SecurityResult.Failure(SecurityError.BACKEND_UNAVAILABLE)
            }
            key = null
            return SecurityResult.Success(Unit)
        }

        private fun prepare(mode: Int, iv: ByteArray, aad: ByteArray): SecurityResult<PreparedAead> {
            val secret = key ?: return SecurityResult.Failure(SecurityError.PROFILE_MISMATCH)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, SecretKeySpec(secret, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            return SecurityResult.Success(FakePrepared(cipher, mode, iv.copyOf()).also(prepared::add))
        }

        private inner class FakePrepared(val cipher: Cipher, private val mode: Int, private val nonce: ByteArray) : PreparedAead {
            var authorized = false
            override val iv: ByteArray get() = nonce.copyOf()
            override val cryptoObject = BiometricPrompt.CryptoObject(cipher)

            override fun finish(authenticatedCipher: Cipher, input: ByteArray): SecurityResult<ByteArray> {
                if (!authorized) return SecurityResult.Failure(SecurityError.AUTHENTICATION_REQUIRED)
                if (mode == Cipher.ENCRYPT_MODE) secretBuffers += input
                return try {
                    val output = cipher.doFinal(input)
                    if (mode == Cipher.DECRYPT_MODE) secretBuffers += output
                    SecurityResult.Success(output)
                } catch (_: Exception) {
                    SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
                }
            }

            override fun close() {
                if (closeThrows) throw IllegalStateException("test close fault")
            }
        }
    }
}
