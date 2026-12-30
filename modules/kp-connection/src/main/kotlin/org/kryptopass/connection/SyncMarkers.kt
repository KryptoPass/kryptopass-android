package org.kryptopass.connection

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import java.io.File
import okio.ByteString.Companion.toByteString
import org.kryptopass.devices.DeviceId

/** Which paired devices sync: one marker file for each, private to the app. A marker never grants trust. */
internal class SyncMarkers(private val context: Context) {
    fun has(peer: DeviceId): Boolean = regularExists(marker(peer, createDirectory = false))

    @Synchronized
    fun put(peer: DeviceId) {
        val file = marker(peer, createDirectory = true)
        val atomic = AtomicFile(file)
        var pending: java.io.FileOutputStream? = null
        try {
            pending = atomic.startWrite()
            pending.write(MARKER_BYTES)
            atomic.finishWrite(pending)
            pending = null
            Os.chmod(file.path, 0x180)
        } catch (failure: Exception) {
            pending?.let { atomic.failWrite(it) }
            throw failure
        }
    }

    @Synchronized
    fun remove(peer: DeviceId) {
        val marker = marker(peer, createDirectory = false)
        listOf(File(marker.path + ".new"), File(marker.path + ".bak"), marker)
            .filter(::regularExists)
            .forEach(::delete)
    }

    /** It is on the disk when it returns. */
    @Synchronized
    fun removeAll() {
        val directory = directory(create = false)
        if (!directory.exists()) return
        checkNotNull(directory.listFiles()) { CLEANUP_FAILED }
            .filter { it.name.matches(FILE_NAME) }
            .forEach(::delete)
        val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
        try { Os.fsync(descriptor) } finally { Os.close(descriptor) }
    }

    private fun delete(file: File) = check(file.delete()) { CLEANUP_FAILED }

    private fun marker(peer: DeviceId, createDirectory: Boolean): File =
        File(directory(createDirectory), peer.copyBytes().toByteString().hex() + ".bind")

    private fun directory(create: Boolean): File {
        val directory = File(context.noBackupFilesDir, "kryptopass-vault-sync-v1")
        val stat = try { Os.lstat(directory.path) } catch (failure: ErrnoException) {
            if (failure.errno != OsConstants.ENOENT) throw failure
            null
        }
        if (stat == null && create) {
            check(directory.mkdir())
            Os.chmod(directory.path, 0x1c0)
        }
        if (stat != null) {
            check(stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFDIR &&
                stat.st_uid == android.os.Process.myUid() && stat.st_mode and 0x3f == 0)
        }
        return directory
    }

    private fun regularExists(file: File): Boolean {
        val stat = try { Os.lstat(file.path) } catch (error: ErrnoException) {
            if (error.errno == OsConstants.ENOENT) return false
            throw error
        }
        check(stat.st_mode and OsConstants.S_IFMT == OsConstants.S_IFREG &&
            stat.st_uid == android.os.Process.myUid() && stat.st_mode and 0x3f == 0)
        return true
    }

    private companion object {
        const val CLEANUP_FAILED = "vault_sync_marker_cleanup_failed"
        val MARKER_BYTES = "KryptoPass vault sync v1\n".toByteArray(Charsets.US_ASCII)
        val FILE_NAME = Regex("[0-9a-f]{64}\\.bind(?:\\.(?:new|bak))?")
    }
}
