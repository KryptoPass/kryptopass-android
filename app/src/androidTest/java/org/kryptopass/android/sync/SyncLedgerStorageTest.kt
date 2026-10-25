package org.kryptopass.android.sync

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.android.sync.storage.AndroidSyncLedgerStore
import org.kryptopass.pairinglab.LabIdentity
import org.kryptopass.sync.LedgerTransaction
import org.kryptopass.sync.Operation
import org.kryptopass.sync.Revision
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.SyncIdentity
import org.kryptopass.sync.SyncLedger
import org.kryptopass.sync.TrustSource

/** SQLite checks use UUID namespaces in an isolated private no-backup directory, never the normal vault. */
@RunWith(AndroidJUnit4::class)
class SyncLedgerStorageTest {
    @Test
    fun createReopenPersistsHistoryAndMissingOpenDoesNotCreateAStore() = withSandbox { context, namespace ->
        val identity = LabIdentity.generate()
        try {
            val syncIdentity = PairingSyncIdentity(identity)
            val trust = trustFor(syncIdentity)
            val vault = id(0x31)
            val missingNamespace = childNamespace(namespace, "missing")
            val missingFile = databaseFile(context, missingNamespace)
            expectSyncError { onWorker { AndroidSyncLedgerStore.openExisting(context, missingNamespace, vault) } }
            assertFalse(missingFile.exists())

            val created = onWorker { AndroidSyncLedgerStore.create(context, namespace, vault) }
            val root: Revision
            val child: Revision
            try {
                val ledger = onWorker { SyncLedger(created, trust) }
                root = onWorker {
                    ledger.appendLocal(syncIdentity, id(0x32), emptyList(), Operation.WRITE, "first".encodeUtf8())
                }
                child = onWorker {
                    ledger.appendLocal(
                        syncIdentity,
                        root.recordId,
                        listOf(root.revisionId),
                        Operation.WRITE,
                        "second".encodeUtf8(),
                    )
                }
            } finally {
                onWorker { created.close() }
            }

            val reopened = onWorker { AndroidSyncLedgerStore.openExisting(context, namespace, vault) }
            try {
                val restored = onWorker { SyncLedger(reopened, trust) }
                assertEquals(2, onWorker { restored.revisionCount() })
                assertEquals(listOf(child.revisionId), onWorker { restored.heads(root.recordId).map { it.revisionId } })
                assertEquals(child, onWorker { restored.get(child.revisionId) })
                assertEquals(root, onWorker { restored.get(root.revisionId) })
            } finally {
                onWorker { reopened.close() }
            }
        } finally {
            identity.close()
        }
    }

    @Test
    fun wrongVaultCorruptionAndSymlinksFailWithoutRepair() = withSandbox { context, namespace ->
        val identity = LabIdentity.generate()
        try {
            val syncIdentity = PairingSyncIdentity(identity)
            val trust = trustFor(syncIdentity)
            val vault = id(0x41)

            val valid = onWorker { AndroidSyncLedgerStore.create(context, namespace, vault) }
            onWorker { valid.close() }
            val validFile = databaseFile(context, namespace)
            val beforeWrongVault = sha256(validFile.readBytes())
            expectSyncError(SyncError.VAULT_MISMATCH) {
                onWorker { AndroidSyncLedgerStore.openExisting(context, namespace, id(0x42)) }
            }
            assertArrayEquals(beforeWrongVault, sha256(validFile.readBytes()))

            val corruptNamespace = childNamespace(namespace, "corrupt")
            val corrupt = onWorker { AndroidSyncLedgerStore.create(context, corruptNamespace, vault) }
            onWorker { corrupt.close() }
            val corruptFile = databaseFile(context, corruptNamespace)
            RandomAccessFile(corruptFile, "rw").use { file ->
                file.seek(0)
                file.writeByte(0)
            }
            val corruptBytesHash = sha256(corruptFile.readBytes())
            expectSyncError(SyncError.INVALID_LEDGER) {
                onWorker { AndroidSyncLedgerStore.openExisting(context, corruptNamespace, vault) }
            }
            assertArrayEquals(corruptBytesHash, sha256(corruptFile.readBytes()))

            val linkNamespace = childNamespace(namespace, "link")
            val linkFile = databaseFile(context, linkNamespace)
            val target = File(ledgerDirectory(context), "${namespace}_sentinel")
            target.writeBytes("isolated symlink target".toByteArray())
            val targetHash = sha256(target.readBytes())
            Os.symlink(target.absolutePath, linkFile.absolutePath)
            expectSyncError(SyncError.INVALID_LEDGER) {
                onWorker { AndroidSyncLedgerStore.openExisting(context, linkNamespace, vault) }
            }
            expectSyncError(SyncError.INVALID_LEDGER) {
                onWorker { AndroidSyncLedgerStore.create(context, linkNamespace, vault) }
            }
            assertTrue(linkFile.isFile)
            assertArrayEquals(targetHash, sha256(target.readBytes()))
        } finally {
            identity.close()
        }
    }

