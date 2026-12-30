package org.kryptopass.sealedfile

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** An empty file beside [file] with the first free number: what takes it never steps on an earlier one. */
private fun reserveBeside(file: File): File = generateSequence(1) { it + 1 }.map { File("${file.absolutePath}.damaged-$it") }.first { candidate ->
    try {
        Files.createFile(candidate.toPath())
        true
    } catch (_: FileAlreadyExistsException) {
        false
    }
}

/** Copies a damaged file beside it. The original stays where it is. */
fun setAside(file: File): File {
    val copy = reserveBeside(file)
    try {
        // On the disk before the original is replaced.
        FileOutputStream(copy).use { out ->
            file.inputStream().use { it.copyTo(out) }
            out.fd.sync()
        }
    } catch (failure: IOException) {
        copy.delete()
        throw failure
    }
    return copy
}

/** Takes back the copy of a replacement that failed, only while the original is untouched: if not, it is all there is. */
fun discardCopy(copy: File, original: File) {
    val untouched = try {
        original.readBytes().contentEquals(copy.readBytes())
    } catch (_: IOException) {
        false
    }
    if (untouched) copy.delete()
}

// Internal on purpose: for what protects something, a file moved away reads as a new phone.
internal fun moveAside(file: File): File {
    val place = reserveBeside(file)
    try {
        Files.move(file.toPath(), place.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (failure: IOException) {
        place.delete()
        throw failure
    }
    return place
}

/** If it cannot, the file stays aside. */
internal fun moveBack(place: File, file: File) {
    try {
        Files.move(place.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } catch (_: IOException) {
    }
}
