package org.kryptopass.android.security

/**
 * A small owned byte buffer for sensitive material. `close` overwrites the owned array, but the
 * JVM, ART, providers, or caller-created copies may retain other copies; this is not a guarantee
 * of complete memory erasure.
 */
class SecretBytes private constructor(private var bytes: ByteArray?) : AutoCloseable {
    private val monitor = Any()

    val size: Int
        get() = synchronized(monitor) { bytes?.size ?: 0 }

    /**
     * Runs [block] while the owned array is borrowed. The block must not retain or publish it.
     * Calls after [close] return [SecurityError.CLOSED].
     */
    fun <T> useBorrowed(block: (ByteArray) -> T): SecurityResult<T> = synchronized(monitor) {
        val current = bytes ?: return@synchronized failure(SecurityError.CLOSED)
        SecurityResult.Success(block(current))
    }

    override fun close() {
        synchronized(monitor) {
            bytes?.fill(0)
            bytes = null
        }
    }

    override fun toString(): String = "SecretBytes(<redacted>)"

    companion object {
        /** Copies a non-empty material buffer within the encrypted record size limit. */
        fun copyOf(value: ByteArray): SecurityResult<SecretBytes> {
            if (value.isEmpty() || value.size > EncryptedProfileStore.MAX_PLAINTEXT_BYTES) {
                return failure(SecurityError.SIZE_LIMIT_EXCEEDED)
            }
            return SecurityResult.Success(SecretBytes(value.copyOf()))
        }
    }
}
