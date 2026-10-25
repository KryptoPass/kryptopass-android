package org.kryptopass.android.vault

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import androidx.biometric.BiometricPrompt
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.security.AeadKeyProvider
import org.kryptopass.android.security.PreparedAead
import org.kryptopass.android.security.ProfileId
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.vault.storage.SealedOpenPgpKeyStore
import org.kryptopass.android.vault.storage.VaultCiphertextRepository
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.OpenPgpErrorCode
import org.kryptopass.openpgp.OpenPgpException
import org.kryptopass.openpgp.UnlockedOpenPgpKey

/** Instrumented persistence checks against an isolated no-backup directory and real AES-GCM. */
@RunWith(AndroidJUnit4::class)
class LocalVaultStorageTest {
    @Test
    fun artOpenPgpSealedVaultRoundTripsLoginAndNoteThenRejectsClosedSession() = withIsolatedContext { context, _ ->
        val engine = OpenPgpEngine()
        val fixture = SyntheticSyncFixture.load(context)
        val protectedKey = fixture.secretKey
        val fingerprint = fixture.fingerprint
        val passphrase = fixture.passphrase
        val provider = FakeAeadKeyProvider()
        val keyStore = SealedOpenPgpKeyStore(context, provider)
        var repository: VaultCiphertextRepository? = null
        var activeSession: UnlockedOpenPgpKey? = null
        val wipe = mutableListOf<ByteArray>()
        try {
            assertEquals(fixture.size, protectedKey.size)
            val summary = engine.inspectPrivateKey(protectedKey)
            assertEquals(fingerprint, summary.fingerprint)
            assertTrue(summary.isPassphraseProtected)
            assertTrue(summary.hasSecretKey)
            assertTrue(summary.canEncrypt)

            val publicCertificate = engine.derivePublicCertificate(protectedKey).also(wipe::add)
            assertEquals(fingerprint, engine.inspectPublicCertificate(publicCertificate).fingerprint)
            activeSession = engine.unlockPrivateKey(protectedKey, passphrase, fingerprint)

            val pendingImport = success(
                keyStore.prepareImport(protectedKey, publicCertificate, fingerprint),
            )
            assertSuccess(pendingImport.finish(checkNotNull(pendingImport.cryptoObject.cipher)))

            val login = LocalVaultEntry(
                id = UUID.randomUUID().toString(),
                revision = 0,
                title = "ART synthetic login",
                kind = LocalEntryKind.LOGIN,
                username = "art-user@example.invalid",
                password = "synthetic-password-only",
                urls = listOf("https://art.example.invalid/login", "https://backup.example.invalid/"),
                notes = "synthetic login notes",
                favorite = true,
            )
            val note = LocalVaultEntry(
                id = UUID.randomUUID().toString(),
                revision = 0,
                title = "ART synthetic note",
                kind = LocalEntryKind.NOTE,
                value = "synthetic protected note body",
                notes = "synthetic note metadata",
            )
            val loginPlaintext = LocalVaultEntryCodec.encode(login, fingerprint).also(wipe::add)
            val notePlaintext = LocalVaultEntryCodec.encode(note, fingerprint).also(wipe::add)
            val loginCiphertext = engine.encrypt(loginPlaintext, publicCertificate, fingerprint).also(wipe::add)
            val noteCiphertext = engine.encrypt(notePlaintext, publicCertificate, fingerprint).also(wipe::add)

            repository = VaultCiphertextRepository(context)
            assertEquals(1L, success(repository.put(login.id, expectedRevision = null, ciphertext = loginCiphertext)))
            assertEquals(1L, success(repository.put(note.id, expectedRevision = null, ciphertext = noteCiphertext)))
            repository.close()
            repository = null

            checkNotNull(activeSession).close()
            assertOpenPgpFailure(OpenPgpErrorCode.KEY_CLOSED) {
                engine.decrypt(loginCiphertext, checkNotNull(activeSession))
            }
            activeSession = null

            val pendingUnlock = success(keyStore.prepareUnlock(fingerprint))
            val restoredProtectedKey = success(
                pendingUnlock.finish(checkNotNull(pendingUnlock.cryptoObject.cipher)),
            ).also(wipe::add)
            assertTrue("sealed private key bytes survive unlock", protectedKey.contentEquals(restoredProtectedKey))
            activeSession = engine.unlockPrivateKey(restoredProtectedKey, passphrase, fingerprint)

            repository = VaultCiphertextRepository(context)
            val databaseFile = File(context.noBackupFilesDir, TEST_DATABASE_NAME)
            val storedLogin = checkNotNull(successWithSqliteDiagnostic(repository.get(login.id), databaseFile))
            val storedNote = checkNotNull(successWithSqliteDiagnostic(repository.get(note.id), databaseFile))
            assertEquals(1L, storedLogin.revision)
            assertEquals(1L, storedNote.revision)

            val storedLoginCiphertext = storedLogin.ciphertext.also(wipe::add)
            val storedNoteCiphertext = storedNote.ciphertext.also(wipe::add)
            val reopenedLoginPlaintext = engine.decrypt(storedLoginCiphertext, checkNotNull(activeSession)).also(wipe::add)
            val reopenedNotePlaintext = engine.decrypt(storedNoteCiphertext, checkNotNull(activeSession)).also(wipe::add)
            val decodedLogin = LocalVaultEntryCodec.decode(
                reopenedLoginPlaintext, storedLogin.recordId, storedLogin.revision, fingerprint,
            )
            val decodedNote = LocalVaultEntryCodec.decode(
                reopenedNotePlaintext, storedNote.recordId, storedNote.revision, fingerprint,
            )
            assertEquals(storedLogin.revision, decodedLogin.revision)
            assertEquals(storedNote.revision, decodedNote.revision)
            assertEntryMatches(login, decodedLogin)
            assertEntryMatches(note, decodedNote)

            checkNotNull(activeSession).close()
            assertOpenPgpFailure(OpenPgpErrorCode.KEY_CLOSED) {
                engine.decrypt(storedNoteCiphertext, checkNotNull(activeSession))
            }
            activeSession = null
        } finally {
            activeSession?.close()
            repository?.close()
            provider.deleteKey(OPENPGP_PROFILE)
            fixture.clear()
            wipe.forEach { it.fill(0) }
        }
    }

