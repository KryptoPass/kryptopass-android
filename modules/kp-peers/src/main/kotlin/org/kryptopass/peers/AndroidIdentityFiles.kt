package org.kryptopass.peers

import android.content.Context
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** The identity's files, where they have always been: changing that would leave every phone without its identity. */
class AndroidIdentityFiles(context: Context) : IdentityFiles {
    private val directory = File(context.applicationContext.noBackupFilesDir, "peers-v1")
    private val base = File(directory, "identity-${digest()}.bin")
    private val fresh = File(base.path + ".new")
    private val backup = File(base.path + ".bak")
    private val mark = File(base.path + ".creating")

    override fun record(): ByteArray? = onDisk {
        if (!ours(base) && !ours(backup)) return@onDisk null
        AtomicFile(base).openRead().use { input ->
            // One byte over the limit is enough to know that it is not one.
            val buffer = ByteArray(Identities.MAX_RECORD_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val count = input.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            buffer.copyOf(size)
        }
    }

    override fun keep(record: ByteArray) = onDisk {
        remove(fresh)
        FileOutputStream(fresh).use {
            // Before anything is in it.
            Os.chmod(fresh.path, FILE_MODE)
            it.write(record)
            it.fd.sync()
        }
        Os.rename(fresh.path, base.path)
        sync(directory)
    }

    override fun creating(): Boolean = onDisk { ours(mark) }

    override fun beginCreating() = onDisk {
        if (!directory.mkdir() && !directory.isDirectory) throw IOException("identity_directory_not_made")
        checkDirectory()
        Os.chmod(directory.path, DIRECTORY_MODE)
        sync(checkNotNull(directory.parentFile))
        FileOutputStream(mark).use {
            Os.chmod(mark.path, FILE_MODE)
            it.fd.sync()
        }
        sync(directory)
    }

    override fun endCreating() = onDisk {
        remove(mark)
        sync(directory)
    }

    override fun dropCreated() = onDisk {
        check(ours(mark)) { "identity_not_being_created" }
        listOf(base, fresh, backup).forEach(::remove)
        sync(directory)
    }

    private fun <T> onDisk(work: () -> T): T = try {
        work()
    } catch (failure: ErrnoException) {
        throw IOException("identity_disk_failed", failure)
    }

    /** Whether it is there, as a private file of this app. Anything else at its path is a failure, never an absence. */
    private fun ours(file: File): Boolean {
        if (file.parentFile?.let { stat(it) } == null) return false
        checkDirectory()
        val stat = stat(file) ?: return false
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_uid != Process.myUid() ||
            stat.st_mode and OTHERS != 0 || stat.st_mode and FILE_MODE != FILE_MODE
        ) {
            throw IOException("identity_file_not_ours")
        }
        return true
    }

    private fun checkDirectory() {
        val stat = stat(directory) ?: throw IOException("identity_directory_gone")
        if (!OsConstants.S_ISDIR(stat.st_mode) || stat.st_uid != Process.myUid()) throw IOException("identity_directory_not_ours")
    }

    private fun stat(file: File) = try {
        Os.lstat(file.path)
    } catch (error: ErrnoException) {
        if (error.errno != OsConstants.ENOENT) throw error
        null
    }

    private fun remove(file: File) {
        if (stat(file) != null && !file.delete()) throw IOException("identity_file_not_removed")
    }

    private fun sync(folder: File) {
        val descriptor = Os.open(folder.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }

    private companion object {
        const val DIRECTORY_MODE = 0x1c0 // 0700
        const val FILE_MODE = 0x180 // 0600
        const val OTHERS = 0x3f

        fun digest(): String = MessageDigest.getInstance("SHA-256")
            .apply { update("org.kryptopass.device-file.v1\u0000".toByteArray(Charsets.US_ASCII)) }
            .digest("peers-v1".toByteArray(Charsets.US_ASCII))
            .joinToString(separator = "") { "%02x".format(it) }
    }
}
