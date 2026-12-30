package org.kryptopass.store

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.ByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.sync.Clock
import org.kryptopass.sync.Deletion
import org.kryptopass.sync.RecordKind
import org.kryptopass.sync.SyncException
import org.kryptopass.sync.TestIdentity
import org.kryptopass.sync.Version
import org.kryptopass.sync.blobHash
import org.kryptopass.sync.bytes
import org.kryptopass.sync.filled
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.kryptopass.store.VaultFolder.Companion.OUR_MARK

/** The rows of what counts as what, on the real SQLite. The permissions of a phone are not proven here. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, shadows = [RealFilesOs::class])
class SqliteVaultPlaceTest {
    private val folder by lazy { VaultFolder() }
    private val place by lazy { SqliteVaultPlace(folder.noBackup, Dispatchers.IO) }
    private val worker = Executors.newSingleThreadExecutor()
    private val author = TestIdentity(1, 2)
    private val empty = VaultFile.Present(0, emptySet())

    @After fun stop() {
        worker.shutdownNow()
        folder.directory.walk().forEach { it.setReadable(true); it.setWritable(true) }
    }

    private fun <T> onWorker(block: () -> T): T = try {
        worker.submit(Callable(block)).get()
    } catch (failure: ExecutionException) {
        throw failure.cause ?: failure
    }

    private fun look() = runBlocking { place.look() }

    private fun create() = runBlocking { place.create() }

    private fun assumeNotRoot() = assumeFalse(System.getProperty("user.name") == "root")

    /** It says [expected] and touches nothing; and if it is not absent, nor does [create]. */
    private fun says(expected: VaultFile) {
        val before = folder.snapshot()
        assertEquals(expected, look())
        assertEquals(before, folder.snapshot())
        if (expected != VaultFile.Absent) {
            assertFalse(create())
            assertEquals(before, folder.snapshot())
        }
    }

    /** Nothing to rescue: it can be created over it. */
    private fun absentAndCreatable() {
        says(VaultFile.Absent)
        assertTrue(create())
        assertEquals(empty, look())
        assertEquals(setOf("vault.db"), folder.directory.list()!!.toSet())
    }

    private fun vaultBytes(): ByteArray {
        assertTrue(create())
        return folder.database.readBytes()
    }

    private fun version(record: Int, id: Int, keys: List<ByteString>): Pair<Version, ByteString> {
        val content = "content $id".toByteArray().bytes()
        return Version.sign(
            RecordKind.ITEM, filled(16, record), filled(16, id), emptyList(), Clock(1_000L + id, 0), keys,
            filled(32, id), blobHash(content), emptyList(), author,
        ) to content
    }

    private fun addVersion(record: Int, id: Int, keys: List<ByteString>) = onWorker {
        place.open().use { store ->
            val (signed, content) = version(record, id, keys)
            store.appendLocal(signed, listOf(content), emptyList())
        }
    }

    // Row 1

    @Test fun aFolderThatCannotBeListedIsUnreadable() {
        assumeNotRoot()
        assertTrue(create())
        folder.permissions(folder.directory, "---------")
        assertEquals(VaultFile.Unreadable, look())
        assertFalse(create())
    }

    @Test fun aFileThatCannotBeReadIsUnreadable() {
        assumeNotRoot()
        assertTrue(create())
        folder.permissions(folder.database, "---------")
        assertEquals(VaultFile.Unreadable, look())
        assertFalse(create())
    }

    // Row 2

    @Test fun nothingIsAbsent() = absentAndCreatable()

    @Test fun anEmptyFolderIsAbsentAndItsPermissionsAreClosedWhenCreating() {
        folder.make("rwxr-xr-x")
        says(VaultFile.Absent)
        assertTrue(create())
        assertEquals("rwx------", java.nio.file.attribute.PosixFilePermissions.toString(java.nio.file.Files.getPosixFilePermissions(folder.directory.toPath())))
        assertEquals(empty, look())
    }

    @Test fun whatACreationThatWasCutLeftIsAbsent() {
        folder.write("vault.new", byteArrayOf(1, 2, 3))
        folder.write("vault.new-journal", byteArrayOf(4))
        absentAndCreatable()
    }

    // Row 3

    @Test fun openToOthersIsDamaged() {
        assertTrue(create())
        folder.permissions(folder.directory, "rwxr-xr-x")
        says(VaultFile.Damaged)
        folder.permissions(folder.directory, "rwx------")
        folder.permissions(folder.database, "rw-r--r--")
        says(VaultFile.Damaged)
    }

    // Rows 4 and 5

    @Test fun anEmptyFileIsAbsent() {
        folder.write("vault.db")
        absentAndCreatable()
    }

    @Test fun onePageWithOurMarkAndNoTablesIsAbsent() {
        folder.sqlite(OUR_MARK)
        assertEquals(4096L, folder.database.length())
        absentAndCreatable()
    }

    @Test fun theCutBetweenTheTwoMarksOfThePrototypeAndAfterThemIsAbsent() {
        folder.sqlite(OUR_MARK, "PRAGMA user_version=2")
        absentAndCreatable()
    }

    // Row 6

    @Test fun aLogIsDamagedWithoutOpeningIt() {
        assertTrue(create())
        for (name in listOf("vault.db-wal", "vault.db-shm")) {
            val log = folder.write(name, byteArrayOf(1))
            says(VaultFile.Damaged)
            log.delete()
        }
        folder.database.writeBytes(ByteArray(0))
        folder.write("vault.db-wal")
        says(VaultFile.Damaged)
    }

    // Row 7

    @Test fun aVaultSaysItsObjectsAndTheKeysOfBoth() {
        assertTrue(create())
        val (a, b, c) = listOf(filled(20, 0xa1), filled(20, 0xb2), filled(20, 0xc3))
        addVersion(1, 1, listOf(a))
        addVersion(2, 2, listOf(b))
        addVersion(3, 3, listOf(a))
        onWorker {
            place.open().use { it.removeLocal(Deletion.sign(RecordKind.ITEM, filled(16, 3), Clock(9_000, 0), listOf(c), author), listOf(filled(16, 3))) }
        }
        val keys = setOf("A1".repeat(20), "B2".repeat(20), "C3".repeat(20))
        says(VaultFile.Present(3, keys))
    }

    @Test fun aVaultWithOnlyADeletedItemSaysTheKeyOfItsMark() {
        assertTrue(create())
        addVersion(1, 1, listOf(filled(20, 0xa1)))
        onWorker {
            place.open().use { it.removeLocal(Deletion.sign(RecordKind.ITEM, filled(16, 1), Clock(9_000, 0), listOf(filled(20, 0xc3)), author), listOf(filled(16, 1))) }
        }
        says(VaultFile.Present(1, setOf("C3".repeat(20))))
    }

    @Test fun aPageThatSqliteCallsCorruptIsDamaged() {
        assertTrue(create())
        addVersion(1, 1, listOf(filled(20, 0xa1)))
        val page = SQLiteDatabase.openDatabase(folder.database.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            db.rawQuery("SELECT rootpage FROM sqlite_master WHERE name = 'version_recipients'", null).use { it.moveToFirst(); it.getInt(0) }
        }
        val bytes = folder.database.readBytes()
        bytes.fill(0x5a, (page - 1) * 4096, page * 4096)
        folder.database.writeBytes(bytes)
        says(VaultFile.Damaged)
    }

    // Row 8

    @Test fun ourMarkWithAnotherVersionOrOnlySomeTablesIsAnotherVersion() {
        folder.sqlite(OUR_MARK, "PRAGMA user_version=3", "CREATE TABLE versions (id BLOB)")
        says(VaultFile.OtherVersion)
        folder.directory.deleteRecursively()
        folder.sqlite(OUR_MARK, "PRAGMA user_version=3")
        says(VaultFile.OtherVersion)
        folder.directory.deleteRecursively()
        folder.sqlite(OUR_MARK, "PRAGMA user_version=2", "CREATE TABLE versions (id BLOB)")
        says(VaultFile.OtherVersion)
        folder.directory.deleteRecursively()
        assertTrue(create())
        SQLiteDatabase.openDatabase(folder.database.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            .use { it.execSQL("PRAGMA user_version=7") }
        says(VaultFile.OtherVersion)
    }

    // Row 9

    @Test fun aBigVaultWhoseFirstPageSaysThereAreNoTablesIsDamaged() {
        val bytes = vaultBytes()
        assertTrue(bytes.size > 4096)
        // The number of cells of the page of the schema, after the 100 bytes of the header of the file.
        bytes[103] = 0
        bytes[104] = 0
        folder.database.writeBytes(bytes)
        says(VaultFile.Damaged)
    }

    @Test fun whatMayHoldSomethingToRescueIsDamaged() {
        val cases: List<() -> Unit> = listOf(
            { folder.write("vault.db", "not sqlite at all".toByteArray()) },
            { folder.sqlite("PRAGMA application_id=5", "CREATE TABLE t (a)") },
            { folder.sqlite("CREATE TABLE t (a)") },
            { folder.sqlite(OUR_MARK, "PRAGMA user_version=2", "CREATE TABLE something (a)") },
            { folder.write("vault.db"); folder.write("vault.db-journal") },
            { folder.write("vault.db-journal") },
            { folder.write("something", byteArrayOf(1)) },
            { folder.make(); File(folder.directory, "vault.db").mkdir(); folder.permissions(File(folder.directory, "vault.db"), "rwx------") },
            { folder.directory.writeText("a file where the folder goes") },
        )
        cases.forEachIndexed { index, make ->
            folder.directory.deleteRecursively()
            make()
            try {
                says(VaultFile.Damaged)
            } catch (failure: AssertionError) {
                throw AssertionError("case $index", failure)
            }
        }
    }

    // The journal

    @Test fun aChangeCutInTheMiddleIsUndoneAndWhatWasThereStays() {
        assertTrue(create())
        addVersion(1, 1, listOf(filled(20, 0xa1)))
        val saved = folder.database.readBytes()
        lateinit var halfWritten: ByteArray
        lateinit var journal: ByteArray
        SQLiteDatabase.openDatabase(folder.database.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
            db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
            db.execSQL("PRAGMA cache_size=1")
            db.beginTransaction()
            db.execSQL("DELETE FROM versions")
            repeat(200) { db.execSQL("INSERT INTO peer_records VALUES (randomblob(2000), randomblob(2000))") }
            halfWritten = folder.database.readBytes()
            journal = folder.journal.readBytes()
            db.endTransaction()
        }
        assertFalse(halfWritten.contentEquals(saved))
        folder.write("vault.db", halfWritten)
        folder.write("vault.db-journal", journal)

        assertEquals(VaultFile.Present(1, setOf("A1".repeat(20))), look())
        assertArrayEquals(saved, folder.database.readBytes())
        assertFalse(folder.journal.exists())
    }

    @Test fun anOldJournalStopsCreatingAlsoAnEmptyOne() {
        folder.write("vault.db-journal")
        assertFalse(create())
        assertFalse(folder.database.exists())
        folder.journal.writeBytes(byteArrayOf(1, 2))
        assertFalse(create())
        assertFalse(folder.database.exists())
    }

    // Create

    @Test fun withoutBeingAbleToWriteItAnswersFalseAndLaterWorks() {
        assumeNotRoot()
        folder.permissions(folder.noBackup, "r-x------")
        try {
            assertFalse(create())
            assertFalse(folder.directory.exists())
        } finally {
            folder.permissions(folder.noBackup, "rwx------")
        }
        assertTrue(create())
    }

    // Open

    @Test fun openWithoutAVaultFailsAndLeavesNothing() {
        assertThrows(SyncException::class.java) { onWorker { place.open() } }
        assertFalse(folder.directory.exists())
        folder.write("vault.db")
        assertThrows(SyncException::class.java) { onWorker { place.open() } }
        assertEquals(0L, folder.database.length())
    }

    @Test fun onlyOneIsOpenAtATime() {
        assertTrue(create())
        val first = onWorker { place.open() }
        assertThrows(SyncException::class.java) { onWorker { place.open() } }
        onWorker { first.close() }
        onWorker { place.open().close() }
    }

    @Test fun lookingAtTheOpenOneWhileItIsWrittenSaysPresent() {
        assertTrue(create())
        val store = onWorker { place.open() }
        val go = AtomicBoolean(true)
        var written = 0
        val writer = thread {
            while (go.get() && written < 60) {
                val (signed, content) = version(written + 1, written + 1, listOf(filled(20, 0xa1)))
                store.appendLocal(signed, listOf(content), emptyList())
                written++
            }
        }
        val seen = (1..40).map { look() }
        go.set(false)
        writer.join()
        assertTrue(seen.all { it is VaultFile.Present })
        onWorker { assertEquals(VaultFile.Present(written, if (written == 0) emptySet() else setOf("A1".repeat(20))), look()); store.close() }
    }
}
