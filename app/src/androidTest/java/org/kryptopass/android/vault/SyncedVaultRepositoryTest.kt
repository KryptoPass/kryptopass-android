package org.kryptopass.android.vault

import android.content.Context
import android.content.ContextWrapper
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.sync.PairingSyncIdentity
import org.kryptopass.android.sync.storage.AndroidSyncLedgerStore
import org.kryptopass.android.vault.storage.VaultCiphertextRepository
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.UnlockedOpenPgpKey
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.sync.Operation
import org.kryptopass.sync.Revision
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.TrustSource

/** Instrumented repository contracts use synthetic ECC and isolated no-backup storage. */
@RunWith(AndroidJUnit4::class)
class SyncedVaultRepositoryTest {
    @Test
    fun legacyMigrationPreservesSourceAndSaveAppendsWithExpectedHeadsAcrossReopen() =
        withEnvironment { env ->
            val vaultId = randomId()
            val login = syntheticLogin(id = uuid(1), title = "Legacy synthetic login")
            val note = syntheticNote(id = uuid(2), title = "Legacy synthetic note")
            val wipe = mutableListOf<ByteArray>()
            var legacy: VaultCiphertextRepository? = VaultCiphertextRepository(env.context)
            var store: AndroidSyncLedgerStore? = onWorker {
                AndroidSyncLedgerStore.create(env.context, env.namespace, vaultId)
            }
            var before: LegacySnapshot? = null
            try {
                val loginCiphertext = encrypted(login, env, wipe)
                val noteCiphertext = encrypted(note, env, wipe)
                assertEquals(
                    1L,
                    success(onWorker {
                        checkNotNull(legacy).put(login.id, expectedRevision = null, ciphertext = loginCiphertext)
                    }),
                )
                assertEquals(
                    1L,
                    success(onWorker {
                        checkNotNull(legacy).put(note.id, expectedRevision = null, ciphertext = noteCiphertext)
                    }),
                )
                before = legacySnapshot(checkNotNull(legacy))

                var ledger = onWorker { SyncLedger(checkNotNull(store), env.trust) }
                var repository = env.repository(ledger, vaultId)
                val migrated = onWorker {
                    repository.migrateLegacyVault(checkNotNull(legacy), env.unlockedKey)
                }
                assertEquals(2, migrated.migratedRecordCount)
                assertEquals(2, onWorker { ledger.revisionCount() })
                assertLegacyUnchanged(checkNotNull(legacy), checkNotNull(before))

                val projection = onWorker { repository.listEntries(env.unlockedKey) }
                assertEquals(0, projection.unsupportedContentCount)
                val importedLogin = projection.entries.single { it.id == login.id }
                val importedNote = projection.entries.single { it.id == note.id }
                assertEntryMatches(login, importedLogin)
                assertEntryMatches(note, importedNote)
                assertEquals(0L, importedLogin.revision)
                assertEquals(1, importedLogin.expectedSyncHeads.size)

                val staleProjection = importedLogin
                val edit = importedLogin.copyWith(
                    title = "Saved synthetic login",
                    username = "updated-user@example.invalid",
                    password = "updated-synthetic-password",
                )
                val appended = onWorker { repository.save(edit, env.unlockedKey, env.publicCertificate) }
                assertEquals(Operation.WRITE, appended.operation)
                assertEquals(importedLogin.expectedSyncHeads, appended.parentRevisionIds)
                assertEquals(3, onWorker { ledger.revisionCount() })

                expectSyncError(SyncError.HEAD_CONFLICT) {
                    onWorker { repository.save(staleProjection, env.unlockedKey, env.publicCertificate) }
                }

                val afterSave = onWorker { repository.listEntries(env.unlockedKey) }
                    .entries.single { it.id == login.id }
                assertEquals("Saved synthetic login", afterSave.title)
                assertEquals("updated-user@example.invalid", afterSave.username)
                assertEquals("updated-synthetic-password", afterSave.password)
                assertEquals(listOf(appended.revisionId), afterSave.expectedSyncHeads)
                assertLegacyUnchanged(checkNotNull(legacy), checkNotNull(before))

                onWorker { checkNotNull(store).close() }
                store = null
                store = onWorker { AndroidSyncLedgerStore.openExisting(env.context, env.namespace, vaultId) }
                ledger = onWorker { SyncLedger(checkNotNull(store), env.trust) }
                repository = env.repository(ledger, vaultId)
                assertEquals(3, onWorker { ledger.revisionCount() })
                val reopened = onWorker { repository.listEntries(env.unlockedKey) }
                val reopenedLogin = reopened.entries.single { it.id == login.id }
                assertEquals("Saved synthetic login", reopenedLogin.title)
                assertEquals("updated-user@example.invalid", reopenedLogin.username)
                assertEquals(listOf(appended.revisionId), reopenedLogin.expectedSyncHeads)
                assertEquals(1, reopenedLogin.expectedSyncHeads.size)
                assertEquals(note.value, reopened.entries.single { it.id == note.id }.value)
            } finally {
                before?.clear()
                legacy?.let { onWorker { it.close() } }
                store?.let { onWorker { it.close() } }
                wipe.forEach { it.fill(0) }
            }
        }