    @Test
    fun importRequiresItsExactCipherCancellationLeavesNoIdentityAndRetryCanCommit() = withIsolatedContext { context, root ->
        val provider = FakeAeadKeyProvider()
        val store = SealedOpenPgpKeyStore(context, provider)
        val secret = syntheticSecretKey()
        val certificate = syntheticCertificate()
        val fingerprint = FINGERPRINT_A
        try {
            val first = success(store.prepareImport(secret, certificate, fingerprint))
            val unrelatedCipher = Cipher.getInstance("AES/GCM/NoPadding")
            assertFailure(SecurityError.INVALID_OPERATION, first.finish(unrelatedCipher))
            assertNull(success(store.readIdentity()))
            assertFalse(success(provider.containsKey(OPENPGP_PROFILE)))
            assertFalse(identityFile(root).exists())

            val cancelled = success(store.prepareImport(secret, certificate, fingerprint))
            cancelled.close()
            assertNull(success(store.readIdentity()))
            assertFalse(success(provider.containsKey(OPENPGP_PROFILE)))
            assertFalse(identityFile(root).exists())

            val retry = success(store.prepareImport(secret, certificate, fingerprint))
            val exactCipher = retry.cryptoObject.cipher
            assertNotNull(exactCipher)
            assertSuccess(retry.finish(checkNotNull(exactCipher)))
            val identity = checkNotNull(success(store.readIdentity()))
            assertEquals(fingerprint, identity.fingerprint)
            assertBytesEqual("imported public certificate is preserved", certificate, identity.publicCertificate)
        } finally {
            secret.fill(0)
            certificate.fill(0)
        }
    }

    @Test
    fun importNeverOverwritesAnExistingIdentity() = withIsolatedContext { context, _ ->
        val provider = FakeAeadKeyProvider()
        val store = SealedOpenPgpKeyStore(context, provider)
        val secretA = syntheticSecretKey()
        val certA = syntheticCertificate()
        val secretB = syntheticSecretKey(seed = 0x48)
        val certB = syntheticCertificate(seed = 0x58)
        try {
            val first = success(store.prepareImport(secretA, certA, FINGERPRINT_A))
            assertSuccess(first.finish(checkNotNull(first.cryptoObject.cipher)))
            assertFailure(SecurityError.ALREADY_EXISTS, store.prepareImport(secretB, certB, FINGERPRINT_B))

            val identity = checkNotNull(success(store.readIdentity()))
            assertEquals(FINGERPRINT_A, identity.fingerprint)
            assertBytesEqual("existing public certificate is preserved", certA, identity.publicCertificate)
            assertTrue(success(provider.containsKey(OPENPGP_PROFILE)))
        } finally {
            secretA.fill(0)
            certA.fill(0)
            secretB.fill(0)
            certB.fill(0)
        }
    }

    @Test
    fun unlockChecksFingerprintExactCipherAndKeyPresence() = withIsolatedContext { context, _ ->
        val provider = FakeAeadKeyProvider()
        val store = SealedOpenPgpKeyStore(context, provider)
        val secret = syntheticSecretKey()
        val certificate = syntheticCertificate()
        try {
            val write = success(store.prepareImport(secret, certificate, FINGERPRINT_A))
            assertSuccess(write.finish(checkNotNull(write.cryptoObject.cipher)))

            assertFailure(SecurityError.PROFILE_MISMATCH, store.prepareUnlock(FINGERPRINT_B))

            val wrongCipherRead = success(store.prepareUnlock(FINGERPRINT_A))
            assertFailure(
                SecurityError.INVALID_OPERATION,
                wrongCipherRead.finish(Cipher.getInstance("AES/GCM/NoPadding")),
            )

            val read = success(store.prepareUnlock(FINGERPRINT_A))
            val unlocked = success(read.finish(checkNotNull(read.cryptoObject.cipher)))
            try {
                assertBytesEqual("unlocked key bytes are preserved", secret, unlocked)
            } finally {
                unlocked.fill(0)
            }

            assertSuccess(provider.deleteKey(OPENPGP_PROFILE))
            assertFailure(SecurityError.PROFILE_MISMATCH, store.prepareUnlock(FINGERPRINT_A))
        } finally {
            secret.fill(0)
            certificate.fill(0)
        }
    }

