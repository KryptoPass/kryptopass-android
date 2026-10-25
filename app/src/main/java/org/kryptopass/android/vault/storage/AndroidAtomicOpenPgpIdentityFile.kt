package org.kryptopass.android.vault.storage

import android.content.Context
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.android.security.failure
import java.io.File
import java.io.FileOutputStream

/**
 * Bounded persistence for the single sealed OpenPGP identity: created once, then only replaced
 * by a new version of the same identity (see docs/key-transfer-v3.md). The file contains
 * public metadata plus an AEAD-protected secret-key block and lives outside Android backup.
 */
internal class AndroidAtomicOpenPgpIdentityFile(
    context: Context,
    directoryName: String = DIRECTORY_NAME,
) {
    init {
        require(directoryName.matches(Regex("[a-z0-9-]{1,80}")))
    }

    private val directory = File(context.applicationContext.noBackupFilesDir, directoryName)
    private val base = File(directory, RECORD_NAME)
    private val lockFile = File(directory, LOCK_NAME)
    private val reservationFile = File(directory, RESERVATION_NAME)

    fun read(): SecurityResult<ByteArray?> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        return guarded {
            withRecordLock {
                ensureDirectory()
                val baseStat = checkedRegularFile(base)
                val backupStat = checkedRegularFile(File(base.path + BACKUP_SUFFIX))
                val freshStat = checkedRegularFile(File(base.path + FRESH_SUFFIX))

                // This store is create-only, so AtomicFile recovery artifacts cannot represent an
                // older valid value. Treat them as an interrupted or ambiguous write.
                if (backupStat != null || freshStat != null) {
                    return@withRecordLock failure(SecurityError.CORRUPT_RECORD)
                }
                if (baseStat == null) {
                    return@withRecordLock SecurityResult.Success(null)
                }
                if (baseStat.st_size !in 1..MAX_RECORD_BYTES.toLong()) {
                    return@withRecordLock failure(SecurityError.CORRUPT_RECORD)
                }

                val input = AtomicFile(base).openRead()
                input.use {
                    val bytes = ByteArray(baseStat.st_size.toInt())
                    var offset = 0
                    try {
                        while (offset < bytes.size) {
                            val count = it.read(bytes, offset, bytes.size - offset)
                            if (count <= 0) {
                                bytes.fill(0)
                                return@withRecordLock failure(SecurityError.CORRUPT_RECORD)
                            }
                            offset += count
                        }
                        if (it.read() != -1) {
                            bytes.fill(0)
                            return@withRecordLock failure(SecurityError.CORRUPT_RECORD)
                        }
                        SecurityResult.Success(bytes)
                    } catch (_: Exception) {
                        bytes.fill(0)
                        failure(SecurityError.STORAGE_FAILURE)
                    }
                }
            }
        }
    }

    /** Holds a cross-process create reservation from preflight through biometric completion. */
    fun reserveCreate(): SecurityResult<OpenPgpIdentityCreationReservation> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        return guarded {
            ensureDirectory()
            val path = reservationFile.path
            synchronized(PROCESS_LOCK) {
                if (!PROCESS_RESERVATIONS.add(path)) {
                    return@synchronized failure(SecurityError.INVALID_OPERATION)
                }
                var stream: FileOutputStream? = null
                var held: java.nio.channels.FileLock? = null
                try {
                    val descriptor = openNoFollowCloexec(
                        path,
                        OsConstants.O_CREAT or OsConstants.O_RDWR,
                        FILE_MODE,
                    )
                    stream = FileOutputStream(descriptor)
                    Os.fchmod(descriptor, FILE_MODE)
                    verifyOwnedRegularDescriptor(descriptor)
                    held = stream.channel.tryLock()
                        ?: return@synchronized releaseReservationFailure(path, held, stream)

                    SecurityResult.Success(
                        HeldOpenPgpIdentityReservation(path, checkNotNull(held), checkNotNull(stream)),
                    ).also {
                        held = null
                        stream = null
                    }
                } catch (_: Exception) {
                    releaseReservationFailure(path, held, stream)
                }
            }
        }
    }

    /** Must be called while the returned create reservation is held. Never overwrites a record. */
    fun createAtomically(record: ByteArray): SecurityResult<Unit> {
        if (record.isEmpty() || record.size > MAX_RECORD_BYTES) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        return guarded {
            withRecordLock {
                ensureDirectory()
                if (checkedRegularFile(base) != null ||
                    checkedRegularFile(File(base.path + BACKUP_SUFFIX)) != null ||
                    checkedRegularFile(File(base.path + FRESH_SUFFIX)) != null
                ) {
                    return@withRecordLock failure(SecurityError.ALREADY_EXISTS)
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
                    val stat = checkedRegularFile(base)
                    if (stat == null || stat.st_size != record.size.toLong()) {
                        failure(SecurityError.STORAGE_FAILURE)
                    } else {
                        SecurityResult.Success(Unit)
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

    /**
     * Replaces the existing record with a new version of the same identity. The caller has
     * already checked that the fingerprint is unchanged. Never creates a missing record.
     */
    fun replaceAtomically(record: ByteArray): SecurityResult<Unit> {
        if (record.isEmpty() || record.size > MAX_RECORD_BYTES) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        return guarded {
            withRecordLock {
                ensureDirectory()
                if (checkedRegularFile(base) == null) return@withRecordLock failure(SecurityError.NOT_FOUND)
                if (checkedRegularFile(File(base.path + BACKUP_SUFFIX)) != null ||
                    checkedRegularFile(File(base.path + FRESH_SUFFIX)) != null
                ) {
                    return@withRecordLock failure(SecurityError.CORRUPT_RECORD)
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
                    val stat = checkedRegularFile(base)
                    if (stat == null || stat.st_size != record.size.toLong()) {
                        failure(SecurityError.STORAGE_FAILURE)
                    } else {
                        SecurityResult.Success(Unit)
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

    /**
     * Removes the record and its recovery artifacts. Used only by the explicit "remove from this
     * phone" action; a missing record is success. The directory and lock files stay.
     */
    fun deleteRecord(): SecurityResult<Unit> {
        if (!supportsSecureStorage()) return failure(SecurityError.BACKEND_UNAVAILABLE)
        return guarded {
            withRecordLock {
                ensureDirectory()
                for (file in listOf(File(base.path + FRESH_SUFFIX), File(base.path + BACKUP_SUFFIX), base)) {
                    if (checkedRegularFile(file) != null) file.delete()
                }
                SecurityResult.Success(Unit)
            }
        }
    }

    /** A marker written before a removal starts, so a crash midway can be finished safely. */
    fun markRemoval(): SecurityResult<Unit> = guarded {
        withRecordLock {
            val marker = File(directory, REMOVAL_MARKER_NAME)
            if (!marker.exists() && !marker.createNewFile()) return@withRecordLock failure(SecurityError.STORAGE_FAILURE)
            Os.chmod(marker.path, FILE_MODE)
            SecurityResult.Success(Unit)
        }
    }

    fun removalMarked(): Boolean = try {
        File(directory, REMOVAL_MARKER_NAME).exists()
    } catch (_: Exception) {
        false
    }

    fun clearRemovalMark() {
        try {
            File(directory, REMOVAL_MARKER_NAME).delete()
        } catch (_: Exception) {
            // A stale marker only allows cleaning an alias that has no record.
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

    private fun openNoFollowCloexec(path: String, flags: Int, mode: Int): java.io.FileDescriptor {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            throw SecureStorageUnavailableException()
        }
        return Os.open(path, flags or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, mode)
    }

    private fun releaseReservationFailure(
        path: String,
        lock: java.nio.channels.FileLock?,
        stream: FileOutputStream?,
    ): SecurityResult<OpenPgpIdentityCreationReservation> {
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
    } catch (_: SecureStorageUnavailableException) {
        failure(SecurityError.BACKEND_UNAVAILABLE)
    } catch (_: Exception) {
        failure(SecurityError.STORAGE_FAILURE)
    }

    private fun supportsSecureStorage(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1

    private class SecureStorageUnavailableException : Exception()

    private class HeldOpenPgpIdentityReservation(
        private val path: String,
        private val lock: java.nio.channels.FileLock,
        private val stream: FileOutputStream,
    ) : OpenPgpIdentityCreationReservation {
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
        const val DIRECTORY_NAME = "kryptopass-openpgp-v1"
        const val RECORD_NAME = "identity.bin"
        const val LOCK_NAME = "identity.lock"
        const val RESERVATION_NAME = "identity.create.lock"
        const val REMOVAL_MARKER_NAME = "identity.removing"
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

internal interface OpenPgpIdentityCreationReservation : AutoCloseable {
    override fun close()
}