    @Test
    fun staleHeadsConflictBranchesAndTombstonesStayReadOnlyAfterReopen() =
        withEnvironment { env ->
            val vaultId = randomId()
            val login = syntheticLogin(id = uuid(11), title = "Root synthetic login")
            val note = syntheticNote(id = uuid(12), title = "Root synthetic note")
            val wipe = mutableListOf<ByteArray>()
            var store: AndroidSyncLedgerStore? = onWorker {
                AndroidSyncLedgerStore.create(env.context, env.namespace, vaultId)
            }
            try {
                var ledger = onWorker { SyncLedger(checkNotNull(store), env.trust) }
                var repository = env.repository(ledger, vaultId)
                val rootLoginCiphertext = encrypted(login, env, wipe)
                val rootNoteCiphertext = encrypted(note, env, wipe)
                val rootLogin = onWorker {
                    ledger.appendLocal(
                        env.localIdentity,
                        idBytes(login.id),
                        emptyList(),
                        Operation.WRITE,
                        rootLoginCiphertext.toByteString(),
                    )
                }
                val rootNote = onWorker {
                    ledger.appendLocal(
                        env.localIdentity,
                        idBytes(note.id),
                        emptyList(),
                        Operation.WRITE,
                        rootNoteCiphertext.toByteString(),
                    )
                }
                val initial = onWorker { repository.listEntries(env.unlockedKey) }
                val loginHead = initial.entries.single { it.id == login.id }
                val noteHead = initial.entries.single { it.id == note.id }
                val saved = onWorker {
                    repository.save(
                        loginHead.copyWith(
                            title = "Local synthetic edit",
                            username = "local-user@example.invalid",
                        ),
                        env.unlockedKey,
                        env.publicCertificate,
                    )
                }
                assertEquals(listOf(rootLogin.revisionId), saved.parentRevisionIds)

                expectSyncError(SyncError.HEAD_CONFLICT) {
                    onWorker { repository.save(loginHead, env.unlockedKey, env.publicCertificate) }
                }

                val offlineEdit = syntheticLogin(
                    id = login.id,
                    title = "Offline peer branch",
                    username = "peer-user@example.invalid",
                    password = "offline-synthetic-password",
                )
                val offlineCiphertext = encrypted(offlineEdit, env, wipe)
                val peerBranch = Revision.sign(
                    vaultId = vaultId,
                    recordId = idBytes(login.id),
                    revisionId = randomId(),
                    parents = listOf(rootLogin.revisionId),
                    operation = Operation.WRITE,
                    ciphertext = offlineCiphertext.toByteString(),
                    identity = env.peerIdentity,
                )
                assertEquals(1, onWorker { ledger.insertBatch(listOf(peerBranch)).inserted })
                assertEquals(listOf(rootLogin.revisionId), peerBranch.parentRevisionIds)

                val tombstone = onWorker { repository.delete(noteHead) }
                assertEquals(Operation.DELETE, tombstone.operation)
                assertEquals(listOf(rootNote.revisionId), tombstone.parentRevisionIds)

                val conflicted = onWorker { repository.listEntries(env.unlockedKey) }
                val loginBranches = conflicted.entries.filter { it.id == login.id }
                assertEquals(2, loginBranches.size)
                assertTrue(loginBranches.all { it.hasConflict && !it.isEditable })
                assertEquals(2, loginBranches.first().expectedSyncHeads.size)
                assertEquals(loginBranches.first().expectedSyncHeads, loginBranches.last().expectedSyncHeads)
                assertTrue(conflicted.entries.none { it.id == note.id && !it.isTombstone })
                val deleted = conflicted.entries.single { it.id == note.id }
                assertTrue(deleted.isTombstone)
                assertFalse(deleted.isEditable)
                assertEquals(Operation.DELETE, tombstone.operation)

                val conflictFailure = captureFailure {
                    onWorker { repository.save(loginBranches.first(), env.unlockedKey, env.publicCertificate) }
                }
                assertTrue("conflicting entries cannot be saved", conflictFailure is SyncedVaultFailure)
                val tombstoneFailure = captureFailure {
                    onWorker { repository.save(deleted, env.unlockedKey, env.publicCertificate) }
                }
                assertTrue("tombstones cannot be saved", tombstoneFailure is SyncedVaultFailure)

                onWorker { checkNotNull(store).close() }
                store = null
                store = onWorker { AndroidSyncLedgerStore.openExisting(env.context, env.namespace, vaultId) }
                ledger = onWorker { SyncLedger(checkNotNull(store), env.trust) }
                repository = env.repository(ledger, vaultId)

                assertEquals(5, onWorker { ledger.revisionCount() })
                val reopened = onWorker { repository.listEntries(env.unlockedKey) }
                val reopenedBranches = reopened.entries.filter { it.id == login.id }
                assertEquals(2, reopenedBranches.size)
                assertTrue(reopenedBranches.all { it.hasConflict && !it.isEditable })
                val reopenedTombstone = reopened.entries.single { it.id == note.id }
                assertTrue(reopenedTombstone.isTombstone)
                assertFalse(reopenedTombstone.isEditable)
                assertEquals(
                    setOf(saved.revisionId, peerBranch.revisionId),
                    onWorker { ledger.heads(idBytes(login.id)).map { it.revisionId }.toSet() },
                )
                assertEquals(
                    listOf(tombstone.revisionId),
                    onWorker { ledger.heads(idBytes(note.id)).map { it.revisionId } },
                )
                assertEquals(1, noteHead.expectedSyncHeads.size)
            } finally {
                store?.let { onWorker { it.close() } }
                wipe.forEach { it.fill(0) }
            }
        }