    @Test
    fun tamperedSealedKeyFailsAesGcmAuthentication() = withIsolatedContext { context, root ->
        val provider = FakeAeadKeyProvider()
        val store = SealedOpenPgpKeyStore(context, provider)
        val secret = syntheticSecretKey()
        val certificate = syntheticCertificate()
        try {
            val write = success(store.prepareImport(secret, certificate, FINGERPRINT_A))
            assertSuccess(write.finish(checkNotNull(write.cryptoObject.cipher)))
            val file = identityFile(root)
            assertTrue("identity envelope exists after authenticated import", file.isFile)

            RandomAccessFile(file, "rw").use { record ->
                assertTrue("sealed record includes its GCM authentication tag", record.length() > 16)
                record.seek(record.length() - 1)
                val last = record.readUnsignedByte()
                record.seek(record.length() - 1)
                record.writeByte(last xor 1)
            }

            val pendingRead = success(store.prepareUnlock(FINGERPRINT_A))
            assertFailure(SecurityError.CRYPTO_FAILURE, pendingRead.finish(checkNotNull(pendingRead.cryptoObject.cipher)))
        } finally {
            secret.fill(0)
            certificate.fill(0)
        }
    }

    @Test
    fun ciphertextRepositoryUsesRevisionCasPersistsOpaqueBytesAndReopens() = withIsolatedContext { context, root ->
        val login = syntheticLogin(revision = 1)
        val plaintext = LocalVaultEntryCodec.encode(login, FINGERPRINT_A)
        val ciphertextV1 = aesGcmCiphertext(plaintext)
        val replacementPlaintext = "replacement synthetic payload".toByteArray(Charsets.UTF_8)
        val ciphertextV2 = aesGcmCiphertext(replacementPlaintext)
        val id = UUID.randomUUID().toString()
        val absentId = UUID.randomUUID().toString()
        var repository = VaultCiphertextRepository(context)
        try {
            assertEquals(1L, successWithSqliteDiagnostic(
                repository.put(id, expectedRevision = null, ciphertext = ciphertextV1),
                File(root, TEST_DATABASE_NAME),
            ))
            assertFailure(SecurityError.ALREADY_EXISTS, repository.put(id, expectedRevision = null, ciphertext = ciphertextV2))
            assertFailure(SecurityError.INVALID_OPERATION, repository.put(id, expectedRevision = 2L, ciphertext = ciphertextV2))
            assertFailure(SecurityError.NOT_FOUND, repository.put(absentId, expectedRevision = 1L, ciphertext = ciphertextV2))
            assertFailure(SecurityError.INVALID_OPERATION, repository.put("../bad-id", expectedRevision = null, ciphertext = ciphertextV1))
            assertEquals(2L, success(repository.put(id, expectedRevision = 1L, ciphertext = ciphertextV2)))

            val stored = checkNotNull(success(repository.get(id)))
            assertEquals(2L, stored.revision)
            assertBytesEqual("stored ciphertext matches replacement", ciphertextV2, stored.ciphertext)
            val defensiveCopy = stored.ciphertext
            defensiveCopy.fill(0)
            assertBytesEqual("stored ciphertext is returned defensively", ciphertextV2, stored.ciphertext)
            val ids = success(repository.listIds())
            assertEquals(listOf(id), ids.map { it.recordId })
            assertEquals(listOf(2L), ids.map { it.revision })
            assertNull(success(repository.get(absentId)))
        } finally {
            repository.close()
        }

        val databaseFile = File(root, TEST_DATABASE_NAME)
        assertTrue("ciphertext database remains on disk after closing the repository", databaseFile.isFile)
        val plaintextLabels = listOf(login.title, login.username, login.password, login.notes)
            .map { it.toByteArray(Charsets.UTF_8) }
        for (file in root.listFiles().orEmpty().filter { it.isFile }) {
            val bytes = file.readBytes()
            for (label in plaintextLabels) {
                assertFalse("vault plaintext is absent from ${file.name}", bytes.containsBytes(label))
            }
        }

        repository = VaultCiphertextRepository(context)
        try {
            val reopened = checkNotNull(successWithSqliteDiagnostic(
                repository.get(id), File(root, TEST_DATABASE_NAME),
            ))
            assertEquals(2L, reopened.revision)
            assertBytesEqual("reopened ciphertext matches replacement", ciphertextV2, reopened.ciphertext)
            assertEquals(listOf(id), success(repository.listIds()).map { it.recordId })
        } finally {
            repository.close()
            plaintext.fill(0)
            ciphertextV1.fill(0)
            replacementPlaintext.fill(0)
            ciphertextV2.fill(0)
            plaintextLabels.forEach { it.fill(0) }
        }
    }

