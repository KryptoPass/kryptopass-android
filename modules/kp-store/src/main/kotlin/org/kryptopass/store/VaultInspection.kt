package org.kryptopass.store

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import java.io.File
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/**
 * Says what there is in the folder of the vault. The first rule that holds decides; where it says [VaultFile.Absent]
 * somebody may write over it, so it has to be sure that there is nothing to rescue.
 */
internal class VaultInspection(private val directory: File) {
    private val database = VaultFolder.database(directory)
    private val journal = VaultFolder.journal(database)
    private val logs = VaultFolder.logs(database)

    fun look(): VaultFile = try {
        judge()
    } catch (_: SQLiteDatabaseCorruptException) {
        VaultFile.Damaged
    } catch (failure: SyncException) {
        if (failure.code == SyncError.INVALID_STORE) VaultFile.Damaged else VaultFile.Unreadable
    } catch (_: Exception) {
        VaultFile.Unreadable
    }

    private fun judge(): VaultFile {
        val folder = VaultFolder.status(directory) ?: return VaultFile.Absent
        if (!VaultFolder.isOurFolder(folder)) return VaultFile.Damaged
        val names = checkNotNull(directory.list()) { "vault_folder_unreadable" }
        if (names.all { it in VaultFolder.LEFTOVERS }) return VaultFile.Absent
        if (!VaultFolder.isPrivateFolder(folder)) return VaultFile.Damaged
        for (file in listOf(database, journal) + logs) {
            val found = VaultFolder.status(file) ?: continue
            if (VaultFolder.cannotBeRead(found)) return VaultFile.Unreadable
            val maximum = if (file == journal) VaultFolder.MAX_JOURNAL_FILE_BYTES else VaultFolder.MAX_DATABASE_FILE_BYTES
            if (!VaultFolder.isOurPrivateFile(found) || found.st_size > maximum) return VaultFile.Damaged
        }
        // This app never writes them, and opening would apply them.
        if (logs.any(VaultFolder::isOnDisk)) return VaultFile.Damaged
        if (!VaultFolder.isOnDisk(database)) return VaultFile.Damaged
        recoverCutWrite()
        return judgeDatabase()
    }

    /** The app died while it saved: SQLite undoes the half change when it opens. Only a file with our mark gets that. */
    private fun recoverCutWrite() {
        if (!VaultFolder.isOnDisk(journal) || VaultLayout.userVersion(database) == null) return
        open(SQLiteDatabase.OPEN_READWRITE).use { VaultLayout.tables(it) }
    }

    private fun judgeDatabase(): VaultFile {
        val size = (VaultFolder.status(database) ?: return VaultFile.Damaged).st_size
        val cut = VaultFolder.isOnDisk(journal)
        if (size == 0L) return if (cut) VaultFile.Damaged else VaultFile.Absent
        val version = VaultLayout.userVersion(database) ?: return VaultFile.Damaged
        return open(if (cut) SQLiteDatabase.OPEN_READWRITE else SQLiteDatabase.OPEN_READONLY).use { opened ->
            val tables = VaultLayout.tables(opened)
            val ours = tables.count { it in VaultLayout.TABLES }
            when {
                // One page with no tables: what a creation that was cut left.
                tables.isEmpty() && size == VaultLayout.PAGE_SIZE && !cut && version in UNFINISHED -> VaultFile.Absent
                tables.isEmpty() && version in UNFINISHED -> VaultFile.Damaged
                size % VaultLayout.PAGE_SIZE != 0L -> VaultFile.Damaged
                version != VaultLayout.VERSION -> VaultFile.OtherVersion
                ours == VaultLayout.TABLES.size -> VaultLayout.contents(opened)
                ours > 0 -> VaultFile.OtherVersion
                else -> VaultFile.Damaged
            }
        }
    }

    private fun open(flags: Int): SQLiteDatabase = VaultConnection.open(database, flags)

    private companion object { val UNFINISHED = 0..VaultLayout.VERSION }
}
