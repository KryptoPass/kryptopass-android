package org.kryptopass.vault

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import org.kryptopass.core.JsonArray
import org.kryptopass.core.JsonObject
import org.kryptopass.core.JsonString
import org.kryptopass.core.JsonValue

/** Not a TOTP that Desktop would take. It never carries the secret. */
internal class TotpInputException : IllegalArgumentException("totp_input")

/** One TOTP configuration, as Desktop stores it. */
internal data class TotpConfig(
    val secret: String,
    val algorithm: String,
    val digits: Long,
    val period: Long,
    val issuer: String?,
    val account: String?,
    val originalLabel: String?,
    /** What Android does not know, kept as it came. */
    val extensions: JsonArray,
) {
    override fun toString() = "TotpConfig(<redacted>)"
}

/**
 * Parses and formats TOTP input exactly like Desktop (`kp-core/src/otp.rs`): a Base32 secret or an
 * `otpauth://totp/...` URI. Pure Kotlin so the rules are testable on the JVM.
 */
internal object TotpInput {
    private const val MAX_SECRET = 8 * 1024
    private const val MAX_LABEL = 8 * 1024
    private const val MAX_EXTENSION = 8 * 1024
    private const val MAX_EXTENSIONS = 100
    private const val MAX_URI = 128 * 1024
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

    private fun fail(): Nothing = throw TotpInputException()

    /** Null for empty input; otherwise a configuration that satisfies Desktop's validation. */
    fun parse(rawInput: String): TotpConfig? {
        val input = rawInput.trim()
        if (input.isEmpty()) return null
        if (input.toByteArray().size > MAX_URI) fail()
        val config = if (input.startsWith("otpauth://", ignoreCase = true)) {
            val uri = input.substring("otpauth://".length)
            if (uri.startsWith("hotp/", ignoreCase = true)) {
                throw TotpInputException()
            }
            parseUri(uri)
        } else {
            TotpConfig(canonicalSecret(input), "sha1", 6, 30, null, null, null, JsonArray(emptyList()))
        }
        validate(config)
        return config
    }

    /** Canonical otpauth URI for [config], as Desktop shows it when editing. */
    fun format(config: TotpConfig): String {
        val out = StringBuilder("otpauth://totp/")
        if (config.originalLabel != null) {
            out.append(config.originalLabel)
        } else {
            config.issuer?.let { out.append(encode(it)).append("%3A") }
            config.account?.let { out.append(encode(it)) }
        }
        out.append("?secret=").append(canonicalSecret(config.secret))
        config.issuer?.let { out.append("&issuer=").append(encode(it)) }
        out.append("&algorithm=").append(config.algorithm.uppercase())
        out.append("&digits=").append(config.digits).append("&period=").append(config.period)
        for (extension in config.extensions.items) {
            val pair = extension as? JsonObject ?: continue
            val key = (pair.fields["key"] as? JsonString)?.value ?: continue
            val value = (pair.fields["value"] as? JsonString)?.value ?: continue
            out.append('&').append(encode(key)).append('=').append(encode(value))
        }
        return out.toString()
    }

