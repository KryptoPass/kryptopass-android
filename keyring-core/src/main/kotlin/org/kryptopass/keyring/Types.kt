package org.kryptopass.keyring

import java.util.Date
import java.util.Locale

private const val MAX_USER_ID_BYTES = 255
private const val MAX_EXPIRY_DAYS = 36_500
internal const val MAX_LISTED_ITEMS = 64

/** A full OpenPGP fingerprint (v4 or v6), stored in upper case. Mirrors Desktop kp-keyring. */
class Fingerprint private constructor(val value: String) {
    /** The trailing 16 digits GnuPG shows as the long key ID. */
    val keyId: String get() = value.takeLast(16)

    override fun equals(other: Any?) = other is Fingerprint && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = "Fingerprint($value)"

    companion object {
        fun parse(input: String): Fingerprint {
            if (input.length !in setOf(40, 64) || !input.all { it in '0'..'9' || it.lowercaseChar() in 'a'..'f' }) {
                throw KeyringException(KeyringError.InvalidInput(InvalidInput.FINGERPRINT))
            }
            return Fingerprint(input.uppercase(Locale.ROOT))
        }
    }
}

/** A complete user ID such as `Ada <ada@example.org>`, kept byte for byte. */
class UserId private constructor(val value: String) {
    override fun equals(other: Any?) = other is UserId && other.value == value
    override fun hashCode() = value.hashCode()
    override fun toString() = "UserId(<redacted>)"

    companion object {
        fun parse(input: String): UserId {
            if (input.isBlank() ||
                input.toByteArray(Charsets.UTF_8).size > MAX_USER_ID_BYTES ||
                input.any { it.isISOControl() }
            ) {
                throw KeyringException(KeyringError.InvalidInput(InvalidInput.USER_ID))
            }
            return UserId(input)
        }
    }
}

/** No expiry, or a whole number of days from now. Zero days means no expiry, as in the UI. */
sealed class Expiry {
    object Never : Expiry()
    class InDays(val days: Int) : Expiry()

    internal fun date(now: Date = Date()): Date? = when (this) {
        Never -> null
        is InDays -> Date(now.time + days.toLong() * 24 * 60 * 60 * 1000)
    }

    companion object {
        fun fromDays(days: Int): Expiry = when {
            days == 0 -> Never
            days in 1..MAX_EXPIRY_DAYS -> InDays(days)
            else -> throw KeyringException(KeyringError.InvalidInput(InvalidInput.EXPIRY_TOO_FAR))
        }
    }
}

/** Which part of a key an expiry change applies to. */
sealed class ExpiryTarget {
    object Primary : ExpiryTarget()
    class Subkeys(val subkeys: List<Fingerprint>) : ExpiryTarget()

    internal fun validatedSubkeys(): List<Fingerprint> {
        if (this !is Subkeys) return emptyList()
        if (subkeys.size > MAX_LISTED_ITEMS) throw KeyringException(KeyringError.InvalidInput(InvalidInput.TOO_MANY_SUBKEYS))
        if (subkeys.toSet().size != subkeys.size) throw KeyringException(KeyringError.InvalidInput(InvalidInput.DUPLICATE_SUBKEY))
        return subkeys
    }
}

enum class SubkeyUsage { ENCRYPT, SIGN, AUTHENTICATE }
