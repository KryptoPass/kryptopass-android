package org.kryptopass.store

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import org.robolectric.RuntimeEnvironment

/** The folder of the vault, to put in it whatever a test needs. */
class VaultFolder {
    val noBackup: File = RuntimeEnvironment.getApplication().noBackupFilesDir.canonicalFile
    val directory = File(noBackup, "kryptopass-vault-v1")
    val database = File(directory, "vault.db")
    val journal = File(directory, "vault.db-journal")

    init {
        org.robolectric.shadows.ShadowProcess.setUid(android.system.Os.lstat(noBackup.absolutePath).st_uid)
    }

    fun permissions(file: File, mode: String) {
        Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString(mode))
    }

    fun make(mode: String = "rwx------") {
        directory.mkdir()
        permissions(directory, mode)
    }

    fun write(name: String, bytes: ByteArray = ByteArray(0), mode: String = "rw-------"): File {
        if (!directory.exists()) make()
        return File(directory, name).apply {
            writeBytes(bytes)
            permissions(this, mode)
        }
    }

    /** A real SQLite file, made by hand, that is what [statements] leave. */
    fun sqlite(vararg statements: String) {
        if (!directory.exists()) make()
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.CREATE_IF_NECESSARY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            .use { db -> statements.forEach { db.execSQL(it) } }
        permissions(database, "rw-------")
    }

    /** Every file with its bytes and who can touch it. */
    fun snapshot(): Map<String, Pair<String, Set<*>>> = if (!directory.exists()) emptyMap() else
        (listOf(directory) + directory.walk().drop(1)).associate { file ->
            val content = if (file.isDirectory) "folder" else file.readBytes().joinToString(",")
            file.name to (content to Files.getPosixFilePermissions(file.toPath()))
        }

    companion object {
        const val OUR_MARK = "PRAGMA application_id=1263555378"
    }
}