    private fun parseUri(uri: String): TotpConfig {
        if ('#' in uri || '\\' in uri) fail()
        val split = uri.indexOf('?')
        if (split < 0) fail()
        val path = uri.substring(0, split)
        val rawQuery = uri.substring(split + 1)
        if (!path.startsWith("totp/", ignoreCase = true) || path.count { it == '/' } != 1) fail()
        val rawLabel = path.substring("totp/".length)
        checkPercent(rawLabel)
        val (pathIssuer, account) = parseLabel(decode(rawLabel, false))
        if (rawQuery.isEmpty()) fail()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) fail()
            val eq = pair.indexOf('=')
            if (eq < 0 || eq == 0) fail()
            checkPercent(pair.substring(0, eq))
            val key = decode(pair.substring(0, eq), true)
            if (key.isEmpty() || key.any(::isControl)) fail()
            checkPercent(pair.substring(eq + 1))
            decode(pair.substring(eq + 1), true)
        }
        var secret: String? = null
        var algorithm: String? = null
        var digits: String? = null
        var period: String? = null
        var issuer: String? = null
        val extensions = ArrayList<JsonValue>()
        val seen = HashSet<String>()
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            val key = decode(pair.substring(0, eq), true)
            if (!seen.add(key)) fail()
            val value = decode(pair.substring(eq + 1), true)
            when (key) {
                "secret" -> secret = value
                "issuer" -> { if (value.isEmpty()) fail(); issuer = value }
                "algorithm" -> algorithm = value
                "digits" -> digits = value
                "period" -> period = value
                else -> {
                    if (key.toByteArray().size > MAX_EXTENSION || value.toByteArray().size > MAX_EXTENSION) fail()
                    extensions += JsonObject(linkedMapOf("key" to JsonString(key), "value" to JsonString(value)))
                    if (extensions.size > MAX_EXTENSIONS) fail()
                }
            }
        }
        val canonical = canonicalSecret(secret ?: fail())
        val algo = algorithm?.lowercase()?.also { if (it !in setOf("sha1", "sha256", "sha512")) fail() } ?: "sha1"
        val digitCount = digits?.let { if (it == "6" || it == "8") it.toLong() else fail() } ?: 6L
        val seconds = period?.let {
            if (it.isEmpty() || !it.all { c -> c in '0'..'9' }) fail()
            it.toLongOrNull()?.takeIf { v -> v > 0 } ?: fail()
        } ?: 30L
        if (pathIssuer != null && issuer != null && pathIssuer != issuer) fail()
        return TotpConfig(canonical, algo, digitCount, seconds, issuer ?: pathIssuer, account, rawLabel, JsonArray(extensions))
    }

    private fun parseLabel(label: String): Pair<String?, String?> {
        val colon = label.indexOf(':')
        return if (colon >= 0) {
            val issuer = label.substring(0, colon)
            if (issuer.isEmpty()) fail()
            issuer to label.substring(colon + 1).ifEmpty { null }
        } else null to label.ifEmpty { null }
    }

    /** Mirrors `validate_totp_config`. */
    fun validate(config: TotpConfig) {
        if (config.secret.toByteArray().size > MAX_SECRET) fail()
        if (config.digits != 6L && config.digits != 8L) fail()
        if (config.period <= 0) fail()
        for (label in listOf(config.issuer, config.account)) {
            if (label != null && (label.isEmpty() || label.toByteArray().size > MAX_LABEL ||
                ':' in label || label.any(::isControl))
            ) throw TotpInputException()
        }
        if (canonicalSecret(config.secret) != config.secret) fail()
        config.originalLabel?.let { label ->
            if (label.toByteArray().size > MAX_LABEL * 3 || '#' in label || '/' in label || '\\' in label) fail()
            checkPercent(label)
            val (issuer, account) = parseLabel(decode(label, false))
            if (account != config.account) fail()
            if (issuer != null && issuer != config.issuer) fail()
        }
        if (config.extensions.items.size > MAX_EXTENSIONS) fail()
        val names = HashSet<String>()
        var total = 0
        for (extension in config.extensions.items) {
            val pair = extension as? JsonObject ?: fail()
            val key = (pair.fields["key"] as? JsonString)?.value ?: fail()
            val value = (pair.fields["value"] as? JsonString)?.value ?: fail()
            if (key.isEmpty() || key.any(::isControl) || key in setOf("secret", "issuer", "algorithm", "digits", "period") ||
                !names.add(key) || key.toByteArray().size > MAX_EXTENSION || value.toByteArray().size > MAX_EXTENSION
            ) fail()
            total += key.toByteArray().size + value.toByteArray().size
            if (total > MAX_EXTENSION * 2) fail()
        }
    }

    private fun isControl(c: Char) = Character.getType(c) == Character.CONTROL.toInt()

    private fun checkPercent(value: String) {
        var i = 0
        while (i < value.length) {
            if (value[i] == '%') {
                if (i + 2 >= value.length || Character.digit(value[i + 1], 16) < 0 || Character.digit(value[i + 2], 16) < 0) fail()
                i += 3
            } else i++
        }
    }

    private fun decode(value: String, form: Boolean): String {
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c == '%' && i + 2 < value.length && Character.digit(value[i + 1], 16) >= 0 && Character.digit(value[i + 2], 16) >= 0 -> {
                    bytes.write(value.substring(i + 1, i + 3).toInt(16)); i += 3
                }
                form && c == '+' -> { bytes.write(' '.code); i++ }
                else -> {
                    val cp = value.codePointAt(i)
                    bytes.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                    i += Character.charCount(cp)
                }
            }
        }
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        } catch (_: Exception) { fail() }
    }

    private fun encode(value: String): String {
        val out = StringBuilder()
        for (b in value.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xFF).toChar()
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9') out.append(c) else out.append("%%%02X".format(b.toInt() and 0xFF))
        }
        return out.toString()
    }

    /** Validates Base32 like Desktop and returns the canonical unpadded uppercase form. */
    fun canonicalSecret(value: String): String {
        if (value.isEmpty() || value.toByteArray().size > MAX_SECRET) fail()
        val padStart = value.indexOf('=').let { if (it < 0) value.length else it }
        val encoded = value.substring(0, padStart)
        val padding = value.substring(padStart)
        if (!padding.all { it == '=' }) fail()
        if (!encoded.all { it in 'A'..'Z' || it in 'a'..'z' || it in '2'..'7' }) fail()
        val expectedPadding = when (encoded.length % 8) { 0 -> 0; 2 -> 6; 4 -> 4; 5 -> 3; 7 -> 1; else -> fail() }
        if (padding.isNotEmpty() && (value.length % 8 != 0 || padding.length != expectedPadding)) fail()
        if (encoded.isEmpty()) fail()
        // Decode and encode again so unused trailing bits cannot survive in the stored secret.
        val upper = encoded.uppercase()
        val raw = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in upper) {
            buffer = (buffer shl 5) or ALPHABET.indexOf(c)
            bits += 5
            if (bits >= 8) { bits -= 8; raw.write((buffer shr bits) and 0xFF) }
        }
        val bytes = raw.toByteArray()
        val out = StringBuilder()
        buffer = 0; bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) { bits -= 5; out.append(ALPHABET[(buffer shr bits) and 31]) }
            buffer = buffer and ((1 shl bits) - 1)
        }
        if (bits > 0) out.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        if (out.isEmpty()) fail()
        return out.toString()
    }
}
