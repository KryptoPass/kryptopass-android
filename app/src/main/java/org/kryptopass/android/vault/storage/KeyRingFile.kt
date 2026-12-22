package org.kryptopass.android.vault.storage

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.security.failure
import java.io.File
import java.io.FileOutputStream

/** The one sealed record of an [OpenPgpKeyRing], and what is needed to change it safely. */
internal interface KeyRingFile {
    /** The last completely written record, or null when there is none. The caller wipes it. */
    fun read(): SecurityResult<ByteArray?>

    /** Exclusive while held: taken to create the record and to remove it, along with its key. */
    fun reserve(): SecurityResult<KeyRingReservation>

    /** Atomically writes the first record; never overwrites one. Needs a reservation. */
    fun create(record: ByteArray): SecurityResult<Unit>

    /** Atomically replaces the record; never creates a missing one. */
    fun replace(record: ByteArray): SecurityResult<Unit>

    /** Removes the record; a missing one is success. */
    fun delete(): SecurityResult<Unit>

    /**
     * Set before a step that can leave a Keystore alias without a record (a first write, a
     * removal). Only while set is such an alias expected, and safe to delete.
     */
    fun markUnsealedAlias(): SecurityResult<Unit>

    fun unsealedAliasMarked(): Boolean

    fun clearUnsealedAliasMark()
}

internal interface KeyRingReservation : AutoCloseable {
    override fun close()
}

/**
 * [KeyRingFile] on a private directory outside Android backup. The record holds public metadata
 * plus an AEAD-protected payload. A write goes to a temporary file that is renamed over the record,
 * so an interrupted one leaves the previous record, or none.
 */
internal class AndroidAtomicKeyRingFile(context: Context, directoryName: String) : KeyRingFile {
    init {
        require(directoryName.matches(Regex("[a-z0-9-]{1,80}")))
    }

    private val directory = File(context.applicationContext.noBackupFilesDir, directoryName)
    private val base = File(directory, RECORD_NAME)
    private val lockFile = File(directory, LOCK_NAME)
    private val reservationFile = File(directory, RESERVATION_NAME)
    private val markerFile = File(directory, MARKER_NAME)

    override fun read(): SecurityResult<ByteArray?> = guarded {
        withRecordLock { readLocked() }
    }

    override fun reserve(): SecurityResult<KeyRingReservation> = guarded {
        ensureDirectory()
        val path = reservationFile.path
        synchronized(PROCESS_LOCK) {
            if (!PROCESS_RESERVATIONS.add(path)) {
                return@synchronized failure(SecurityError.INVALID_OPERATION)
            }
            var stream: FileOutputStream? = null
            var held: java.nio.channels.FileLock? = null
            try {
                val descriptor = openNoFollowCloexec(path, OsConstants.O_CREAT or OsConstants.O_RDWR, FILE_MODE)
                stream = FileOutputStream(descriptor)
                Os.fchmod(descriptor, FILE_MODE)
                verifyOwnedRegularDescriptor(descriptor)
                held = stream.channel.tryLock()
                    ?: return@synchronized releaseReservationFailure(path, held, stream)

                SecurityResult.Success(HeldReservation(path, checkNotNull(held), checkNotNull(stream))).also {
                    held = null
                    stream = null
                }
            } catch (_: Exception) {
                releaseReservationFailure(path, held, stream)
            }
        }
    }

    override fun create(record: ByteArray): SecurityResult<Unit> = write(record, replacing = false)

    override fun replace(record: ByteArray): SecurityResult<Unit> = write(record, replacing = true)

