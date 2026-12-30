package android.util

import java.io.File
import java.io.FileOutputStream

/** The one of Android is empty outside a phone. This one does the same: it writes aside and changes the name. */
class AtomicFile(private val base: File) {
    private val aside = File(base.path + ".new")
    fun readFully(): ByteArray = base.readBytes()
    fun startWrite() = FileOutputStream(aside)
    fun finishWrite(stream: FileOutputStream) { stream.close(); aside.renameTo(base) }
    fun failWrite(stream: FileOutputStream) { stream.close(); aside.delete() }
    fun delete() { base.delete(); aside.delete() }
}