    @Test
    fun explicitSqliteTransactionRollsBackAllInsertedObjectsOnFailure() = withSandbox { context, namespace ->
        val identity = LabIdentity.generate()
        try {
            val syncIdentity = PairingSyncIdentity(identity)
            val store = onWorker { AndroidSyncLedgerStore.create(context, namespace, id(0x51)) }
            try {
                val revision = Revision.sign(
                    vaultId = store.vaultId,
                    recordId = id(0x52),
                    revisionId = id(0x53),
                    parents = emptyList(),
                    operation = Operation.WRITE,
                    ciphertext = "rollback-only".encodeUtf8(),
                    identity = syncIdentity,
                )
                expectSyncError(SyncError.STORAGE) {
                    onWorker {
                        store.transaction { transaction ->
                            transaction.insert(revision)
                            throw SyncException(SyncError.STORAGE)
                        }
                    }
                }
                val ledger = onWorker { SyncLedger(store, trustFor(syncIdentity)) }
                assertEquals(0, onWorker { ledger.revisionCount() })
                assertNull(onWorker { ledger.get(revision.revisionId) })
            } finally {
                onWorker { store.close() }
            }
        } finally {
            identity.close()
        }
    }

    @Test
    fun twoConcurrentStoreHandlesAllowOnlyOneCompareAndSwapAppend() = withSandbox { context, namespace ->
        val alice = LabIdentity.generate()
        val bob = LabIdentity.generate()
        try {
            val aliceSync = PairingSyncIdentity(alice)
            val bobSync = PairingSyncIdentity(bob)
            val trust = trustFor(aliceSync, bobSync)
            val vault = id(0x61)
            val record = id(0x62)
            val firstStore = onWorker { AndroidSyncLedgerStore.create(context, namespace, vault) }
            val secondStore = onWorker { AndroidSyncLedgerStore.openExisting(context, namespace, vault) }
            try {
                val firstLedger = onWorker { SyncLedger(firstStore, trust) }
                val root = onWorker {
                    firstLedger.appendLocal(aliceSync, record, emptyList(), Operation.WRITE, "root".encodeUtf8())
                }
                val secondLedger = onWorker { SyncLedger(secondStore, trust) }

                val start = CountDownLatch(1)
                val executor = Executors.newFixedThreadPool(2)
                try {
                    val left = executor.submit(Callable {
                        start.await(10, TimeUnit.SECONDS)
                        appendAttempt(firstLedger, aliceSync, record, root.revisionId, "alice edit")
                    })
                    val right = executor.submit(Callable {
                        start.await(10, TimeUnit.SECONDS)
                        appendAttempt(secondLedger, bobSync, record, root.revisionId, "bob edit")
                    })
                    start.countDown()
                    val outcomes = listOf(left.get(30, TimeUnit.SECONDS), right.get(30, TimeUnit.SECONDS))
                    assertEquals(1, outcomes.count { it.revision != null })
                    assertEquals(1, outcomes.count { it.error == SyncError.HEAD_CONFLICT })
                    assertEquals(2, onWorker { firstLedger.revisionCount() })
                    val firstHeads = onWorker { firstLedger.heads(record).map { it.revisionId } }
                    val secondHeads = onWorker { secondLedger.heads(record).map { it.revisionId } }
                    assertEquals(1, firstHeads.size)
                    assertEquals(firstHeads, secondHeads)
                } finally {
                    executor.shutdownNow()
                }
            } finally {
                onWorker { firstStore.close() }
                onWorker { secondStore.close() }
            }
        } finally {
            alice.close()
            bob.close()
        }
    }

