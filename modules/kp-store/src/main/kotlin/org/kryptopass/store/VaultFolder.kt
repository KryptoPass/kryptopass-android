package org.kryptopass.store

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** The names, sizes and permissions of the folder of the vault and of its files, and how they get to the disk. */
internal object VaultFolder {
    private const val NAME = "kryptopass-vault-v1"
    private const val DATABASE_NAME = "vault.db"
    /** What a creation that was cut leaves: it never held data. */
    const val NEW_NAME = "vault.new"
    val LEFTOVERS = setOf(NEW_NAME, "$NEW_NAME-journal")

    const val MAX_DATABASE_PAGES = 65_536L
    const val MAX_DATABASE_FILE_BYTES = VaultLayout.PAGE_SIZE * MAX_DATABASE_PAGES
    /** The journal keeps each page with something more: one of a cut change of an almost full vault is bigger than it. */
    const val MAX_JOURNAL_FILE_BYTES = MAX_DATABASE_FILE_BYTES * 2

    private const val PRIVATE_FILE = 0x180 // 0600
    private const val PRIVATE_DIRECTORY = 0x1c0 // 0700
    private const val OWNER_READ = 0x100 // 0400
    private const val OTHERS = 0x3f // 0077

    fun directory(noBackup: File) = File(canonicalRoot(noBackup), NAME)

    fun database(directory: File) = File(directory, DATABASE_NAME)

    fun journal(database: File) = File(database.path + "-journal")

    /** This app never writes them. */
    fun logs(database: File) = listOf(File(database.path + "-wal"), File(database.path + "-shm"))

    private fun canonicalRoot(noBackup: File): File {
        val frameworkRoot = noBackup.absoluteFile
        // Keep the framework's existence check, but tolerate system aliases in its spelling.
        if (!frameworkRoot.isDirectory) throw SyncException(SyncError.STORAGE)
        val normalizedRoot = frameworkRoot.canonicalFile
        for (root in listOf(frameworkRoot, normalizedRoot)) {
            if (!isOurFolder(Os.lstat(root.path))) throw SyncException(SyncError.INVALID_STORE)
        }
        return normalizedRoot
    }

    /** Null if there is nothing there. @throws ErrnoException if it cannot be known. */
    fun status(file: File): StructStat? = try {
        Os.lstat(file.path)
    } catch (failure: ErrnoException) {
        if (failure.errno != OsConstants.ENOENT) throw failure
        null
    }

    /**
     * Not `File.exists`: that one also says no when the disk does not answer, and here «not there» means something.
     *
     * @throws ErrnoException if it cannot be known.
     */
    fun isOnDisk(file: File): Boolean = status(file) != null

    fun isOurFolder(status: StructStat) = isOurs(status, OsConstants.S_IFDIR)

    /** Nobody else can touch it, and we can. */
    fun isPrivateFolder(status: StructStat) = isPrivate(status, PRIVATE_DIRECTORY)

    fun isOurPrivateFile(status: StructStat) = isOurs(status, OsConstants.S_IFREG) && isPrivate(status, PRIVATE_FILE)

    /** Not being allowed to read says nothing of what is inside. */
    fun cannotBeRead(status: StructStat) = status.st_mode and OTHERS == 0 && status.st_mode and OWNER_READ == 0

    private fun isOurs(status: StructStat, type: Int) = status.st_mode and OsConstants.S_IFMT == type && status.st_uid == android.os.Process.myUid()

    private fun isPrivate(status: StructStat, owner: Int) = status.st_mode and OTHERS == 0 && status.st_mode and owner == owner

    /** Leaves the folder private, also if it was there from an earlier try. */
    fun makePrivateDirectory(directory: File) {
        if (!directory.exists() && !directory.mkdir()) throw SyncException(SyncError.STORAGE)
        Os.chmod(directory.path, PRIVATE_DIRECTORY)
    }

    /** @param file must not exist. */
    fun makePrivateFile(file: File) {
        val flags = OsConstants.O_RDWR or OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW
        Os.close(Os.open(file.path, flags, PRIVATE_FILE))
    }

    /** Restricts the files that SQLite made, after checking their type and owner. */
    fun restrictFiles(database: File) {
        for (file in listOf(database, journal(database)) + logs(database)) {
            val status = status(file) ?: continue
            if (!isOurs(status, OsConstants.S_IFREG)) throw SyncException(SyncError.INVALID_STORE)
            Os.chmod(file.path, PRIVATE_FILE)
        }
    }

    /** Makes sure that a file, or what a folder lists, is on the disk. */
    fun syncToDisk(file: File) {
        val descriptor = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }
}