    @Test
    fun emptyAndFailedLegacyMigrationsLeaveLedgerAndLegacyRowsUntouched() =
        withEnvironment { env ->
            val vaultId = randomId()
            val wipe = mutableListOf<ByteArray>()
            val legacy = VaultCiphertextRepository(env.context)
            var store: AndroidSyncLedgerStore? = onWorker {
                AndroidSyncLedgerStore.create(env.context, env.namespace, vaultId)
            }
            var before: LegacySnapshot? = null
            try {
                var ledger = onWorker { SyncLedger(checkNotNull(store), env.trust) }
                var repository = env.repository(ledger, vaultId)
                assertEquals(
                    0,
                    onWorker { repository.migrateLegacyVault(legacy, env.unlockedKey).migratedRecordCount },
                )
                assertEquals(0, onWorker { ledger.revisionCount() })

                val validEntry = syntheticLogin(id = uuid(1), title = "Valid staged row")
                val invalidEntry = syntheticNote(id = uuid(2), title = "Invalid second row")
                val validCiphertext = encrypted(validEntry, env, wipe)
                val invalidCiphertext = byteArrayOf(0x13, 0x27, 0x39, 0x4b)
                wipe += invalidCiphertext
                assertEquals(
                    1L,
                    success(onWorker {
                        legacy.put(validEntry.id, expectedRevision = null, ciphertext = validCiphertext)
                    }),
                )
                assertEquals(
                    1L,
                    success(onWorker {
                        legacy.put(invalidEntry.id, expectedRevision = null, ciphertext = invalidCiphertext)
                    }),
                )
                before = legacySnapshot(legacy)

                val failedMigration = captureFailure {
                    onWorker { repository.migrateLegacyVault(legacy, env.unlockedKey) }
                }
                assertNotNull("a row that fails decryption aborts the full migration", failedMigration)
                assertEquals(0, onWorker { ledger.revisionCount() })
                assertLegacyUnchanged(legacy, checkNotNull(before))

                onWorker { checkNotNull(store).close() }
                store = null
                store = onWorker { AndroidSyncLedgerStore.openExisting(env.context, env.namespace, vaultId) }
                ledger = onWorker { SyncLedger(checkNotNull(store), env.trust) }
                repository = env.repository(ledger, vaultId)
                assertEquals(0, onWorker { ledger.revisionCount() })
                assertTrue(onWorker { repository.listEntries(env.unlockedKey).entries.isEmpty() })
                assertLegacyUnchanged(legacy, checkNotNull(before))
            } finally {
                before?.clear()
                onWorker { legacy.close() }
                store?.let { onWorker { it.close() } }
                wipe.forEach { it.fill(0) }
            }
        }