    @Test
    fun sqliteStoreRejectsNestedEscapedAndCrossThreadTransactionHandles() = withSandbox { context, namespace ->
        val identity = LabIdentity.generate()
        try {
            val syncIdentity = PairingSyncIdentity(identity)
            val trust = trustFor(syncIdentity)
            val store = onWorker { AndroidSyncLedgerStore.create(context, namespace, id(0x68)) }
            try {
                val inserted = Revision.sign(
                    vaultId = store.vaultId,
                    recordId = id(0x69),
                    revisionId = id(0x6a),
                    parents = emptyList(),
                    operation = Operation.WRITE,
                    ciphertext = "committed".encodeUtf8(),
                    identity = syncIdentity,
                )
                val notInserted = Revision.sign(
                    vaultId = store.vaultId,
                    recordId = id(0x69),
                    revisionId = id(0x6b),
                    parents = listOf(inserted.revisionId),
                    operation = Operation.WRITE,
                    ciphertext = "must remain absent".encodeUtf8(),
                    identity = syncIdentity,
                )

                expectSyncError(SyncError.STORAGE) {
                    onWorker {
                        store.transaction {
                            store.transaction { nested -> nested.index() }
                        }
                    }
                }
                assertEquals(0, onWorker { SyncLedger(store, trust).revisionCount() })

                var escaped: LedgerTransaction? = null
                onWorker {
                    store.transaction { transaction ->
                        escaped = transaction
                        transaction.insert(inserted)
                    }
                }
                expectSyncError(SyncError.STORAGE) { checkNotNull(escaped).index() }
                expectSyncError(SyncError.STORAGE) { checkNotNull(escaped).insert(notInserted) }
                assertEquals(1, onWorker { SyncLedger(store, trust).revisionCount() })

                val callbackEntered = CountDownLatch(1)
                val callbackRelease = CountDownLatch(1)
                var active: LedgerTransaction? = null
                val task = FutureTask(Callable {
                    store.transaction { transaction ->
                        active = transaction
                        callbackEntered.countDown()
                        if (!callbackRelease.await(10, TimeUnit.SECONDS)) {
                            throw AssertionError("SQLite transaction callback timed out")
                        }
                        transaction.index()
                    }
                })
                Thread(task, "sqlite-ledger-owner-test").apply { isDaemon = true }.start()
                assertTrue(callbackEntered.await(10, TimeUnit.SECONDS))
                try {
                    expectSyncError(SyncError.STORAGE) { checkNotNull(active).index() }
                } finally {
                    callbackRelease.countDown()
                }
                task.get(15, TimeUnit.SECONDS)
                assertEquals(1, onWorker { SyncLedger(store, trust).revisionCount() })
                assertNull(onWorker { SyncLedger(store, trust).get(notInserted.revisionId) })
            } finally {
                onWorker { store.close() }
            }
        } finally {
            identity.close()
        }
    }

