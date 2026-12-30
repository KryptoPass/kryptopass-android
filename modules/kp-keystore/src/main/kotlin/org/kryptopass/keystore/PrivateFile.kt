package org.kryptopass.keystore

import android.content.Context
import android.util.AtomicFile
import java.io.File

/** One small file outside Android's backups. A write that is cut short leaves the previous content. */
internal class PrivateFile(context: Context, name: String) {
    private val file = File(File(context.noBackupFilesDir, "keystore"), name)
    private val atomic = AtomicFile(file)

    fun exists() = file.exists()

    fun read(): ByteArray? {
        if (!file.exists()) return null
        check(file.length() in 1..MAX_BYTES) { "file_size" }
        return atomic.readFully()
    }

    fun write(content: ByteArray) {
        check(content.size <= MAX_BYTES) { "file_size" }
        file.parentFile!!.run { check(isDirectory || mkdirs()) { "file_directory" } }
        val stream = atomic.startWrite()
        try {
            stream.write(content)
            atomic.finishWrite(stream)
        } catch (failure: Exception) {
            atomic.failWrite(stream)
            throw failure
        }
        // AtomicFile only logs a failed rename: look at what is really there.
        check(read().contentEquals(content)) { "file_not_written" }
    }

    fun delete() {
        atomic.delete()
        check(!file.exists()) { "file_not_deleted" }
    }

    companion object {
        private const val MAX_BYTES = 4L * 1024 * 1024

        /** Every file whose name starts like this, with what an interrupted write left. */
        fun deleteAll(context: Context, prefix: String) = all(context, prefix).forEach { check(it.delete() || !it.exists()) { "file_not_deleted" } }

        /** The files whose name starts like this, without the `.new` of a write that was cut short. */
        fun names(context: Context, prefix: String): List<String> = all(context, prefix).map { it.name }.filterNot { it.endsWith(".new") }

        private fun all(context: Context, prefix: String): List<File> {
            val directory = File(context.noBackupFilesDir, "keystore")
            // Null is also a directory that cannot be read, and that is not the same as having nothing.
            val files = directory.listFiles() ?: if (directory.exists()) throw java.io.IOException("directory_unreadable") else return emptyList()
            return files.filter { it.name.startsWith(prefix) }
        }
    }
}
