package org.kryptopass.android.security

import androidx.biometric.BiometricPrompt
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EncryptedProfileStoreTest {
    @Test
    fun createAndReadPersistOnlyCiphertextAndRequirePerOperationAuthentication() {
        val profile = profile("main")
        val plaintext = "sensitive-local-material-9324".toByteArray(Charsets.UTF_8)
        val records = MemoryRecords()
        val keys = FakeAeadKeyProvider()
        val store = EncryptedProfileStore(records, keys)

        val pendingWrite = success(store.prepareCreateNew(profile, secret(plaintext)))
        assertNull(records.record(profile))
        assertEquals(1, keys.createCalls)
        assertEquals(
            SecurityResult.Failure(SecurityError.AUTHENTICATION_REQUIRED),
            pendingWrite.finish(pendingWrite.cryptoObject.cipher!!),
        )
        assertNull(records.record(profile))
        assertEquals(0, keys.contains(profile))

        val secondWrite = success(store.prepareCreateNew(profile, secret(plaintext)))
        keys.authorizeLastOperation()
        val writeCipher = secondWrite.cryptoObject.cipher!!
        assertEquals(SecurityResult.Success(Unit), secondWrite.finish(writeCipher))
        assertEquals(SecurityResult.Failure(SecurityError.INVALID_OPERATION), secondWrite.finish(writeCipher))

        val ciphertextRecord = records.record(profile)
        assertNotNull(ciphertextRecord)
        assertFalse(containsSubsequence(ciphertextRecord!!, plaintext))

        val firstRead = success(store.prepareLoadExisting(profile))
        assertEquals(
            SecurityResult.Failure(SecurityError.AUTHENTICATION_REQUIRED),
            firstRead.finish(firstRead.cryptoObject.cipher!!),
        )

        val secondRead = success(store.prepareLoadExisting(profile))
        keys.authorizeLastOperation()
        val recovered = success(secondRead.finish(secondRead.cryptoObject.cipher!!))
        assertEquals(SecurityResult.Success(plaintext.size), recovered.useBorrowed { it.size })
        assertArrayEquals(plaintext, success(recovered.useBorrowed { it.copyOf() }))
        recovered.close()
    }

    @Test
    fun closeCancelsPendingWriteAndStorageFailureRollsBackNewKeyAndRecord() {
        val profile = profile("cancelled")
        val records = MemoryRecords()
        val keys = FakeAeadKeyProvider()
        val store = EncryptedProfileStore(records, keys)

        val pending = success(store.prepareCreateNew(profile, secret(byteArrayOf(1, 2, 3))))
        val prepared = keys.lastPrepared!!
        val ownedMaterial = secret(byteArrayOf(4, 5, 6))
        val wipePending = success(store.prepareCreateNew(profile("cancel-wipe"), ownedMaterial))
        val wipePrepared = keys.lastPrepared!!
        pending.close()
        pending.close()
        wipePending.close()

        assertTrue(prepared.closed)
        assertTrue(wipePrepared.closed)
        assertEquals(0, keys.contains(profile))
        assertNull(records.record(profile))
        assertEquals(
            SecurityResult.Failure(SecurityError.CLOSED),
            ownedMaterial.useBorrowed { it.size },
        )

        val failureProfile = profile("write-fail")
        records.failNextCreate = true
        val failingMaterial = secret(byteArrayOf(7, 8, 9))
        val failing = success(store.prepareCreateNew(failureProfile, failingMaterial))
        keys.authorizeLastOperation()
        assertEquals(
            SecurityResult.Failure(SecurityError.STORAGE_FAILURE),
            failing.finish(failing.cryptoObject.cipher!!),
        )
        assertEquals(0, keys.contains(failureProfile))
        assertNull(records.record(failureProfile))
        assertEquals(
            SecurityResult.Failure(SecurityError.CLOSED),
            failingMaterial.useBorrowed { it.size },
        )

        val ambiguousProfile = profile("ambiguous-write")
        val ambiguousMaterial = secret("commit-may-have-landed".toByteArray())
        val ambiguous = success(store.prepareCreateNew(ambiguousProfile, ambiguousMaterial))
        records.writeThenFailNextCreate = true
        keys.authorizeLastOperation()
        assertEquals(
            SecurityResult.Failure(SecurityError.STORAGE_FAILURE),
            ambiguous.finish(ambiguous.cryptoObject.cipher!!),
        )
        assertNotNull(records.record(ambiguousProfile))
        assertEquals(1, keys.contains(ambiguousProfile))
        assertEquals(
            SecurityResult.Failure(SecurityError.CLOSED),
            ambiguousMaterial.useBorrowed { it.size },
        )

        val recoveryRead = success(store.prepareLoadExisting(ambiguousProfile))
        keys.authorizeLastOperation()
        val recovered = success(recoveryRead.finish(recoveryRead.cryptoObject.cipher!!))
        assertArrayEquals(
            "commit-may-have-landed".toByteArray(),
            success(recovered.useBorrowed { it.copyOf() }),
        )
        recovered.close()
    }

    @Test
    fun throwingPreparedCloseStillWipesMaterialDeletesKeyAndReleasesReservation() {
        val profile = profile("close-throws")
        val records = MemoryRecords()
        val keys = FakeAeadKeyProvider()
        val store = EncryptedProfileStore(records, keys)
        val material = secret(byteArrayOf(0x21, 0x22, 0x23))
        keys.closeThrowsOnNextPrepared = true

        val pending = success(store.prepareCreateNew(profile, material))
        val prepared = keys.lastPrepared!!
        pending.close()

        assertTrue(prepared.closed)
        assertEquals(SecurityResult.Failure(SecurityError.CLOSED), material.useBorrowed { it.size })
        assertEquals(0, keys.contains(profile))
        assertNull(records.record(profile))
        assertFalse(records.isReserved(profile))
    }

    @Test
    fun missingCorruptAndInvalidatedRecordsNeverCreateReplacementKeys() {
        val missingProfile = profile("missing")
        val records = MemoryRecords()
        val keys = FakeAeadKeyProvider()
        val store = EncryptedProfileStore(records, keys)

        assertEquals(
            SecurityResult.Failure(SecurityError.NOT_FOUND),
            store.prepareLoadExisting(missingProfile),
        )
        assertEquals(0, keys.createCalls)
        records.failNextRead = true
        assertEquals(
            SecurityResult.Failure(SecurityError.STORAGE_FAILURE),
            store.prepareLoadExisting(missingProfile),
        )
        assertEquals(0, keys.createCalls)

        val corruptProfile = profile("corrupt")
        records.put(corruptProfile, byteArrayOf(0x01, 0x02, 0x03))
        assertEquals(
            SecurityResult.Failure(SecurityError.CORRUPT_RECORD),
            store.prepareLoadExisting(corruptProfile),
        )
        assertEquals(0, keys.createCalls)
        assertEquals(0, keys.contains(corruptProfile))

        val unsupportedVersionProfile = profile("unsupported-version")
        val unsupportedVersion = ByteArray(38)
        byteArrayOf(0x4b, 0x50, 0x53, 0x52).copyInto(unsupportedVersion)
        unsupportedVersion[4] = 2
        records.put(unsupportedVersionProfile, unsupportedVersion)
        assertEquals(
            SecurityResult.Failure(SecurityError.CORRUPT_RECORD),
            store.prepareLoadExisting(unsupportedVersionProfile),
        )
        assertEquals(0, keys.createCalls)

        val invalidatedProfile = profile("invalidated")
        val writer = success(
            store.prepareCreateNew(invalidatedProfile, secret(byteArrayOf(4, 5, 6))),
        )
        keys.authorizeLastOperation()
        success(writer.finish(writer.cryptoObject.cipher!!))
        val createCallsBeforeLoad = keys.createCalls
        keys.nextDecryptFailure = SecurityError.KEY_INVALIDATED

        assertEquals(
            SecurityResult.Failure(SecurityError.KEY_INVALIDATED),
            store.prepareLoadExisting(invalidatedProfile),
        )
        assertEquals(createCallsBeforeLoad, keys.createCalls)
        assertEquals(1, keys.contains(invalidatedProfile))
        assertNotNull(records.record(invalidatedProfile))
    }

    @Test
    fun wrongProfileAndTamperedCiphertextFailAuthenticationWithoutRepair() {
        val owner = profile("owner")
        val other = profile("other")
        val records = MemoryRecords()
        val keys = FakeAeadKeyProvider()
        val store = EncryptedProfileStore(records, keys)

        val writer = success(store.prepareCreateNew(owner, secret("bound-to-owner".toByteArray())))
        keys.authorizeLastOperation()
        success(writer.finish(writer.cryptoObject.cipher!!))
        val ownerRecord = records.record(owner)!!
        records.put(other, ownerRecord)
        keys.installTestKey(other)

        val wrongProfileRead = success(store.prepareLoadExisting(other))
        keys.authorizeLastOperation()
        assertEquals(
            SecurityResult.Failure(SecurityError.CRYPTO_FAILURE),
            wrongProfileRead.finish(wrongProfileRead.cryptoObject.cipher!!),
        )
        assertEquals(1, keys.createCalls)

        val tampered = ownerRecord.copyOf()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0x40).toByte()
        records.put(owner, tampered)
        val tamperedRead = success(store.prepareLoadExisting(owner))
        keys.authorizeLastOperation()
        assertEquals(
            SecurityResult.Failure(SecurityError.CRYPTO_FAILURE),
            tamperedRead.finish(tamperedRead.cryptoObject.cipher!!),
        )
        assertEquals(1, keys.createCalls)
        assertArrayEquals(tampered, records.record(owner))
    }

    @Test
    fun duplicateCreateAndWrongCipherDoNotOverwriteExistingProfile() {
        val profile = profile("no-overwrite")
        val records = MemoryRecords()
        val keys = FakeAeadKeyProvider()
        val store = EncryptedProfileStore(records, keys)

        val writer = success(store.prepareCreateNew(profile, secret(byteArrayOf(1, 3, 3, 7))))
        assertEquals(
            SecurityResult.Failure(SecurityError.ALREADY_EXISTS),
            store.prepareCreateNew(profile, secret(byteArrayOf(8, 8, 8))),
        )
        assertEquals(1, keys.createCalls)
        keys.authorizeLastOperation()
        success(writer.finish(writer.cryptoObject.cipher!!))
        val original = records.record(profile)!!

        assertEquals(
            SecurityResult.Failure(SecurityError.ALREADY_EXISTS),
            store.prepareCreateNew(profile, secret(byteArrayOf(9, 9, 9))),
        )
        assertEquals(1, keys.createCalls)
        assertArrayEquals(original, records.record(profile))

        val another = profile("wrong-cipher")
        val pending = success(store.prepareCreateNew(another, secret(byteArrayOf(2, 4, 6))))
        keys.authorizeLastOperation()
        val unrelatedCipher = Cipher.getInstance("AES/GCM/NoPadding")
        assertEquals(
            SecurityResult.Failure(SecurityError.CRYPTO_FAILURE),
            pending.finish(unrelatedCipher),
        )
        assertNull(records.record(another))
        assertEquals(0, keys.contains(another))
    }

    private class MemoryRecords : AtomicProfileRecords {
        private val values = mutableMapOf<ProfileId, ByteArray>()
        private val reserved = mutableSetOf<ProfileId>()
        var failNextRead = false
        var failNextCreate = false
        var writeThenFailNextCreate = false

        override fun read(profileId: ProfileId): SecurityResult<ByteArray?> {
            if (failNextRead) {
                failNextRead = false
                return SecurityResult.Failure(SecurityError.STORAGE_FAILURE)
            }
            return SecurityResult.Success(values[profileId]?.copyOf())
        }

        override fun reserveCreate(profileId: ProfileId): SecurityResult<ProfileCreationReservation> {
            if (!reserved.add(profileId)) {
                return SecurityResult.Failure(SecurityError.ALREADY_EXISTS)
            }
            return SecurityResult.Success(object : ProfileCreationReservation {
                private var closed = false

                override fun close() {
                    if (!closed) {
                        closed = true
                        reserved.remove(profileId)
                    }
                }
            })
        }

        override fun createAtomically(
            profileId: ProfileId,
            record: ByteArray,
        ): SecurityResult<Unit> {
            if (failNextCreate) {
                failNextCreate = false
                return SecurityResult.Failure(SecurityError.STORAGE_FAILURE)
            }
            if (writeThenFailNextCreate) {
                writeThenFailNextCreate = false
                values[profileId] = record.copyOf()
                return SecurityResult.Failure(SecurityError.STORAGE_FAILURE)
            }
            if (profileId !in reserved) {
                return SecurityResult.Failure(SecurityError.STORAGE_FAILURE)
            }
            if (values.containsKey(profileId)) {
                return SecurityResult.Failure(SecurityError.ALREADY_EXISTS)
            }
            values[profileId] = record.copyOf()
            return SecurityResult.Success(Unit)
        }

        fun record(profileId: ProfileId): ByteArray? = values[profileId]?.copyOf()

        fun put(profileId: ProfileId, record: ByteArray) {
            values[profileId]?.fill(0)
            values[profileId] = record.copyOf()
        }

        fun isReserved(profileId: ProfileId): Boolean = profileId in reserved
    }

    private class FakeAeadKeyProvider : AeadKeyProvider {
        private val testKey = ByteArray(32) { (it * 7 + 11).toByte() }
        private val keys = mutableMapOf<ProfileId, ByteArray>()
        var createCalls = 0
            private set
        var nextDecryptFailure: SecurityError? = null
        var closeThrowsOnNextPrepared = false
        var lastPrepared: TestPreparedAead? = null
            private set

        override fun containsKey(profileId: ProfileId): SecurityResult<Boolean> =
            SecurityResult.Success(keys.containsKey(profileId))

        override fun createKey(profileId: ProfileId): SecurityResult<Unit> {
            if (keys.containsKey(profileId)) {
                return SecurityResult.Failure(SecurityError.PROFILE_MISMATCH)
            }
            createCalls += 1
            keys[profileId] = testKey.copyOf()
            return SecurityResult.Success(Unit)
        }

        override fun prepareEncrypt(
            profileId: ProfileId,
            aad: ByteArray,
        ): SecurityResult<PreparedAead> {
            val key = keys[profileId] ?: return SecurityResult.Failure(SecurityError.PROFILE_MISMATCH)
            val iv = ByteArray(12).also(SecureRandom()::nextBytes)
            return prepare(profileId, key, iv, aad, Cipher.ENCRYPT_MODE)
        }

        override fun prepareDecrypt(
            profileId: ProfileId,
            iv: ByteArray,
            aad: ByteArray,
        ): SecurityResult<PreparedAead> {
            nextDecryptFailure?.let { error ->
                nextDecryptFailure = null
                return SecurityResult.Failure(error)
            }
            val key = keys[profileId] ?: return SecurityResult.Failure(SecurityError.PROFILE_MISMATCH)
            return prepare(profileId, key, iv, aad, Cipher.DECRYPT_MODE)
        }

        override fun deleteKey(profileId: ProfileId): SecurityResult<Unit> {
            keys.remove(profileId)?.fill(0)
            return SecurityResult.Success(Unit)
        }

        fun authorizeLastOperation() {
            requireNotNull(lastPrepared).authorizeForTest()
        }

        fun installTestKey(profileId: ProfileId) {
            keys[profileId]?.fill(0)
            keys[profileId] = testKey.copyOf()
        }

        fun contains(profileId: ProfileId): Int = if (keys.containsKey(profileId)) 1 else 0

        private fun prepare(
            profileId: ProfileId,
            key: ByteArray,
            iv: ByteArray,
            aad: ByteArray,
            mode: Int,
        ): SecurityResult<PreparedAead> = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            val closeThrows = closeThrowsOnNextPrepared
            closeThrowsOnNextPrepared = false
            val prepared = TestPreparedAead(cipher, iv.copyOf(), closeThrows)
            lastPrepared = prepared
            SecurityResult.Success(prepared)
        } catch (_: Exception) {
            SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
        }
    }

    private class TestPreparedAead(
        private val cipher: Cipher,
        override val iv: ByteArray,
        private val closeThrows: Boolean,
    ) : PreparedAead {
        override val cryptoObject: BiometricPrompt.CryptoObject = BiometricPrompt.CryptoObject(cipher)
        var closed = false
            private set
        private var authorized = false
        private var finished = false

        fun authorizeForTest() {
            authorized = true
        }

        override fun finish(
            authenticatedCipher: Cipher,
            input: ByteArray,
        ): SecurityResult<ByteArray> {
            if (finished) return SecurityResult.Failure(SecurityError.INVALID_OPERATION)
            finished = true
            if (authenticatedCipher !== cipher) {
                return SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
            }
            if (!authorized) {
                return SecurityResult.Failure(SecurityError.AUTHENTICATION_REQUIRED)
            }
            return try {
                SecurityResult.Success(cipher.doFinal(input))
            } catch (_: Exception) {
                SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
            }
        }

        override fun close() {
            closed = true
            iv.fill(0)
            if (closeThrows) throw IllegalStateException("test close fault")
        }
    }

    companion object {
        private fun profile(value: String): ProfileId =
            success(ProfileId.parse(value))

        private fun secret(value: ByteArray): SecretBytes =
            success(SecretBytes.copyOf(value))

        private fun <T> success(result: SecurityResult<T>): T = when (result) {
            is SecurityResult.Success -> result.value
            is SecurityResult.Failure -> error("Expected success, got ${result.code}")
        }

        private fun containsSubsequence(haystack: ByteArray, needle: ByteArray): Boolean {
            if (needle.isEmpty() || needle.size > haystack.size) return false
            return (0..haystack.size - needle.size).any { start ->
                needle.indices.all { offset -> haystack[start + offset] == needle[offset] }
            }
        }
    }
}