    @Test
    fun twoMegabyteCiphertextUsesSmallChunkRowsAndReopensWithoutCursorWindowOverflow() = withSandbox { context, namespace ->
        val identity = LabIdentity.generate()
        try {
            val syncIdentity = PairingSyncIdentity(identity)
            val trust = trustFor(syncIdentity)
            val vault = id(0x71)
            val store = onWorker { AndroidSyncLedgerStore.create(context, namespace, vault) }
            val ciphertext = ByteArray(2 * 1024 * 1024) { (it and 0xff).toByte() }
            val revision: Revision
            try {
                val ledger = onWorker { SyncLedger(store, trust) }
                revision = onWorker {
                    ledger.appendLocal(
                        syncIdentity,
                        id(0x72),
                        emptyList(),
                        Operation.WRITE,
                        ciphertext.toByteString(),
                    )
                }
            } finally {
                onWorker { store.close() }
            }

            val db = SQLiteDatabase.openDatabase(databaseFile(context, namespace).absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            val rowStats = try {
                db.rawQuery(
                    "SELECT COUNT(*), MAX(length(data)), SUM(length(data)) " +
                        "FROM revision_ciphertext_chunks WHERE revision_id = X'${revision.revisionId.hex()}'",
                    null,
                ).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    Triple(cursor.getInt(0), cursor.getInt(1), cursor.getLong(2))
                }
            } finally {
                db.close()
            }
            assertTrue(rowStats.first > 1)
            assertTrue(rowStats.second <= 48 * 1024)
            assertEquals(ciphertext.size.toLong(), rowStats.third)

            val reopened = onWorker { AndroidSyncLedgerStore.openExisting(context, namespace, vault) }
            try {
                val restoredLedger = onWorker { SyncLedger(reopened, trust) }
                val restored = assertNotNullRevision(onWorker { restoredLedger.get(revision.revisionId) })
                assertArrayEquals(ciphertext, restored.ciphertext.toByteArray())
            } finally {
                onWorker { reopened.close() }
                ciphertext.fill(0)
            }
        } finally {
            identity.close()
        }
    }

    @Test
    fun signedTamperingAndUnknownAuthorsAreRejectedWithoutRepairOrTrustEnrollment() = withSandbox { context, namespace ->
        val alice = LabIdentity.generate()
        val bob = LabIdentity.generate()
        try {
            val aliceSync = PairingSyncIdentity(alice)
            val bobSync = PairingSyncIdentity(bob)
            val vault = id(0x81)

            val tamperNamespace = childNamespace(namespace, "tamper")
            val tamperStore = onWorker { AndroidSyncLedgerStore.create(context, tamperNamespace, vault) }
            val tamperRevision: Revision
            try {
                val ledger = onWorker { SyncLedger(tamperStore, trustFor(aliceSync)) }
                tamperRevision = onWorker {
                    ledger.appendLocal(aliceSync, id(0x82), emptyList(), Operation.WRITE, "signed".encodeUtf8())
                }
            } finally {
                onWorker { tamperStore.close() }
            }
            val tamperedSignature = tamperRevision.signature.toByteArray().also { it[0] = (it[0].toInt() xor 1).toByte() }
            val tamperedRevision = Revision(
                vaultId = tamperRevision.vaultId,
                recordId = tamperRevision.recordId,
                revisionId = tamperRevision.revisionId,
                parentRevisionIds = tamperRevision.parentRevisionIds,
                authorDeviceId = tamperRevision.authorDeviceId,
                operation = tamperRevision.operation,
                ciphertext = tamperRevision.ciphertext,
                contentHash = tamperRevision.contentHash,
                signature = tamperedSignature.toByteString(),
            )
            updateRevisionSignature(databaseFile(context, tamperNamespace), tamperedRevision)
            val tamperFileHash = sha256(databaseFile(context, tamperNamespace).readBytes())
            val tamperedStore = onWorker {
                AndroidSyncLedgerStore.openExisting(context, tamperNamespace, vault)
            }
            try {
                expectSyncError(SyncError.INVALID_SIGNATURE) {
                    onWorker { SyncLedger(tamperedStore, trustFor(aliceSync)) }
                }
            } finally {
                onWorker { tamperedStore.close() }
            }
            assertArrayEquals(tamperFileHash, sha256(databaseFile(context, tamperNamespace).readBytes()))

            val unknownNamespace = childNamespace(namespace, "unknown")
            val unknownStore = onWorker { AndroidSyncLedgerStore.create(context, unknownNamespace, vault) }
            try {
                val allAuthorsLedger = onWorker { SyncLedger(unknownStore, trustFor(aliceSync, bobSync)) }
                onWorker {
                    allAuthorsLedger.appendLocal(bobSync, id(0x83), emptyList(), Operation.WRITE, "unknown here".encodeUtf8())
                }
            } finally {
                onWorker { unknownStore.close() }
            }
            val unknownFile = databaseFile(context, unknownNamespace)
            val unknownFileHash = sha256(unknownFile.readBytes())
            val reopenedUnknown = onWorker {
                AndroidSyncLedgerStore.openExisting(context, unknownNamespace, vault)
            }
            try {
                expectSyncError(SyncError.UNKNOWN_AUTHOR) {
                    onWorker { SyncLedger(reopenedUnknown, trustFor(aliceSync)) }
                }
            } finally {
                onWorker { reopenedUnknown.close() }
            }
            assertArrayEquals(unknownFileHash, sha256(unknownFile.readBytes()))
        } finally {
            alice.close()
            bob.close()
        }
    }

