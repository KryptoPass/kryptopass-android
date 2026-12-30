package org.kryptopass.store

import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.kryptopass.sync.Revocation
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/**
 * The place of the vault on disk, and the only one that gives it open. There is one in the whole app: [look], [create],
 * [setAside] and [open] go one at a time.
 *
 * @param noBackup the folder of the app that is never copied elsewhere.
 */
class SqliteVaultPlace(private val noBackup: File, private val io: CoroutineDispatcher) : VaultPlace {
    private val turn = ReentrantLock()
    private var given: AndroidVaultStore? = null
    private val copy: RevocationCopy = FileRevocationCopy(File(noBackup, REVOCATIONS_NAME))
    /** The copy has had all that the vault had, once in this process. */
    private var copied = false

    override suspend fun look(): VaultFile = withContext(io) {
        // The app looks when it starts, so the first copy is made without waiting for anybody to open the vault.
        turn.withLock { found().also { if (it is VaultFile.Present) copyOnce() } }
    }

    override suspend fun create(afterAnother: Boolean): NewVaultResult = withContext(io) {
        turn.withLock {
            if (found() != VaultFile.Absent) return@withLock NewVaultResult.Failed
            try {
                val revocations = when (val known = copy.look()) {
                    is Copied.Whole -> known.revocations
                    Copied.Absent -> if (afterAnother) return@withLock NewVaultResult.WouldForget else null
                    Copied.Damaged -> return@withLock NewVaultResult.WouldForget
                }
                if (build(directory(), revocations)) NewVaultResult.Done else NewVaultResult.Failed
            } catch (failure: Exception) {
                Log.w(TAG, "Vault not created reason=${failure.javaClass.simpleName}")
                NewVaultResult.Failed
            }
        }
    }

    override suspend fun setAside(): NewVaultResult = withContext(io) {
        turn.withLock {
            if (given?.isClosed == false) return@withLock NewVaultResult.Failed
            val found = found()
            if (found == VaultFile.Absent || found == VaultFile.Unreadable) return@withLock NewVaultResult.Failed
            try {
                val kept = keepBeforeLeaving(found)
                if (kept != NewVaultResult.Done) return@withLock kept
                val directory = directory()
                val aside = generateSequence(1) { it + 1 }.map { File("${directory.path}.aside-$it") }.first { !VaultFolder.isOnDisk(it) }
                // One step: the journal goes with its vault, and it also serves when what is damaged is the folder.
                Os.rename(directory.path, aside.path)
                given = null
                VaultFolder.syncToDisk(checkNotNull(directory.parentFile))
                NewVaultResult.Done
            } catch (failure: Exception) {
                Log.w(TAG, "Vault not set aside reason=${failure.javaClass.simpleName}")
                NewVaultResult.Failed
            }
        }
    }

    /**
     * Whom the permission was taken back goes to the copy before the vault goes, also if it went before in this process:
     * it may be that nobody opened it.
     */
    private fun keepBeforeLeaving(found: VaultFile): NewVaultResult {
        val database = VaultFolder.database(directory())
        if (found is VaultFile.Present) {
            // Opened as to be used, which undoes a cut write.
            VaultConnection.openWritable(database).use { copy.keep(StatementTables(Rows(it)).revocations()) }
            return NewVaultResult.Done
        }
        val read = try {
            // Only a file with our mark, and without changing it.
            if (VaultLayout.userVersion(database) == null) null
            else VaultConnection.open(database, SQLiteDatabase.OPEN_READONLY).use { StatementTables(Rows(it)).revocations() }
        } catch (failure: Exception) {
            Log.w(TAG, "Revocations of the vault not read reason=${failure.javaClass.simpleName}")
            null
        }
        if (read != null) {
            copy.keep(read)
            return NewVaultResult.Done
        }
        return if (copy.look() is Copied.Whole) NewVaultResult.Done else NewVaultResult.WouldForget
    }

    /** The table is not encrypted, so it needs no key. If it fails it is tried again at the next look: nothing else changes. */
    private fun copyOnce() {
        if (copied) return
        try {
            val open = given?.takeUnless { it.isClosed }
            if (open != null) {
                open.keepRevocations()
            } else {
                val database = VaultFolder.database(directory())
                copy.keep(VaultConnection.open(database, SQLiteDatabase.OPEN_READONLY).use { StatementTables(Rows(it)).revocations() })
            }
            copied = true
        } catch (failure: Exception) {
            Log.w(TAG, "Revocations not copied reason=${failure.javaClass.simpleName}")
        }
    }

