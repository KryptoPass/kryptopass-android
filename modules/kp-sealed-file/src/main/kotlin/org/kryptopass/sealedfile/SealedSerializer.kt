package org.kryptopass.sealedfile

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import java.io.InputStream
import java.io.OutputStream

/**
 * How one kind of file is written.
 *
 * @param number the format that [encode] writes, from 1.
 * @param decode is told the format of the body, which can be an earlier one, and throws if it does not know it or it is not one.
 */
class FileFormat<T>(val number: Int, val encode: (T) -> ByteArray, val decode: (number: Int, body: ByteArray) -> T) {
    init { require(number >= 1) { "sealed_format_from_one" } }
}

/** For who reads and writes the file itself. */
fun <T> FileFormat<T>.seal(value: T): ByteArray = Envelope.seal(number, encode(value))

/**
 * @throws NewerFormatException for an intact file of a later format.
 * @throws CorruptionException if it is damaged.
 */
fun <T> FileFormat<T>.unseal(file: ByteArray): T = try {
    val opened = Envelope.open(file, number)
    decode(opened.format, opened.body)
} catch (newer: NewerFormatException) {
    throw newer
} catch (failure: Exception) {
    throw CorruptionException("file_damaged", failure)
}

/**
 * The envelope around [format], for DataStore.
 *
 * @param absent what there is with no file.
 */
fun <T> sealedSerializer(absent: T, format: FileFormat<T>): Serializer<T> = object : Serializer<T> {
    override val defaultValue: T = absent

    // Read first: an error of the disk is not a damaged file.
    override suspend fun readFrom(input: InputStream): T = format.unseal(input.readBytes())

    override suspend fun writeTo(t: T, output: OutputStream) = output.write(format.seal(t))
}