    @Test
    fun syncDecoderKeepsUnknownContentReadOnlyAndRejectsCorruptOuterWrapper() {
        val recordId = uuid(37)
        val fixtureFingerprint = loadFixtureFingerprint()

        fun wrapper(
            format: String = "org.kryptopass.vault-object.v1",
            outerRecordId: String = recordId,
            fingerprint: String = fixtureFingerprint,
            title: String = "Future synthetic record",
            favorite: String = "false",
            extraOuterField: String = "",
        ): ByteArray =
            """{"format":"$format","recordId":"$outerRecordId","keyFingerprint":"$fingerprint","title":"$title","favorite":$favorite,"trashed":false,"content":{"schemaVersion":99,"kind":"future-kind","fields":{"futureValue":"synthetic"}}$extraOuterField}"""
                .toByteArray(Charsets.UTF_8)

        val decoded = LocalVaultEntryCodec.decodeForSync(
            wrapper(),
            recordId,
            revision = 7,
            fingerprint = fixtureFingerprint,
        )
        assertEquals(recordId, decoded.id)
        assertEquals(7L, decoded.revision)
        assertEquals(LocalEntryKind.UNSUPPORTED, decoded.kind)
        assertFalse(decoded.contentSupported)
        assertFalse("unknown content must remain read-only", decoded.isEditable)

        val invalidWrappers = listOf(
            "unsupported outer format version" to wrapper(format = "org.kryptopass.vault-object.v2"),
            "outer record ID mismatch" to wrapper(outerRecordId = uuid(38)),
            "outer key fingerprint mismatch" to wrapper(fingerprint = "A".repeat(40)),
            "unknown outer field" to wrapper(extraOuterField = ",\"unexpected\":true"),
            "string in boolean field" to wrapper(favorite = "\"false\""),
            "title over 512 UTF-8 bytes" to wrapper(title = "t".repeat(513)),
        )
        for ((description, bytes) in invalidWrappers) {
            val failure = captureFailure {
                LocalVaultEntryCodec.decodeForSync(
                    bytes,
                    recordId,
                    revision = 7,
                    fingerprint = fixtureFingerprint,
                )
            }
            assertTrue(description, failure is IllegalArgumentException)
        }
    }

