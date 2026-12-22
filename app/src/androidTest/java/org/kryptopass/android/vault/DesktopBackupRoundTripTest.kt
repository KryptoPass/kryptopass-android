package org.kryptopass.android.vault

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.vaultstore.AndroidVaultStore
import org.kryptopass.vaultstore.BackupImportException
import org.kryptopass.vaultstore.DesktopBackupImport
import org.kryptopass.vaultstore.DesktopBackupSnapshot

/** A backup written by this device is the Desktop store layout that the importer accepts. */
@RunWith(AndroidJUnit4::class)
class DesktopBackupRoundTripTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(base.cacheDir, "desktop-backup-test")
    private val context: Context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = root
    }
    private val magic = "KryptoPass backup 1\u0000".toByteArray(Charsets.US_ASCII)

    @Before
    fun isolate() {
        root.deleteRecursively()
        check(root.mkdirs())
    }

    @After
    fun clean() {
        root.deleteRecursively()
    }

    private fun emptyBackup(): ByteArray {
        val (_, source) = AndroidVaultStore.createRecovered(context)
        return source.use { DesktopBackupSnapshot.create(context, it, "E1".repeat(20)) }
    }

    /** The same backup with one statement run on its database. */
    private fun altered(backup: ByteArray, statement: String): ByteArray {
        val file = File(root, "altered.sqlite")
        file.writeBytes(backup.copyOfRange(magic.size, backup.size))
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL(statement) }
        return (magic + file.readBytes()).also { file.delete() }
    }

    @Test
    fun aSnapshotIsSchemaOneAndImports() {
        val backup = emptyBackup()
        assertEquals(magic.toList(), backup.take(magic.size))
        // Bytes 60..63 of the SQLite header hold user_version.
        assertEquals(listOf<Byte>(0, 0, 0, 1), backup.copyOfRange(magic.size + 60, magic.size + 64).toList())
        val id = DesktopBackupImport.import(context, backup)
        AndroidVaultStore.openRecovered(context, id).use { assertEquals(0, it.objectCount()) }
    }

    @Test
    fun onlyTheCurrentLayoutImports() {
        val backup = emptyBackup()
        val refused = listOf(
            altered(backup, "PRAGMA user_version=2"),
            altered(backup, "DROP TABLE sealed_index"),
            backup.copyOf().also { it[magic.size - 2] = '2'.code.toByte() },
        )
        for (candidate in refused) {
            assertThrows(BackupImportException::class.java) { DesktopBackupImport.import(context, candidate) }
        }
    }
}