    @Test
    fun ciphertextRepositoryAcceptsAndroidNoBackupMode0771AndKeepsDatabasePrivate() =
        withIsolatedContext { context, root ->
            Os.chown(root.path, -1, android.os.Process.myUid())
            Os.chmod(root.path, ANDROID_NO_BACKUP_MODE)
            val directoryStat = Os.stat(root.path)
            assertEquals(android.os.Process.myUid(), directoryStat.st_uid)
            assertEquals(android.os.Process.myUid(), directoryStat.st_gid)
            assertEquals(ANDROID_NO_BACKUP_MODE, directoryStat.st_mode and FILE_PERMISSION_MASK)

            val id = UUID.randomUUID().toString()
            val ciphertext = byteArrayOf(0x11, 0x24, 0x38, 0x4a, 0x5c, 0x6d)
            val databaseFile = File(root, TEST_DATABASE_NAME)
            var repository = VaultCiphertextRepository(context)
            try {
                assertTrue(success(repository.listIds()).isEmpty())
                assertEquals(1L, success(repository.put(id, expectedRevision = null, ciphertext = ciphertext)))

                val stored = checkNotNull(success(repository.get(id)))
                assertEquals(id, stored.recordId)
                assertEquals(1L, stored.revision)
                assertBytesEqual("stored ciphertext is unchanged", ciphertext, stored.ciphertext)
                assertEquals(PRIVATE_FILE_MODE, Os.stat(databaseFile.path).st_mode and FILE_PERMISSION_MASK)
                assertEquals(ANDROID_NO_BACKUP_MODE, Os.stat(root.path).st_mode and FILE_PERMISSION_MASK)
            } finally {
                repository.close()
            }

            repository = VaultCiphertextRepository(context)
            try {
                val reopened = checkNotNull(success(repository.get(id)))
                assertEquals(1L, reopened.revision)
                assertBytesEqual("reopened ciphertext is unchanged", ciphertext, reopened.ciphertext)
                assertEquals(listOf(id), success(repository.listIds()).map { it.recordId })
                assertEquals(PRIVATE_FILE_MODE, Os.stat(databaseFile.path).st_mode and FILE_PERMISSION_MASK)
                assertEquals(ANDROID_NO_BACKUP_MODE, Os.stat(root.path).st_mode and FILE_PERMISSION_MASK)
            } finally {
                repository.close()
                ciphertext.fill(0)
            }
        }

    @Test
    fun ciphertextRepositoryRejectsWorldAccessibleNoBackupDirectoryWithoutChangingDatabase() =
        withIsolatedContext { context, root ->
            val databaseFile = File(root, TEST_DATABASE_NAME)
            val id = UUID.randomUUID().toString()
            val ciphertext = byteArrayOf(0x21, 0x32, 0x43, 0x54, 0x65)
            val setupRepository = VaultCiphertextRepository(context)
            try {
                assertEquals(1L, success(setupRepository.put(id, expectedRevision = null, ciphertext = ciphertext)))
            } finally {
                setupRepository.close()
                ciphertext.fill(0)
            }
            assertTrue("synthetic database exists before unsafe-directory check", databaseFile.isFile)
            assertEquals(PRIVATE_FILE_MODE, Os.stat(databaseFile.path).st_mode and FILE_PERMISSION_MASK)
            val databaseBefore = databaseFile.readBytes()

            Os.chown(root.path, -1, android.os.Process.myUid())
            Os.chmod(root.path, WORLD_ACCESSIBLE_DIRECTORY_MODE)
            val directoryStat = Os.stat(root.path)
            assertEquals(android.os.Process.myUid(), directoryStat.st_uid)
            assertEquals(android.os.Process.myUid(), directoryStat.st_gid)
            assertEquals(WORLD_ACCESSIBLE_DIRECTORY_MODE, directoryStat.st_mode and FILE_PERMISSION_MASK)

            val repository = VaultCiphertextRepository(context)
            try {
                assertFailure(SecurityError.CORRUPT_RECORD, repository.listIds())
            } finally {
                repository.close()
            }

            assertTrue("existing database remains present after fail-closed rejection", databaseFile.isFile)
            assertBytesEqual(
                "unsafe-directory rejection leaves the database unchanged",
                databaseBefore,
                databaseFile.readBytes(),
            )
        }

