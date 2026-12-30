package org.kryptopass.peers

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Proven damage of what is stored, as opposed to a disk that does not answer. */
internal class TrustDamaged : Exception("trust_damaged")

/** Where the list is on the disk: a database private to the app, with its journal. */
internal class TrustFile(private val file: File) {
    private val directory: File = checkNotNull(file.absoluteFile.parentFile)

    /** Whether there is a file. What SQLite in this journal mode cannot have left beside it is damage. */
    fun present(): Boolean {
        val stat = stat(file) ?: return false
        checkDirectory()
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != Process.myUid() || stat.st_size > MAX_BYTES) throw TrustDamaged()
        if (stat(beside("-wal")) != null || stat(beside("-shm")) != null) throw TrustDamaged()
        return true
    }

    /** Makes room for a new one: the directory, and nothing left loose beside a database that is not there. */
    fun prepare() {
        if (!directory.mkdir() && !directory.isDirectory) throw IOException("trust_directory_not_made")
        checkDirectory()
        Os.chmod(directory.path, DIRECTORY_MODE)
        for (loose in listOf("-wal", "-shm", "-journal").map(::beside)) {
            if (stat(loose) != null && !loose.delete()) throw IOException("trust_sidecar_not_removed")
        }
    }

    /** Always for writing, even to read: only so can SQLite undo a write that was cut. */
    fun connect(create: Boolean): SQLiteDatabase {
        var flags = SQLiteDatabase.OPEN_READWRITE
        if (create) flags = flags or SQLiteDatabase.CREATE_IF_NECESSARY
        val parameters = SQLiteDatabase.OpenParams.Builder()
            .setOpenFlags(flags)
            .setJournalMode("DELETE")
            .setSynchronousMode("FULL")
            // The one of Android deletes the file.
            .setErrorHandler(DatabaseErrorHandler {})
            .build()
        return SQLiteDatabase.openDatabase(file, parameters)
    }

    fun restrict() = Os.chmod(file.path, FILE_MODE)

    /** Nobody else can read or write it, and it is a database without a write-ahead log. */
    fun check() {
        val mode = (stat(file) ?: throw IOException("trust_file_gone")).st_mode
        if (mode and OTHERS != 0 || mode and FILE_MODE != FILE_MODE) throw TrustDamaged()
        val header = ByteArray(HEADER_BYTES)
        FileInputStream(file).use { input ->
            var read = 0
            while (read < header.size) {
                val count = input.read(header, read, header.size - read)
                if (count < 0) throw TrustDamaged()
                read += count
            }
        }
        if (!header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC) || header[18] != 1.toByte() || header[19] != 1.toByte()) {
            throw TrustDamaged()
        }
    }

    private fun checkDirectory() {
        val stat = stat(directory) ?: throw IOException("trust_directory_gone")
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != Process.myUid()) throw TrustDamaged()
    }

    private fun beside(suffix: String) = File(file.path + suffix)

    /** Null only if there is nothing: any other failure is thrown. */
    private fun stat(of: File): StructStat? = try {
        Os.lstat(of.path)
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        null
    }

    private companion object {
        const val MAX_BYTES = 4L * 1024 * 1024
        const val HEADER_BYTES = 100
        const val DIRECTORY_MODE = 0x1c0 // 0700
        const val FILE_MODE = 0x180 // 0600
        const val OTHERS = 0x3f
        val MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    }
}