    private fun write(record: ByteArray, replacing: Boolean): SecurityResult<Unit> {
        if (record.isEmpty() || record.size > MAX_RECORD_BYTES) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        return guarded {
            withRecordLock {
                discardInterruptedWrite()
                val exists = checkedRegularFile(base) != null
                if (checkedRegularFile(File(base.path + BACKUP_SUFFIX)) != null) {
                    return@withRecordLock failure(SecurityError.CORRUPT_RECORD)
                }
                if (exists != replacing) {
                    return@withRecordLock failure(
                        if (exists) SecurityError.ALREADY_EXISTS else SecurityError.NOT_FOUND,
                    )
                }
                val atomic = AtomicFile(base)
                var stream: FileOutputStream? = null
                try {
                    stream = atomic.startWrite()
                    stream.write(record)
                    stream.flush()
                    atomic.finishWrite(stream)
                    stream = null
                    Os.chmod(base.path, FILE_MODE)
                    syncDirectory()
                    // AtomicFile does not report a failed rename: check what is really there.
                    when (val written = readLocked()) {
                        is SecurityResult.Failure -> written
                        is SecurityResult.Success -> {
                            val matches = written.value?.contentEquals(record) == true
                            written.value?.fill(0)
                            if (matches) SecurityResult.Success(Unit) else failure(SecurityError.STORAGE_FAILURE)
                        }
                    }
                } catch (_: Exception) {
                    stream?.let { pending ->
                        try {
                            atomic.failWrite(pending)
                        } catch (_: Exception) {
                            // The result intentionally carries no filesystem details.
                        }
                    }
                    failure(SecurityError.STORAGE_FAILURE)
                }
            }
        }
    }

    override fun delete(): SecurityResult<Unit> = guarded {
        withRecordLock {
            // The temporary and backup files go first, so none can outlive the record.
            for (file in listOf(File(base.path + FRESH_SUFFIX), File(base.path + BACKUP_SUFFIX), base)) {
                if (checkedRegularFile(file) != null && !file.delete()) {
                    return@withRecordLock failure(SecurityError.STORAGE_FAILURE)
                }
            }
            syncDirectory()
            SecurityResult.Success(Unit)
        }
    }

    override fun markUnsealedAlias(): SecurityResult<Unit> = guarded {
        withRecordLock {
            if (!markerFile.exists() && !markerFile.createNewFile()) {
                return@withRecordLock failure(SecurityError.STORAGE_FAILURE)
            }
            Os.chmod(markerFile.path, FILE_MODE)
            syncDirectory()
            SecurityResult.Success(Unit)
        }
    }

    override fun unsealedAliasMarked(): Boolean = try {
        markerFile.exists()
    } catch (_: Exception) {
        false
    }

    override fun clearUnsealedAliasMark() {
        try {
            markerFile.delete()
        } catch (_: Exception) {
            // A stale mark is cleared by the next read that finds the record.
        }
    }

    /** Call with the record lock held. */
    private fun readLocked(): SecurityResult<ByteArray?> {
        discardInterruptedWrite()
        // Writes never leave a backup file, so one is not an older valid record of ours.
        if (checkedRegularFile(File(base.path + BACKUP_SUFFIX)) != null) {
            return failure(SecurityError.CORRUPT_RECORD)
        }
        val baseStat = checkedRegularFile(base) ?: return SecurityResult.Success(null)
        if (baseStat.st_size !in 1..MAX_RECORD_BYTES.toLong()) {
            return failure(SecurityError.CORRUPT_RECORD)
        }
        AtomicFile(base).openRead().use {
            val bytes = ByteArray(baseStat.st_size.toInt())
            var offset = 0
            try {
                while (offset < bytes.size) {
                    val count = it.read(bytes, offset, bytes.size - offset)
                    if (count <= 0) {
                        bytes.fill(0)
                        return failure(SecurityError.CORRUPT_RECORD)
                    }
                    offset += count
                }
                if (it.read() != -1) {
                    bytes.fill(0)
                    return failure(SecurityError.CORRUPT_RECORD)
                }
                return SecurityResult.Success(bytes)
            } catch (_: Exception) {
                bytes.fill(0)
                return failure(SecurityError.STORAGE_FAILURE)
            }
        }
    }

