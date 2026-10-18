package org.kryptopass.android.security

import android.content.Context
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Atomic, create-only persistence under `noBackupFilesDir`. The directory and records are app
 * private, the directory is owner-only, and every stored record is encrypted before it reaches
 * this class. Use [EncryptedProfileStore] rather than calling this implementation directly.
 */
class AndroidAtomicFileProfileRecords(context: Context) : AtomicProfileRecords {
    private val directory = File(context.noBackupFilesDir, DIRECTORY_NAME)

    override fun read(profileId: ProfileId): SecurityResult<ByteArray?> =
        if (!supportsSecureFileOpen()) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        } else guardedStorage {
            withProfileLock(profileId) {
                ensureDirectory()
                val base = baseFile(profileId)
                val backup = File(base.path + ".bak")
                val fresh = File(base.path + ".new")
                val baseStat = checkedRegularFile(base)
                val backupStat = checkedRegularFile(backup)
                val freshStat = checkedRegularFile(fresh)

                if (baseStat == null && backupStat == null) {
                    if (freshStat != null) {
                        return@withProfileLock failure(SecurityError.CORRUPT_RECORD)
                    }
                    return@withProfileLock SecurityResult.Success(null)
                }

                val atomic = AtomicFile(base)
                val input = atomic.openRead()
                input.use {
                    val output = ByteArrayOutput(MAX_RECORD_BYTES)
                    val chunk = ByteArray(1024)
                    try {
                        while (true) {
                            val count = it.read(chunk)
                            if (count < 0) break
                            if (output.size + count > MAX_RECORD_BYTES) {
                                return@withProfileLock failure(SecurityError.CORRUPT_RECORD)
                            }
                            output.write(chunk, 0, count)
                        }
                        SecurityResult.Success(output.toByteArray())
                    } finally {
                        chunk.fill(0)
                        output.wipe()
                    }
                }
            }
        }

    override fun reserveCreate(
        profileId: ProfileId,
    ): SecurityResult<ProfileCreationReservation> =
        if (!supportsSecureFileOpen()) {
            failure(SecurityError.BACKEND_UNAVAILABLE)
        } else guardedStorage {
            ensureDirectory()
            val base = baseFile(profileId)
            val reservationPath = base.path + ".create.lock"
            synchronized(PROCESS_LOCK) {
                if (!PROCESS_RESERVATIONS.add(reservationPath)) {
                    return@synchronized failure(SecurityError.PROFILE_MISMATCH)
                }

                var stream: FileOutputStream? = null
                var lock: java.nio.channels.FileLock? = null
                try {
                    val descriptor = openNoFollowCloexec(
                        reservationPath,
                        OsConstants.O_CREAT or OsConstants.O_RDWR,
                        FILE_MODE,
                    )
                    stream = FileOutputStream(descriptor)
                    Os.fchmod(descriptor, FILE_MODE)
                    val stat = Os.fstat(descriptor)
                    if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                        stat.st_uid != android.os.Process.myUid()
                    ) {
                        throw IllegalStateException()
                    }
                    lock = stream.channel.tryLock()
                        ?: return@synchronized releaseReservationFailure(reservationPath, lock, stream)

                    SecurityResult.Success(
                        HeldProfileCreationReservation(
                            reservationPath,
                            checkNotNull(lock),
                            checkNotNull(stream),
                        ),
                    ).also {
                        lock = null
                        stream = null
                    }
                } catch (_: Exception) {
                    releaseReservationFailure(reservationPath, lock, stream)
                }
            }
        }

    override fun createAtomically(
        profileId: ProfileId,
        record: ByteArray,
    ): SecurityResult<Unit> {
        if (record.isEmpty() || record.size > MAX_RECORD_BYTES) {
            return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
        }
        if (!supportsSecureFileOpen()) {
            return failure(SecurityError.BACKEND_UNAVAILABLE)
        }
        return guardedStorage {
            withProfileLock(profileId) {
                ensureDirectory()
                val base = baseFile(profileId)
                val backup = File(base.path + ".bak")
                val fresh = File(base.path + ".new")
                if (checkedRegularFile(base) != null ||
                    checkedRegularFile(backup) != null ||
                    checkedRegularFile(fresh) != null
                ) {
                    return@withProfileLock failure(SecurityError.ALREADY_EXISTS)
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
                    if (checkedRegularFile(base) == null) {
                        failure(SecurityError.STORAGE_FAILURE)
                    } else {
                        SecurityResult.Success(Unit)
                    }
                } catch (_: Exception) {
                    stream?.let { pending ->
                        try {
                            atomic.failWrite(pending)
                        } catch (_: Exception) {
                            // The typed result below deliberately omits platform exception text.
                        }
                    }
                    failure(SecurityError.STORAGE_FAILURE)
                }
            }
        }
    }

    private fun ensureDirectory() {
        val parent = directory.parentFile ?: throw IllegalStateException()
        if (!parent.isDirectory) throw IllegalStateException()
        if (!directory.exists() && !directory.mkdir() && !directory.isDirectory) {
            throw IllegalStateException()
        }
        val stat = Os.lstat(directory.path)
        if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFDIR || stat.st_uid != android.os.Process.myUid()) {
            throw IllegalStateException()
        }
        Os.chmod(directory.path, DIRECTORY_MODE)
    }

    /** Returns null only for ENOENT; symlinks and non-regular files fail closed. */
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

    private fun baseFile(profileId: ProfileId): File {
        val idBytes = profileId.canonicalBytes()
        val digest = try {
            MessageDigest.getInstance("SHA-256").apply {
                update(FILE_DOMAIN)
            }.digest(idBytes)
        } finally {
            idBytes.fill(0)
        }
        return try {
            File(directory, "profile-${digest.joinToString(separator = "") { "%02x".format(it) }}.bin")
        } finally {
            digest.fill(0)
        }
    }

    private fun <T> withProfileLock(profileId: ProfileId, block: () -> T): T = synchronized(PROCESS_LOCK) {
        ensureDirectory()
        val base = baseFile(profileId)
        val lockFile = File(base.path + ".lock")
        val descriptor = openNoFollowCloexec(
            lockFile.path,
            OsConstants.O_CREAT or OsConstants.O_RDWR,
            FILE_MODE,
        )
        val stream = FileOutputStream(descriptor)
        try {
            Os.fchmod(descriptor, FILE_MODE)
            val stat = Os.fstat(descriptor)
            if (stat.st_mode and OsConstants.S_IFMT != OsConstants.S_IFREG ||
                stat.st_uid != android.os.Process.myUid()
            ) {
                throw IllegalStateException()
            }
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

    private fun releaseReservationFailure(
        path: String,
        lock: java.nio.channels.FileLock?,
        stream: FileOutputStream?,
    ): SecurityResult<ProfileCreationReservation> {
        try {
            lock?.release()
        } catch (_: Exception) {
            // Cleanup remains best effort; the next attempt still checks the OS file lock.
        }
        try {
            stream?.close()
        } catch (_: Exception) {
            // Do not include platform exception text in the result.
        }
        PROCESS_RESERVATIONS.remove(path)
        return failure(SecurityError.PROFILE_MISMATCH)
    }

    private inline fun <T> guardedStorage(block: () -> SecurityResult<T>): SecurityResult<T> = try {
        block()
    } catch (_: SecureFileOpenUnavailableException) {
        failure(SecurityError.BACKEND_UNAVAILABLE)
    } catch (_: Exception) {
        failure(SecurityError.STORAGE_FAILURE)
    }

    private fun supportsSecureFileOpen(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1

    /** Opens without following symlinks and prevents descriptor inheritance on API 27+. */
    private fun openNoFollowCloexec(
        path: String,
        flags: Int,
        mode: Int,
    ): java.io.FileDescriptor {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            throw SecureFileOpenUnavailableException()
        }
        return Os.open(path, flags or OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC, mode)
    }

    /** Bounded in-memory collector that can be wiped before returning the final copy. */
    private class ByteArrayOutput(private val maximum: Int) {
        private var bytes = ByteArray(minOf(maximum, 1024))
        private var length = 0

        val size: Int
            get() = length

        fun write(source: ByteArray, offset: Int, count: Int) {
            val required = length + count
            if (required > maximum) throw IllegalStateException()
            if (required > bytes.size) {
                val expanded = ByteArray(minOf(maximum, maxOf(required, bytes.size * 2)))
                bytes.copyInto(expanded, endIndex = length)
                bytes.fill(0)
                bytes = expanded
            }
            source.copyInto(bytes, destinationOffset = length, startIndex = offset, endIndex = offset + count)
            length = required
        }

        fun toByteArray(): ByteArray = bytes.copyOf(length)

        fun wipe() {
            bytes.fill(0)
            length = 0
        }
    }

    private class SecureFileOpenUnavailableException : Exception()

    private class HeldProfileCreationReservation(
        private val path: String,
        private val lock: java.nio.channels.FileLock,
        private val stream: FileOutputStream,
    ) : ProfileCreationReservation {
        private var closed = false

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            try {
                lock.release()
            } catch (_: Exception) {
                // The lock is advisory and closing the stream also releases it.
            }
            try {
                stream.close()
            } catch (_: Exception) {
                // No platform exception or file contents are surfaced.
            }
            synchronized(PROCESS_LOCK) {
                PROCESS_RESERVATIONS.remove(path)
            }
        }
    }

    private companion object {
        const val DIRECTORY_NAME = "kryptopass-secure-v1"
        const val MAX_RECORD_BYTES = EncryptedProfileStore.MAX_RECORD_BYTES
        const val DIRECTORY_MODE = 0x1c0 // 0700
        const val FILE_MODE = 0x180 // 0600
        const val PERMISSION_MASK = 0x1ff
        const val GROUP_OR_OTHER_PERMISSIONS = 0x3f
        const val OWNER_RW_PERMISSIONS = 0x180
        val PROCESS_LOCK = Any()
        val PROCESS_RESERVATIONS = HashSet<String>()
        val FILE_DOMAIN = "org.kryptopass.android.profile-file.v1\u0000".toByteArray(Charsets.US_ASCII)
    }
}