    @Test
    fun corruptSqliteAndSidecarsAreReportedWithoutDeletionOrRecreation() = withIsolatedContext { context, root ->
        val database = File(root, TEST_DATABASE_NAME)
        val journal = File("${database.path}-journal")
        val wal = File("${database.path}-wal")
        val shm = File("${database.path}-shm")
        database.writeBytes("synthetic invalid sqlite bytes".toByteArray(Charsets.US_ASCII))
        journal.writeBytes(byteArrayOf(0x4a, 0x4e, 0x4c, 0x31))
        wal.writeBytes(byteArrayOf(0x57, 0x41, 0x4c, 0x31))
        shm.writeBytes(byteArrayOf(0x53, 0x48, 0x4d, 0x31))
        listOf(database, journal, wal, shm).forEach { Os.chmod(it.path, 0x180) }
        val snapshots = listOf(database, journal, wal, shm).associateWith { it.readBytes() }

        val repository = VaultCiphertextRepository(context)
        try {
            assertFailure(SecurityError.CORRUPT_RECORD, repository.listIds())
        } finally {
            repository.close()
        }

        for ((file, expected) in snapshots) {
            assertTrue("corrupt database artifact remains present: ${file.name}", file.exists())
            assertBytesEqual(
                "corrupt database artifact remains unchanged: ${file.name}",
                expected,
                file.readBytes(),
            )
        }
    }

    @Test
    fun sqliteIdentityVersionAndSchemaMismatchesFailWithoutMutation() = withIsolatedContext { context, root ->
        val mismatches = listOf(
            Triple(0x4b505632, 1, "CREATE TABLE vault_ciphertexts (record_id TEXT)"),
            Triple(0x4b505631, 2, "CREATE TABLE vault_ciphertexts (record_id TEXT)"),
            Triple(0x4b505631, 1, "CREATE TABLE unrelated_table (record_id TEXT)"),
        )
        for ((index, metadata) in mismatches.withIndex()) {
            val caseRoot = File(root, "foreign-db-$index")
            assertTrue(caseRoot.mkdir())
            Os.chmod(caseRoot.path, 0x1c0)
            val contextForCase = IsolatedNoBackupContext(context, caseRoot)
            val databaseFile = File(caseRoot, TEST_DATABASE_NAME)
            SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { database ->
                database.execSQL(metadata.third)
                database.execSQL("PRAGMA application_id = ${metadata.first}")
                database.execSQL("PRAGMA user_version = ${metadata.second}")
            }
            Os.chmod(databaseFile.path, 0x180)
            val artifacts = listOf(
                databaseFile,
                File("${databaseFile.path}-journal"),
                File("${databaseFile.path}-wal"),
                File("${databaseFile.path}-shm"),
            )
            val before = artifacts.associateWith { file ->
                if (file.exists()) file.readBytes() else null
            }

            val repository = VaultCiphertextRepository(contextForCase)
            try {
                assertFailure(SecurityError.CORRUPT_RECORD, repository.listIds())
            } finally {
                repository.close()
            }

            for ((file, expectedBytes) in before) {
                assertEquals("mismatched database artifact presence is unchanged: ${file.name}",
                    expectedBytes != null, file.exists())
                if (expectedBytes != null) {
                    assertBytesEqual(
                        "mismatched database artifact bytes are unchanged: ${file.name}",
                        expectedBytes,
                        file.readBytes(),
                    )
                }
            }
        }
    }

    @Test
    fun loginAndNoteCodecRoundTripDesktopV4NestedContent() {
        val login = syntheticLogin(revision = 3).withTrash(trashed = true)
        val loginBytes = LocalVaultEntryCodec.encode(login, FINGERPRINT_A)
        try {
            val decodedLogin = LocalVaultEntryCodec.decode(loginBytes, login.id, 9, FINGERPRINT_A)
            assertEquals(login.id, decodedLogin.id)
            assertEquals(9L, decodedLogin.revision)
            assertEquals(login.title, decodedLogin.title)
            assertEquals(LocalEntryKind.LOGIN, decodedLogin.kind)
            assertEquals(login.username, decodedLogin.username)
            assertEquals(login.password, decodedLogin.password)
            assertEquals(login.urls, decodedLogin.urls)
            assertEquals(login.notes, decodedLogin.notes)
            assertTrue(decodedLogin.favorite)
            assertTrue(decodedLogin.trashed)
            val reencodedLogin = LocalVaultEntryCodec.encode(decodedLogin, FINGERPRINT_A)
            try {
                assertBytesEqual("login content encoding is stable", loginBytes, reencodedLogin)
            } finally {
                reencodedLogin.fill(0)
            }

            val note = LocalVaultEntry(
                id = UUID.randomUUID().toString(),
                revision = 1,
                title = "SYNTHETIC_NOTE_TITLE_ONLY_IN_CIPHERTEXT",
                kind = LocalEntryKind.NOTE,
                value = "SYNTHETIC_NOTE_BODY_ONLY_IN_CIPHERTEXT",
                notes = "SYNTHETIC_NOTE_METADATA_ONLY_IN_CIPHERTEXT",
            )
            val noteBytes = LocalVaultEntryCodec.encode(note, FINGERPRINT_B)
            try {
                val decodedNote = LocalVaultEntryCodec.decode(noteBytes, note.id, 2, FINGERPRINT_B)
                assertEquals(LocalEntryKind.NOTE, decodedNote.kind)
                assertEquals(note.title, decodedNote.title)
                assertEquals(note.value, decodedNote.value)
                assertEquals(note.notes, decodedNote.notes)
                assertEquals(note.id, decodedNote.id)
                assertEquals(2L, decodedNote.revision)
            } finally {
                noteBytes.fill(0)
            }
        } finally {
            loginBytes.fill(0)
        }
    }