    private fun appendAttempt(
        ledger: SyncLedger,
        identity: PairingSyncIdentity,
        recordId: ByteString,
        expectedHead: ByteString,
        ciphertext: String,
    ): AppendAttempt = try {
        AppendAttempt(
            revision = ledger.appendLocal(
                identity,
                recordId,
                listOf(expectedHead),
                Operation.WRITE,
                ciphertext.encodeUtf8(),
            ),
        )
    } catch (error: SyncException) {
        AppendAttempt(error = error.code)
    }

    private fun updateRevisionSignature(databaseFile: File, revision: Revision) {
        val signature = revision.signature.hex()
        val revisionHash = revision.objectHash().hex()
        val revisionId = revision.revisionId.hex()
        val databaseMode = Os.stat(databaseFile.path).st_mode and FILE_PERMISSION_MASK
        val directoryMode = Os.stat(checkNotNull(databaseFile.parentFile).path).st_mode and FILE_PERMISSION_MASK
        assertEquals(PRIVATE_FILE_MODE, databaseMode)
        assertEquals(PRIVATE_DIRECTORY_MODE, directoryMode)

        val db = openFixtureDatabase(databaseFile, SQLiteDatabase.OPEN_READWRITE)
        try {
            val schemaBefore = schemaObjects(db)
            assertFalse(schemaBefore.any { it.name == "android_metadata" })
            val rowBefore = storedRevisionColumns(db, revision.revisionId)
            db.execSQL(
                "UPDATE revisions SET signature = X'$signature', revision_hash = X'$revisionHash' " +
                    "WHERE revision_id = X'$revisionId'",
            )
            assertEquals(schemaBefore, schemaObjects(db))
            val rowAfter = storedRevisionColumns(db, revision.revisionId)
            assertArrayEquals(rowBefore.revisionId, rowAfter.revisionId)
            assertArrayEquals(rowBefore.recordId, rowAfter.recordId)
            assertArrayEquals(rowBefore.authorDeviceId, rowAfter.authorDeviceId)
            assertEquals(rowBefore.operation, rowAfter.operation)
            assertEquals(rowBefore.ciphertextLength, rowAfter.ciphertextLength)
            assertArrayEquals(rowBefore.contentHash, rowAfter.contentHash)
            assertFalse(MessageDigest.isEqual(rowBefore.signature, rowAfter.signature))
            assertArrayEquals(revision.signature.toByteArray(), rowAfter.signature)
            assertFalse(MessageDigest.isEqual(rowBefore.revisionHash, rowAfter.revisionHash))
            assertArrayEquals(revision.objectHash().toByteArray(), rowAfter.revisionHash)
        } finally {
            try {
                db.close()
            } finally {
                // SQLite's direct test handle can widen an existing file's mode on some Android versions.
                Os.chmod(databaseFile.path, databaseMode)
            }
        }

        assertEquals(databaseMode, Os.stat(databaseFile.path).st_mode and FILE_PERMISSION_MASK)
        assertEquals(directoryMode, Os.stat(checkNotNull(databaseFile.parentFile).path).st_mode and FILE_PERMISSION_MASK)
    }

