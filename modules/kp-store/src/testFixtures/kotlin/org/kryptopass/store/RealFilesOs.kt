package org.kryptopass.store

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.FileDescriptor
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.ConcurrentHashMap
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Robolectric's `Os` reports invented owners and modes. The store's checks are about the real file,
 * so its tests answer with the real one.
 */
@Implements(Os::class)
class RealFilesOs {
    companion object {
        private val open = ConcurrentHashMap<FileDescriptor, RandomAccessFile>()

        @JvmStatic
        @Implementation
        fun lstat(path: String): StructStat {
            val file = Paths.get(path)
            val attributes = try {
                Files.readAttributes(file, "unix:mode,uid,gid,size,ino,nlink", LinkOption.NOFOLLOW_LINKS)
            } catch (_: NoSuchFileException) {
                throw ErrnoException("lstat", OsConstants.ENOENT)
            }
            return StructStat(
                0, (attributes["ino"] as Number).toLong(), attributes["mode"] as Int,
                (attributes["nlink"] as Number).toLong(), attributes["uid"] as Int, attributes["gid"] as Int,
                0, (attributes["size"] as Number).toLong(), 0, 0, 0, 4096, 0,
            )
        }

        @JvmStatic
        @Implementation
        fun chmod(path: String, mode: Int) {
            val permissions = HashSet<PosixFilePermission>()
            PosixFilePermission.values().forEachIndexed { index, permission ->
                if (mode and (0x100 shr index) != 0) permissions += permission
            }
            Files.setPosixFilePermissions(Paths.get(path), permissions)
        }

        @JvmStatic
        @Implementation
        fun open(path: String, flags: Int, mode: Int): FileDescriptor {
            val file = Paths.get(path)
            val exists = Files.exists(file, LinkOption.NOFOLLOW_LINKS)
            if (flags and OsConstants.O_CREAT != 0) {
                if (exists && flags and OsConstants.O_EXCL != 0) throw ErrnoException("open", OsConstants.EEXIST)
                if (!exists) {
                    Files.createFile(file)
                    chmod(path, mode)
                }
            } else if (!exists) {
                throw ErrnoException("open", OsConstants.ENOENT)
            }
            if (Files.isDirectory(file)) return FileDescriptor()
            val handle = RandomAccessFile(path, if (flags and OsConstants.O_ACCMODE == OsConstants.O_RDONLY) "r" else "rw")
            open[handle.fd] = handle
            return handle.fd
        }

        @JvmStatic
        @Implementation
        fun read(descriptor: FileDescriptor, bytes: ByteArray, offset: Int, count: Int): Int =
            checkNotNull(open[descriptor]).read(bytes, offset, count).coerceAtLeast(0)

        @JvmStatic
        @Implementation
        fun rename(from: String, to: String) {
            Files.move(Paths.get(from), Paths.get(to), StandardCopyOption.ATOMIC_MOVE)
        }

        @JvmStatic
        @Implementation
        fun fsync(descriptor: FileDescriptor) {
            // A directory is not in the map: nothing to force for the tests.
            open[descriptor]?.channel?.force(true)
        }

        @JvmStatic
        @Implementation
        fun close(descriptor: FileDescriptor) {
            open.remove(descriptor)?.close()
        }
    }
}