    @Test
    fun codecBindsRecordRevisionAndFingerprintAndRejectsMalformedJson() {
        val entry = syntheticLogin(revision = 5)
        val encoded = LocalVaultEntryCodec.encode(entry, FINGERPRINT_A)
        try {
            assertCodecRejects { LocalVaultEntryCodec.decode(encoded, UUID.randomUUID().toString(), 5, FINGERPRINT_A) }
            assertCodecRejects { LocalVaultEntryCodec.decode(encoded, entry.id, 5, FINGERPRINT_B) }

            val json = String(encoded, Charsets.UTF_8)
            assertFalse("encrypted object omits the local CAS revision", json.contains("localRevision"))
            assertEquals(6L, LocalVaultEntryCodec.decode(encoded, entry.id, 6, FINGERPRINT_A).revision)
            val duplicate = json.replaceFirst("\"format\":", "\"format\":\"duplicate\",\"format\":")
                .toByteArray(Charsets.UTF_8)
            val unknown = json.replaceFirst("\"trashed\":false,", "\"trashed\":false,\"extra\":true,")
                .toByteArray(Charsets.UTF_8)
            val trailing = (json + " {} ").toByteArray(Charsets.UTF_8)
            try {
                assertCodecRejects { LocalVaultEntryCodec.decode(duplicate, entry.id, 5, FINGERPRINT_A) }
                assertCodecRejects { LocalVaultEntryCodec.decode(unknown, entry.id, 5, FINGERPRINT_A) }
                assertCodecRejects { LocalVaultEntryCodec.decode(trailing, entry.id, 5, FINGERPRINT_A) }
                assertCodecRejects {
                    LocalVaultEntryCodec.decode(
                        ByteArray(LocalVaultEntryCodec.MAX_PLAINTEXT_BYTES + 1), entry.id, 5, FINGERPRINT_A,
                    )
                }
            } finally {
                duplicate.fill(0)
                unknown.fill(0)
                trailing.fill(0)
            }
        } finally {
            encoded.fill(0)
        }
    }

    private fun withIsolatedContext(block: (Context, File) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val isolatedRoot = File(target.cacheDir, "vault-storage-test-${UUID.randomUUID()}")
        assertTrue("create isolated no-backup test directory", isolatedRoot.mkdirs())
        Os.chmod(isolatedRoot.path, 0x1c0)
        try {
            block(IsolatedNoBackupContext(target, isolatedRoot), isolatedRoot)
        } finally {
            isolatedRoot.deleteRecursively()
        }
    }

    private fun identityFile(root: File): File = File(root, "kryptopass-openpgp-v1/identity.bin")

    private fun syntheticSecretKey(seed: Int = 0x28): ByteArray = ByteArray(96) { (seed + it).toByte() }

    private fun syntheticCertificate(seed: Int = 0x38): ByteArray = ByteArray(64) { (seed xor it).toByte() }

    private fun syntheticLogin(revision: Long): LocalVaultEntry = LocalVaultEntry(
        id = UUID.randomUUID().toString(),
        revision = revision,
        title = "SYNTHETIC_LOGIN_TITLE_ONLY_IN_CIPHERTEXT",
        kind = LocalEntryKind.LOGIN,
        username = "SYNTHETIC_USERNAME_ONLY_IN_CIPHERTEXT",
        password = "SYNTHETIC_PASSWORD_ONLY_IN_CIPHERTEXT",
        urls = listOf("https://synthetic.example.invalid/login", "https://synthetic.example.invalid/backup"),
        notes = "SYNTHETIC_NOTES_ONLY_IN_CIPHERTEXT",
        favorite = true,
    )

    private fun assertCodecRejects(operation: () -> Any?) {
        val failure = try {
            operation()
            null
        } catch (exception: IllegalArgumentException) {
            exception
        }
        assertNotNull("malformed or mismatched vault object must be rejected", failure)
    }

    private fun assertOpenPgpFailure(expected: OpenPgpErrorCode, operation: () -> Any?) {
        val failure = try {
            operation()
            null
        } catch (exception: OpenPgpException) {
            exception
        }
        assertNotNull("expected sanitized OpenPGP failure $expected", failure)
        assertEquals(expected, failure?.code)
    }

    private fun assertBytesEqual(message: String, expected: ByteArray, actual: ByteArray) {
        assertTrue(message, expected.contentEquals(actual))
    }

