package org.kryptopass.store

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import org.kryptopass.core.VaultException
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** How SQLite is opened and set up, and what its failures are for the rest. It does not check what the file is. */
internal object VaultConnection {
    // Throwing prevents Android's default corruption handler from deleting the file.
    private val preserve = DatabaseErrorHandler { throw SyncException(SyncError.INVALID_STORE) }

    /** It never creates the file. */
    fun open(file: File, flags: Int): SQLiteDatabase {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw SyncException(SyncError.STORAGE)
        return openStrict(file, flags)
    }

    /** Open to be used, which also undoes a cut write. */
    fun openWritable(file: File): SQLiteDatabase {
        val database = open(file, SQLiteDatabase.OPEN_READWRITE)
        try {
            configure(database)
            return database
        } catch (failure: Exception) {
            database.close()
            throw failure
        }
    }

    fun configure(database: SQLiteDatabase) {
        database.setForeignKeyConstraintsEnabled(true)
        val journalMode = database.rawQuery("PRAGMA journal_mode=DELETE", null).use { cursor ->
            if (!cursor.moveToFirst()) throw SyncException(SyncError.STORAGE)
            cursor.getString(0)
        }
        if (!journalMode.equals("delete", ignoreCase = true)) throw SyncException(SyncError.STORAGE)
        database.execSQL("PRAGMA synchronous=FULL")
        if (pragma(database, "page_size") != VaultLayout.PAGE_SIZE) throw SyncException(SyncError.INVALID_STORE)
        val pages = VaultFolder.MAX_DATABASE_PAGES
        if (pragma(database, "max_page_count = $pages") > pages) throw SyncException(SyncError.LIMIT_EXCEEDED)
    }

    /** Whatever goes wrong inside comes out as a [SyncException], except what is an answer for the caller. */
    inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (failure: SyncException) {
        throw failure
    } catch (failure: VaultException) {
        // A stale edit is an answer for the caller, not a storage failure.
        throw failure
    } catch (_: SQLiteDatabaseCorruptException) {
        throw SyncException(SyncError.INVALID_STORE)
    } catch (_: Exception) {
        throw SyncException(SyncError.STORAGE)
    }

    private fun pragma(database: SQLiteDatabase, pragma: String): Long = database.rawQuery("PRAGMA $pragma", null).use { cursor ->
        if (!cursor.moveToFirst()) throw SyncException(SyncError.INVALID_STORE)
        cursor.getLong(0)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun openStrict(file: File, flags: Int): SQLiteDatabase = guarded {
        val parameters = SQLiteDatabase.OpenParams.Builder()
            .setOpenFlags(flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            .setErrorHandler(preserve)
            .setLookasideConfig(0, 0)
            .setJournalMode("DELETE")
            .setSynchronousMode("FULL")
            .build()
        SQLiteDatabase.openDatabase(file, parameters)
    }
}
