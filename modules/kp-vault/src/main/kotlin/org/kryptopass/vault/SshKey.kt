package org.kryptopass.vault

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/**
 * What an OpenSSH private key says of itself outside its protected part, so no passphrase is needed: the same two values
 * that Desktop fills in. Desktop also writes the comment of the key after the public one when it can read it.
 */
internal class SshKey private constructor(private val blob: ByteArray, private val type: String) {
    fun valueOf(fieldType: String): String? = when (fieldType) {
        "ssh-public-key" -> type + " " + Base64.getEncoder().encodeToString(blob)
        "ssh-fingerprint" -> "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
        else -> null
    }

    companion object {
        private const val BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----"
        private const val END = "-----END OPENSSH PRIVATE KEY-----"
        private val MAGIC = "openssh-key-v1\u0000".toByteArray()
        private val TYPE = Regex("(ssh|ecdsa|sk)-[A-Za-z0-9@.-]{1,64}")

        /** Null if it is not one. */
        fun read(text: String): SshKey? {
            val body = text.trim().takeIf { it.startsWith(BEGIN) && it.endsWith(END) }?.removePrefix(BEGIN)?.removeSuffix(END) ?: return null
            val bytes = try { Base64.getMimeDecoder().decode(body) } catch (_: IllegalArgumentException) { return null }
            return try {
                if (bytes.size < MAGIC.size || !bytes.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
                val rest = ByteBuffer.wrap(bytes, MAGIC.size, bytes.size - MAGIC.size)
                // Cipher, how the passphrase is stretched, and its options.
                repeat(3) { rest.string() ?: return null }
                if (rest.remaining() < 4 || rest.int != 1) return null
                val blob = rest.string() ?: return null
                val type = String(ByteBuffer.wrap(blob).string() ?: return null, Charsets.US_ASCII)
                if (TYPE.matches(type)) SshKey(blob, type) else null
            } finally {
                bytes.fill(0)
            }
        }

        private fun ByteBuffer.string(): ByteArray? {
            if (remaining() < 4) return null
            val size = int
            return if (size in 0..remaining()) ByteArray(size).also(::get) else null
        }
    }
}