    /**
     * Never creates. It blocks and refuses the main thread.
     *
     * @throws SyncException [SyncError.STORAGE] if it cannot be read now or the one that it gave is still open;
     * [SyncError.INVALID_STORE] if there is no vault that can be opened.
     */
    fun open(): AndroidVaultStore {
        // Before the disk is looked at.
        if (Looper.myLooper() == Looper.getMainLooper()) throw SyncException(SyncError.STORAGE)
        return turn.withLock {
            if (given?.isClosed == false) throw SyncException(SyncError.STORAGE)
            // It also undoes a cut write, before the checks of opening.
            when (found()) {
                is VaultFile.Present -> VaultConnection.guarded {
                    AndroidVaultStore(VaultConnection.openWritable(VaultFolder.database(directory())), copy)
                }.also {
                    given = it
                    // Without it the vault opens anyway: nobody is left out of the passwords because a copy could not be made.
                    copyOnce()
                }
                // That it cannot be read now does not say that it is wrong.
                VaultFile.Unreadable -> throw SyncException(SyncError.STORAGE)
                else -> throw SyncException(SyncError.INVALID_STORE)
            }
        }
    }

    private fun found(): VaultFile {
        // Whoever has it open may be writing: the journal that it has then is not a damage.
        given?.takeUnless { it.isClosed }?.let { open ->
            try {
                return open.contents()
            } catch (failure: SyncException) {
                // Closed in between: the file says it then.
                if (!open.isClosed) return if (failure.code == SyncError.INVALID_STORE) VaultFile.Damaged else VaultFile.Unreadable
            }
        }
        return try {
            VaultInspection(directory()).look()
        } catch (_: Exception) {
            VaultFile.Unreadable
        }
    }

    private fun directory() = VaultFolder.directory(noBackup)

    /** Built aside and renamed, so that there is a whole vault or none. */
    private fun build(directory: File, revocations: List<Revocation>?): Boolean {
        VaultFolder.makePrivateDirectory(directory)
        val new = File(directory, VaultFolder.NEW_NAME)
        VaultFolder.LEFTOVERS.forEach { File(directory, it).delete() }
        createEmpty(new, revocations.orEmpty())
        VaultFolder.syncToDisk(new)
        // An old journal of the vault would be applied to the new one.
        val database = VaultFolder.database(directory)
        val journals = (listOf(VaultFolder.journal(database)) + VaultFolder.logs(database)).any { it.exists() }
        if (journals || VaultInspection(directory).look() != VaultFile.Absent) return false
        // The first vault of the phone leaves an empty copy before it: from then on, none means lost.
        if (revocations == null) copy.keep(emptyList())
        Os.rename(new.path, database.path)
        VaultFolder.syncToDisk(directory)
        // The folder itself may be new, also from an earlier try: without this a power cut can take it whole.
        VaultFolder.syncToDisk(checkNotNull(directory.parentFile))
        return true
    }

    /** Makes a vault with no objects in [file], which must not exist, and closes it. */
    private fun createEmpty(file: File, revocations: List<Revocation>) {
        VaultFolder.makePrivateFile(file)
        VaultConnection.open(file, SQLiteDatabase.OPEN_READWRITE).use { database ->
            database.execSQL("PRAGMA page_size=${VaultLayout.PAGE_SIZE}")
            VaultConnection.configure(database)
            VaultLayout.initialize(database)
            database.beginTransaction()
            try {
                val statements = StatementTables(Rows(database))
                revocations.forEach(statements::insertRevocation)
                database.setTransactionSuccessful()
            } finally {
                database.endTransaction()
            }
        }
        VaultFolder.restrictFiles(file)
        // What was written has to be what the next look will take for a vault.
        if (VaultLayout.userVersion(file) != VaultLayout.VERSION) throw SyncException(SyncError.INVALID_STORE)
    }

    private companion object {
        const val TAG = "KryptoPassStore"
        const val REVOCATIONS_NAME = "kryptopass-revocations-v1"
    }
}