    private fun encrypted(
        entry: LocalVaultEntry,
        env: TestEnvironment,
        wipe: MutableList<ByteArray>,
    ): ByteArray {
        val plaintext = LocalVaultEntryCodec.encode(entry, env.openPgpFingerprint).also(wipe::add)
        return env.engine.encrypt(plaintext, env.publicCertificate, env.openPgpFingerprint).also(wipe::add)
    }

    private fun syntheticLogin(
        id: String,
        title: String,
        username: String = "synthetic-user@example.invalid",
        password: String = "synthetic-password",
    ): LocalVaultEntry = LocalVaultEntry(
        id = id,
        revision = 0,
        title = title,
        kind = LocalEntryKind.LOGIN,
        username = username,
        password = password,
        urls = listOf("https://synthetic.example.invalid/login"),
        notes = "synthetic login notes",
        favorite = true,
    )

    private fun syntheticNote(id: String, title: String): LocalVaultEntry = LocalVaultEntry(
        id = id,
        revision = 0,
        title = title,
        kind = LocalEntryKind.NOTE,
        value = "synthetic note body",
        notes = "synthetic note metadata",
        favorite = false,
    )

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

    private fun LocalVaultEntry.copyWith(
        title: String = this.title,
        username: String = this.username,
        password: String = this.password,
    ): LocalVaultEntry = LocalVaultEntry(
        id = id,
        revision = revision,
        title = title,
        kind = kind,
        username = username,
        password = password,
        urls = urls,
        value = value,
        notes = notes,
        favorite = favorite,
        trashed = trashed,
        expectedSyncHeads = expectedSyncHeads,
        contentSupported = contentSupported,
        hasConflict = hasConflict,
        isTombstone = isTombstone,
    )

    private fun legacySnapshot(repository: VaultCiphertextRepository): LegacySnapshot {
        val infos = success(onWorker { repository.listIds() })
        val ciphertexts = LinkedHashMap<String, ByteArray>()
        for (info in infos) {
            val stored = checkNotNull(success(onWorker { repository.get(info.recordId) }))
            assertEquals(info.revision, stored.revision)
            ciphertexts[info.recordId] = stored.ciphertext
        }
        return LegacySnapshot(infos.map { it.recordId to it.revision }, ciphertexts)
    }

    private fun assertLegacyUnchanged(repository: VaultCiphertextRepository, before: LegacySnapshot) {
        val after = legacySnapshot(repository)
        try {
            assertEquals(before.metadata, after.metadata)
            assertEquals(before.ciphertexts.keys, after.ciphertexts.keys)
            for (recordId in before.ciphertexts.keys) {
                assertTrue(
                    "legacy ciphertext remains unchanged",
                    before.ciphertexts.getValue(recordId).contentEquals(after.ciphertexts.getValue(recordId)),
                )
            }
        } finally {
            after.clear()
        }
    }

    private data class LegacySnapshot(
        val metadata: List<Pair<String, Long>>,
        val ciphertexts: Map<String, ByteArray>,
    ) {
        fun clear() = ciphertexts.values.forEach { it.fill(0) }
    }