    private fun assertEntryMatches(expected: LocalVaultEntry, actual: LocalVaultEntry) {
        assertEquals(expected.id, actual.id)
        assertEquals(expected.title, actual.title)
        assertEquals(expected.kind, actual.kind)
        assertEquals(expected.username, actual.username)
        assertEquals(expected.password, actual.password)
        assertEquals(expected.urls, actual.urls)
        assertEquals(expected.value, actual.value)
        assertEquals(expected.notes, actual.notes)
        assertEquals(expected.favorite, actual.favorite)
        assertEquals(expected.trashed, actual.trashed)
    }

    private fun aesGcmCiphertext(plaintext: ByteArray): ByteArray {
        val keyBytes = ByteArray(32).also(SecureRandom()::nextBytes)
        val key = SecretKeySpec(keyBytes, "AES")
        keyBytes.fill(0)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD("kryptopass-vault-test-v1".toByteArray(Charsets.US_ASCII))
        val iv = checkNotNull(cipher.iv)
        return try {
            iv + cipher.doFinal(plaintext)
        } finally {
            iv.fill(0)
        }
    }

    private fun ByteArray.containsBytes(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        for (start in 0..(size - needle.size)) {
            var matches = true
            for (offset in needle.indices) {
                if (this[start + offset] != needle[offset]) {
                    matches = false
                    break
                }
            }
            if (matches) return true
        }
        return false
    }