    private fun openFixtureDatabase(file: File, flags: Int): SQLiteDatabase {
        val parameters = SQLiteDatabase.OpenParams.Builder()
            .setOpenFlags(flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            .build()
        return SQLiteDatabase.openDatabase(file, parameters)
    }

    private fun schemaObjects(database: SQLiteDatabase): List<SchemaObject> =
        database.rawQuery(
            "SELECT type, name, tbl_name, COALESCE(sql, '') FROM sqlite_master " +
                "WHERE name NOT LIKE 'sqlite_%' ORDER BY type, name",
            null,
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        SchemaObject(
                            type = cursor.getString(0),
                            name = cursor.getString(1),
                            tableName = cursor.getString(2),
                            sql = cursor.getString(3),
                        ),
                    )
                }
            }
        }

    private fun storedRevisionColumns(database: SQLiteDatabase, revisionId: ByteString): StoredRevisionColumns {
        return database.rawQuery(
            "SELECT revision_id, record_id, author_device_id, operation, ciphertext_length, " +
                "content_hash, signature, revision_hash FROM revisions " +
                "WHERE revision_id = X'${revisionId.hex()}'",
            null,
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            val columns = StoredRevisionColumns(
                revisionId = cursor.getBlob(0),
                recordId = cursor.getBlob(1),
                authorDeviceId = cursor.getBlob(2),
                operation = cursor.getLong(3),
                ciphertextLength = cursor.getLong(4),
                contentHash = cursor.getBlob(5),
                signature = cursor.getBlob(6),
                revisionHash = cursor.getBlob(7),
            )
            assertFalse(cursor.moveToNext())
            columns
        }
    }

    private fun <T> withSandbox(block: (Context, String) -> T): T {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val namespace = "s_${UUID.randomUUID().toString().replace("-", "")}" // 34 characters, including room for test suffixes.
        try {
            return block(context, namespace)
        } finally {
            val directory = ledgerDirectory(context)
            val prefix = "kryptopass-sync-ledger-v1-$namespace"
            directory.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
            File(directory, "${namespace}_sentinel").delete()
        }
    }

    private fun databaseFile(context: Context, namespace: String): File =
        File(ledgerDirectory(context), "kryptopass-sync-ledger-v1-$namespace.db")

    private fun ledgerDirectory(context: Context): File =
        File(context.noBackupFilesDir, "kryptopass-sync-ledgers-v1")

    private fun childNamespace(namespace: String, suffix: String): String {
        val child = "${namespace}_$suffix"
        check(child.length <= 48)
        return child
    }

    private fun <T> onWorker(block: () -> T): T {
        val task = FutureTask(Callable(block))
        Thread(task, "sync-ledger-storage-test").apply { isDaemon = true }.start()
        return try {
            task.get(30, TimeUnit.SECONDS)
        } catch (failure: ExecutionException) {
            when (val cause = failure.cause ?: failure) {
                is RuntimeException -> throw cause
                is Error -> throw cause
                else -> throw AssertionError("sync storage worker failed", cause)
            }
        }
    }

    private fun id(value: Int): ByteString = ByteArray(16).also { bytes -> bytes[15] = value.toByte() }.toByteString()

    private fun trustFor(vararg identities: SyncIdentity): TrustSource {
        val trusted = identities.associate { it.publicIdentity.deviceId to it.publicIdentity }
        return TrustSource { deviceId -> trusted[deviceId] }
    }

    private fun assertNotNullRevision(revision: Revision?): Revision =
        revision ?: throw AssertionError("revision was not stored")

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun expectSyncError(expected: SyncError? = null, block: () -> Unit) {
        try {
            block()
            throw AssertionError("expected SyncException")
        } catch (failure: SyncException) {
            if (expected != null) assertEquals(expected, failure.code)
        }
    }

    private data class AppendAttempt(
        val revision: Revision? = null,
        val error: SyncError? = null,
    )

    private data class SchemaObject(
        val type: String,
        val name: String,
        val tableName: String,
        val sql: String,
    )

    private data class StoredRevisionColumns(
        val revisionId: ByteArray,
        val recordId: ByteArray,
        val authorDeviceId: ByteArray,
        val operation: Long,
        val ciphertextLength: Long,
        val contentHash: ByteArray,
        val signature: ByteArray,
        val revisionHash: ByteArray,
    )

    private companion object {
        const val FILE_PERMISSION_MASK = 0x1ff
        const val PRIVATE_FILE_MODE = 0x180
        const val PRIVATE_DIRECTORY_MODE = 0x1c0
    }
}