    /**
     * A temporary file found under the record lock belongs to a write that never reached its
     * rename: it was not committed, and the record beside it, if any, is still the valid one.
     */
    private fun discardInterruptedWrite() {
        val fresh = File(base.path + FRESH_SUFFIX)
        try {
            Os.lstat(fresh.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return
            throw error
        }
        check(fresh.delete())
    }

    private fun syncDirectory() {
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    private fun ensureDirectory() {
        val parent = directory.parentFile ?: throw IllegalStateException()
        val parentStat = Os.lstat(parent.path)
        if (parentStat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
            parentStat.st_uid != android.os.Process.myUid()
        ) {
            throw IllegalStateException()
        }
        if (!directory.exists() && !directory.mkdir() && !directory.isDirectory) {
            throw IllegalStateException()
        }
        val stat = Os.lstat(directory.path)
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR ||
            stat.st_uid != android.os.Process.myUid()
        ) {
            throw IllegalStateException()
        }
        Os.chmod(directory.path, DIRECTORY_MODE)
    }

    /** Returns null only for ENOENT. Symlinks, non-regular files and loose permissions fail closed. */
    private fun checkedRegularFile(file: File): android.system.StructStat? {
        val stat = try {
            Os.lstat(file.path)
        } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return null
            throw error
        }
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
            stat.st_uid != android.os.Process.myUid() ||
            stat.st_mode and PERMISSION_MASK and GROUP_OR_OTHER_PERMISSIONS != 0 ||
            stat.st_mode and PERMISSION_MASK and OWNER_RW_PERMISSIONS != OWNER_RW_PERMISSIONS ||
            stat.st_size < 0 || stat.st_size > MAX_RECORD_BYTES
        ) {
            throw IllegalStateException()
        }
        return stat
    }

    private fun <T> withRecordLock(block: () -> SecurityResult<T>): SecurityResult<T> =
        synchronized(PROCESS_LOCK) {
            ensureDirectory()
            val descriptor = openNoFollowCloexec(
                lockFile.path,
                OsConstants.O_CREAT or OsConstants.O_RDWR,
                FILE_MODE,
            )
            val stream = FileOutputStream(descriptor)
            try {
                Os.fchmod(descriptor, FILE_MODE)
                verifyOwnedRegularDescriptor(descriptor)
                val lock = stream.channel.lock()
                try {
                    block()
                } finally {
                    lock.release()
                }
            } finally {
                stream.close()
            }
        }

    private fun verifyOwnedRegularDescriptor(descriptor: java.io.FileDescriptor) {
        val stat = Os.fstat(descriptor)
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
            stat.st_uid != android.os.Process.myUid()
        ) {
            throw IllegalStateException()
        }
    }

    private fun openNoFollowCloexec(path: String, flags: Int, mode: Int): java.io.FileDescriptor =
        Os.open(path, flags or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, mode)

    private fun releaseReservationFailure(
        path: String,
        lock: java.nio.channels.FileLock?,
        stream: FileOutputStream?,
    ): SecurityResult<KeyRingReservation> {
        try {
            lock?.release()
        } catch (_: Exception) {
            // Closing the stream also releases the advisory lock.
        }
        try {
            stream?.close()
        } catch (_: Exception) {
            // Do not include filesystem errors in the result.
        }
        PROCESS_RESERVATIONS.remove(path)
        return failure(SecurityError.INVALID_OPERATION)
    }

    private inline fun <T> guarded(block: () -> SecurityResult<T>): SecurityResult<T> = try {
        block()
    } catch (_: Exception) {
        failure(SecurityError.STORAGE_FAILURE)
    }

    private class HeldReservation(
        private val path: String,
        private val lock: java.nio.channels.FileLock,
        private val stream: FileOutputStream,
    ) : KeyRingReservation {
        private var closed = false

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            try {
                lock.release()
            } catch (_: Exception) {
                // Closing the stream below releases the lock if needed.
            }
            try {
                stream.close()
            } catch (_: Exception) {
                // Cleanup errors stay out of user-visible results.
            }
            synchronized(PROCESS_LOCK) {
                PROCESS_RESERVATIONS.remove(path)
            }
        }
    }

    private companion object {
        const val RECORD_NAME = "identity.bin"
        const val LOCK_NAME = "identity.lock"
        const val RESERVATION_NAME = "identity.reserved.lock"
        const val MARKER_NAME = "identity.unsealed-alias"
        const val BACKUP_SUFFIX = ".bak"
        const val FRESH_SUFFIX = ".new"
        const val MAX_RECORD_BYTES = 2 * 1024 * 1024 + 128
        const val DIRECTORY_MODE = 0x1c0 // 0700
        const val FILE_MODE = 0x180 // 0600
        const val PERMISSION_MASK = 0x1ff
        const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        const val OWNER_RW_PERMISSIONS = 0x180
        val PROCESS_LOCK = Any()
        val PROCESS_RESERVATIONS = HashSet<String>()
    }
}
