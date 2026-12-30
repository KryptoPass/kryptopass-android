package org.kryptopass.store

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.sync.Clock
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.Statements
import org.kryptopass.sync.TestIdentity
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.bytes
import org.kryptopass.sync.certificate
import org.kryptopass.sync.filled
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A backup written by this device is the Desktop store layout that the importer accepts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [RealFilesOs::class])
class DesktopBackupRoundTripTest {
    private val worker = Executors.newSingleThreadExecutor()
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val magic = "KryptoPass backup 1\u0000".toByteArray(Charsets.US_ASCII)
    private val key = filled(20, 0xe1)
    private val content = ByteArray(120 * 1024) { (it % 251).toByte() }.bytes()

    @Before
    fun actAsTheFileOwner() {
        org.robolectric.shadows.ShadowProcess.setUid(android.system.Os.lstat(context.noBackupFilesDir.absolutePath).st_uid)
    }

    @After
    fun stop() {
        worker.shutdownNow()
    }

    private fun onWorker(block: () -> Unit): Unit = try {
        worker.submit(Callable(block)).get()
    } catch (failure: ExecutionException) {
        throw failure.cause ?: failure
    }

    private fun backup(): ByteArray {
        val author = TestIdentity(1, 2)
        val version = Version.sign(
            RecordKind.ITEM, filled(16, 1), filled(16, 2), emptyList(), Clock(5, 0), listOf(key), filled(32, 3),
            blobHash(content), emptyList(), author,
        )
        return AndroidVaultStore.open(context).use { store ->
            store.join(listOf(version), mapOf(blobHash(content) to content), Statements(listOf(certificate(author, key))))
            DesktopBackupSnapshot.create(context, store, "E1".repeat(20))
        }
    }

    /** The same backup with one statement run on its database. */
    private fun altered(backup: ByteArray, statement: String): ByteArray {
        val file = File(context.cacheDir, "altered.sqlite")
        file.writeBytes(backup.copyOfRange(magic.size, backup.size))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(statement) }
        return (magic + file.readBytes()).also { file.delete() }
    }

    @Test
    fun aSnapshotIsSchemaOneAndReadsBackWhole() = onWorker {
        val backup = backup()
        assertEquals(magic.toList(), backup.take(magic.size))
        // Bytes 60..63 of the SQLite header hold user_version.
        assertEquals(listOf<Byte>(0, 0, 0, 1), backup.copyOfRange(magic.size + 60, magic.size + 64).toList())
        val copy = DesktopBackupImport.read(context, backup).copy
        copy.versions.single().verify(TestIdentity(1, 2).publicIdentity)
        assertEquals(content, copy.blobs[blobHash(content)])
        assertEquals(1, copy.statements.certificates.size)
        val left = File(context.noBackupFilesDir, "kryptopass-backup-staging").listFiles().orEmpty()
        assertEquals("nothing is left on the disk", 0, left.size)
    }

    @Test
    fun onlyTheCurrentLayoutIsRead() = onWorker {
        val backup = backup()
        val refused = listOf(
            altered(backup, "PRAGMA user_version=2"),
            altered(backup, "DROP TABLE sealed_index"),
            backup.copyOf().also { it[magic.size - 2] = '2'.code.toByte() },
        )
        for (candidate in refused) assertThrows(BackupImportException::class.java) { DesktopBackupImport.read(context, candidate) }
    }
}
