package org.kryptopass.sealedfile

import java.nio.ByteBuffer
import java.security.MessageDigest
import okio.ByteString.Companion.toByteString
import org.kryptopass.sealedfile.wire.SealedEnvelope

/** A file of a later version: intact, and not to be touched. It is not an IOException, which DataStore would wrap. */
class NewerFormatException : RuntimeException("sealed_newer_format")

/** Says whether the body is the one that was written. Protobuf alone does not: a changed bit can still be a valid file. */
internal object Envelope {
    class Opened(val format: Int, val body: ByteArray)

    fun seal(format: Int, body: ByteArray): ByteArray =
        SealedEnvelope(format = format, body = body.toByteString(), sum = sum(format, body).toByteString()).encode()

    /**
     * @param latest the last format that is known.
     * @throws NewerFormatException for an intact one of a later format.
     * @throws Exception if it is damaged.
     */
    fun open(file: ByteArray, latest: Int): Opened {
        val envelope = SealedEnvelope.ADAPTER.decode(file)
        val format = requireNotNull(envelope.format)
        val body = requireNotNull(envelope.body).toByteArray()
        require(envelope.sum == sum(format, body).toByteString()) { "sealed_wrong_sum" }
        // Unsigned in the file: a huge one reads as negative here, and is still later than this one.
        if (Integer.compareUnsigned(format, latest) > 0) throw NewerFormatException()
        require(format != 0) { "sealed_wrong_format" }
        return Opened(format, body)
    }

    private fun sum(format: Int, body: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").run {
        update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(format).array())
        digest(body)
    }
}