    private fun <T> success(result: SecurityResult<T>): T = when (result) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> throw AssertionError("expected success, got ${result.code}")
    }

    private fun <T> successWithSqliteDiagnostic(result: SecurityResult<T>, databaseFile: File): T = when (result) {
        is SecurityResult.Success -> result.value
        is SecurityResult.Failure -> throw AssertionError(
            "expected success, got ${result.code}; ${describeSyntheticDatabase(databaseFile)}",
        )
    }

    /** Test-only diagnostics expose metadata/schema and file attributes, never row contents. */
    private fun describeSyntheticDatabase(databaseFile: File): String {
        val size = if (databaseFile.isFile) databaseFile.length() else -1L
        val mode = if (databaseFile.exists()) {
            try {
                Os.stat(databaseFile.path).st_mode and 0x1ff
            } catch (_: Exception) {
                -1
            }
        } else {
            -1
        }
        val header = if (databaseFile.isFile) {
            databaseFile.inputStream().use { input ->
                val bytes = ByteArray(20)
                val count = input.read(bytes).coerceAtLeast(0)
                val versionBytes = if (count > 19) {
                    "read=${bytes[18].toInt() and 0xff},write=${bytes[19].toInt() and 0xff}"
                } else {
                    "formatVersions=unavailable"
                }
                "${bytes.take(count).joinToString("") { "%02x".format(it) }},$versionBytes"
            }
        } else {
            "absent"
        }
        val artifacts = listOf(databaseFile, File("${databaseFile.path}-journal"),
            File("${databaseFile.path}-wal"), File("${databaseFile.path}-shm"))
        val artifactMetadata = artifacts.joinToString(prefix = "artifacts=[", postfix = "]") { file ->
            val artifactMode = if (file.exists()) {
                try {
                    Os.stat(file.path).st_mode and 0x1ff
                } catch (_: Exception) {
                    -1
                }
            } else {
                -1
            }
            "${file.name}:exists=${file.exists()},size=${if (file.isFile) file.length() else -1L},mode=$artifactMode"
        }
        val sqliteMetadata = if (databaseFile.isFile) {
            try {
                SQLiteDatabase.openDatabase(databaseFile.path, null, SQLiteDatabase.OPEN_READONLY).use { database ->
                    val appId = pragmaValue(database, "application_id")
                    val version = pragmaValue(database, "user_version")
                    val tables = database.rawQuery(
                        "SELECT name FROM sqlite_master WHERE type='table' ORDER BY name", null,
                    ).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) add(cursor.getString(0))
                        }
                    }
                    val columns = database.rawQuery("PRAGMA table_info(vault_ciphertexts)", null).use { cursor ->
                        buildList {
                            while (cursor.moveToNext()) add("${cursor.getString(1)}:${cursor.getString(2)}")
                        }
                    }
                    "applicationId=$appId,userVersion=$version,tables=$tables,columns=$columns"
                }
            } catch (failure: Exception) {
                "sqliteReadFailure=${failure.javaClass.simpleName}"
            }
        } else {
            "sqlite=absent"
        }
        return "dbExists=${databaseFile.exists()},dbLength=$size,mode=$mode,header=$header," +
            "$artifactMetadata,$sqliteMetadata"
    }

    private fun pragmaValue(database: SQLiteDatabase, pragma: String): Long =
        database.rawQuery("PRAGMA $pragma", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else -1L
        }

    private fun assertSuccess(result: SecurityResult<*>) {
        assertTrue("expected security operation to succeed, got ${(result as? SecurityResult.Failure)?.code}",
            result is SecurityResult.Success)
    }

    private fun assertFailure(expected: SecurityError, result: SecurityResult<*>) {
        assertTrue("expected failure $expected", result is SecurityResult.Failure)
        assertEquals(expected, (result as SecurityResult.Failure).code)
    }

    private class IsolatedNoBackupContext(base: Context, private val isolatedRoot: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getNoBackupFilesDir(): File = isolatedRoot
    }

    /** In-memory key provider; every operation uses a real AES/GCM Cipher and exact object identity. */
    private class FakeAeadKeyProvider : AeadKeyProvider {
        private var rawKey: ByteArray? = null

        @Synchronized
        override fun containsKey(profileId: ProfileId): SecurityResult<Boolean> =
            SecurityResult.Success(rawKey != null)

        @Synchronized
        override fun createKey(profileId: ProfileId): SecurityResult<Unit> {
            if (rawKey != null) return SecurityResult.Failure(SecurityError.PROFILE_MISMATCH)
            rawKey = ByteArray(32).also(SecureRandom()::nextBytes)
            return SecurityResult.Success(Unit)
        }

        override fun prepareEncrypt(profileId: ProfileId, aad: ByteArray): SecurityResult<PreparedAead> =
            prepare(Cipher.ENCRYPT_MODE, aad)

        override fun prepareDecrypt(
            profileId: ProfileId,
            iv: ByteArray,
            aad: ByteArray,
        ): SecurityResult<PreparedAead> = prepare(Cipher.DECRYPT_MODE, iv, aad)

        @Synchronized
        override fun deleteKey(profileId: ProfileId): SecurityResult<Unit> {
            rawKey?.fill(0)
            rawKey = null
            return SecurityResult.Success(Unit)
        }

        @Synchronized
        private fun prepare(mode: Int, aad: ByteArray): SecurityResult<PreparedAead> {
            val currentKey = rawKey?.copyOf() ?: return SecurityResult.Failure(SecurityError.KEY_PROFILE_MISMATCH)
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                val secretKey = SecretKeySpec(currentKey, "AES")
                cipher.init(mode, secretKey)
                cipher.updateAAD(aad)
                SecurityResult.Success(ExactCipherPreparedAead(cipher, checkNotNull(cipher.iv).copyOf()))
            } catch (_: Exception) {
                SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
            } finally {
                currentKey.fill(0)
            }
        }

        @Synchronized
        private fun prepare(
            mode: Int,
            iv: ByteArray,
            aad: ByteArray,
        ): SecurityResult<PreparedAead> {
            val currentKey = rawKey?.copyOf() ?: return SecurityResult.Failure(SecurityError.KEY_PROFILE_MISMATCH)
            return try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(mode, SecretKeySpec(currentKey, "AES"), GCMParameterSpec(128, iv))
                cipher.updateAAD(aad)
                SecurityResult.Success(ExactCipherPreparedAead(cipher, iv.copyOf()))
            } catch (_: Exception) {
                SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
            } finally {
                currentKey.fill(0)
            }
        }
    }

    private class ExactCipherPreparedAead(cipher: Cipher, initialIv: ByteArray) : PreparedAead {
        private val ivBytes = initialIv.copyOf()
        private val cipherInstance = cipher
        override val cryptoObject = BiometricPrompt.CryptoObject(cipherInstance)
        override val iv: ByteArray
            get() = synchronized(this) { ivBytes.copyOf() }

        private var used = false
        private var closed = false

        @Synchronized
        override fun finish(authenticatedCipher: Cipher, input: ByteArray): SecurityResult<ByteArray> {
            if (closed) return SecurityResult.Failure(SecurityError.CLOSED)
            if (used) return SecurityResult.Failure(SecurityError.INVALID_OPERATION)
            used = true
            if (authenticatedCipher !== cipherInstance || authenticatedCipher !== cryptoObject.cipher) {
                return SecurityResult.Failure(SecurityError.INVALID_OPERATION)
            }
            return try {
                SecurityResult.Success(cipherInstance.doFinal(input))
            } catch (_: AEADBadTagException) {
                SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
            } catch (_: Exception) {
                SecurityResult.Failure(SecurityError.CRYPTO_FAILURE)
            }
        }

        @Synchronized
        override fun close() {
            closed = true
            ivBytes.fill(0)
        }
    }

    private companion object {
        val OPENPGP_PROFILE = (ProfileId.parse("openpgp-key-v1") as SecurityResult.Success).value
        const val TEST_DATABASE_NAME = "kryptopass-vault-ciphertext-v1.db"
        const val ANDROID_NO_BACKUP_MODE = 0x1f9 // 0771
        const val WORLD_ACCESSIBLE_DIRECTORY_MODE = 0x1ff // 0777
        const val PRIVATE_FILE_MODE = 0x180 // 0600
        const val FILE_PERMISSION_MASK = 0x1ff
        const val FINGERPRINT_A = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
        const val FINGERPRINT_B = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB"
    }
}