    private fun withEnvironment(block: (TestEnvironment) -> Unit) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val fixture = SyntheticSyncFixture.load(target)
        val root = File(target.cacheDir, "synced-vault-test-${UUID.randomUUID()}")
        if (!root.mkdirs()) {
            fixture.clear()
            assertTrue("create isolated synced-vault directory", false)
        }
        Os.chmod(root.path, 0x1c0)
        val context = IsolatedNoBackupContext(target, root)
        val protectedKey = fixture.secretKey
        val passphrase = fixture.passphrase
        val engine = OpenPgpEngine()
        val localLabIdentity = LabIdentity.generate()
        val peerLabIdentity = LabIdentity.generate()
        var unlockedKey: UnlockedOpenPgpKey? = null
        var publicCertificate: ByteArray? = null
        try {
            assertEquals(fixture.fingerprint, engine.inspectPrivateKey(protectedKey).fingerprint)
            publicCertificate = engine.derivePublicCertificate(protectedKey)
            unlockedKey = engine.unlockPrivateKey(protectedKey, passphrase, fixture.fingerprint)
            val localIdentity = PairingSyncIdentity(localLabIdentity)
            val peerIdentity = PairingSyncIdentity(peerLabIdentity)
            val trust = MemoryTrust(listOf(localIdentity, peerIdentity))
            block(
                TestEnvironment(
                    context = context,
                    namespace = "v_${UUID.randomUUID().toString().replace("-", "")}",
                    engine = engine,
                    unlockedKey = checkNotNull(unlockedKey),
                    publicCertificate = checkNotNull(publicCertificate),
                    openPgpFingerprint = fixture.fingerprint,
                    localIdentity = localIdentity,
                    peerIdentity = peerIdentity,
                    trust = trust,
                ),
            )
        } finally {
            unlockedKey?.close()
            localLabIdentity.close()
            peerLabIdentity.close()
            publicCertificate?.fill(0)
            fixture.clear()
            root.deleteRecursively()
        }
    }

    private data class TestEnvironment(
        val context: Context,
        val namespace: String,
        val engine: OpenPgpEngine,
        val unlockedKey: UnlockedOpenPgpKey,
        val publicCertificate: ByteArray,
        val openPgpFingerprint: String,
        val localIdentity: PairingSyncIdentity,
        val peerIdentity: PairingSyncIdentity,
        val trust: TrustSource,
    ) {
        fun repository(ledger: SyncLedger, vaultId: ByteString) = SyncedVaultRepository(
            ledger = ledger,
            localIdentity = localIdentity,
            trust = trust,
            localDeviceId = localIdentity.publicIdentity.deviceId,
            localVaultId = vaultId,
            openPgpFingerprint = openPgpFingerprint,
            engine = engine,
        )
    }

    private class MemoryTrust(identities: List<SyncIdentity>) : TrustSource {
        private val trusted = identities.associate { it.publicIdentity.deviceId to it.publicIdentity }

        override fun lookup(deviceId: ByteString) = trusted[deviceId]
    }

    private class IsolatedNoBackupContext(
        base: Context,
        private val isolatedRoot: File,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getNoBackupFilesDir(): File = isolatedRoot
    }

    private fun loadFixtureFingerprint(): String {
        val target = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val fixture = SyntheticSyncFixture.load(target)
        return try {
            fixture.fingerprint
        } finally {
            fixture.clear()
        }
    }

    private fun idBytes(id: String): ByteString {
        val uuid = UUID.fromString(id)
        return ByteBuffer.allocate(16)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .array()
            .toByteString()
    }

    private fun randomId(): ByteString = idBytes(UUID.randomUUID().toString())

    private fun uuid(lastByte: Int): String =
        "00000000-0000-0000-0000-${lastByte.toString(16).padStart(12, '0')}"

    private fun <T> success(result: org.kryptopass.android.security.SecurityResult<T>): T =
        when (result) {
            is org.kryptopass.android.security.SecurityResult.Success -> result.value
            is org.kryptopass.android.security.SecurityResult.Failure ->
                throw AssertionError("expected local storage success, got ${result.code}")
        }

    private fun expectSyncError(expected: SyncError, operation: () -> Unit) {
        val failure = captureFailure(operation)
        assertTrue("expected SyncException($expected)", failure is SyncException)
        assertEquals(expected, (failure as SyncException).code)
    }

    private fun captureFailure(operation: () -> Unit): Throwable? = try {
        operation()
        null
    } catch (failure: Exception) {
        failure
    }

    private fun <T> onWorker(block: () -> T): T {
        val task = FutureTask(Callable(block))
        val worker = Thread(task, "synced-vault-repository-test").apply {
            isDaemon = true
            start()
        }
        return try {
            task.get(30, TimeUnit.SECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        } finally {
            if (worker.isAlive) {
                worker.interrupt()
                try {
                    worker.join(5_000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    private companion object {
    }
}
