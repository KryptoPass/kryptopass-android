package org.kryptopass.vault

import dev.turingcomplete.kotlinonetimepassword.HmacAlgorithm
import dev.turingcomplete.kotlinonetimepassword.HmacOneTimePasswordConfig
import dev.turingcomplete.kotlinonetimepassword.HmacOneTimePasswordGenerator
import java.io.ByteArrayOutputStream

/** Current and next code plus the time left in the current step. Never log or persist this. */
internal data class TotpSnapshot(val current: String, val next: String, val period: Long, val remainingSeconds: Long) {
    override fun toString() = "TotpSnapshot(<redacted>)"
}

/**
 * TOTP from the stored configuration. The library owns the HMAC/HOTP calculation; this object only
 * decodes the Base32 secret and supplies the RFC 6238 time counter.
 */
internal object TotpGenerator {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    fun generate(config: TotpConfig, unixSeconds: Long = System.currentTimeMillis() / 1000): TotpSnapshot? {
        try {
            TotpInput.validate(config)
        } catch (_: TotpInputException) {
            return null
        }
        val period = config.period.takeIf { it > 0 } ?: return null
        val digits = config.digits.takeIf { it == 6L || it == 8L }?.toInt() ?: return null
        val algorithm = when (config.algorithm.lowercase()) {
            "sha1" -> HmacAlgorithm.SHA1
            "sha256" -> HmacAlgorithm.SHA256
            "sha512" -> HmacAlgorithm.SHA512
            else -> return null
        }
        val secret = decodeBase32(config.secret) ?: return null
        val generator = try {
            HmacOneTimePasswordGenerator(secret, HmacOneTimePasswordConfig(digits, algorithm))
        } catch (_: IllegalArgumentException) {
            return null
        }
        val seconds = unixSeconds.coerceAtLeast(0)
        val counter = seconds / period
        val remaining = period - (seconds % period)
        return try {
            TotpSnapshot(
                current = generator.generate(counter),
                next = generator.generate(counter + 1),
                period = period,
                remainingSeconds = remaining,
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /** RFC 4648 Base32 decode for the canonical unpadded secret stored in the vault. */
    private fun decodeBase32(value: String): ByteArray? {
        if (value.isEmpty()) return null
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (char in value) {
            val digit = ALPHABET.indexOf(char)
            if (digit < 0) return null
            buffer = (buffer shl 5) or digit
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        if (bits > 0 && (buffer and ((1 shl bits) - 1)) != 0) return null
        return out.toByteArray()
    }
}
