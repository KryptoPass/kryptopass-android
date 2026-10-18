package org.kryptopass.android.security

/** Stable, non-sensitive outcomes for local security operations. */
enum class SecurityError {
    INVALID_PROFILE_ID,
    BACKEND_UNAVAILABLE,
    AUTHENTICATION_REQUIRED,
    AUTHENTICATION_CANCELLED,
    KEY_INVALIDATED,
    KEY_PROFILE_MISMATCH,
    STORAGE_FAILURE,
    CORRUPT_RECORD,
    PROFILE_MISMATCH,
    ALREADY_EXISTS,
    NOT_FOUND,
    SIZE_LIMIT_EXCEEDED,
    CLOSED,
    INVALID_OPERATION,
    CRYPTO_FAILURE,
}

/** A security result intentionally carries no platform exception or secret-bearing message. */
sealed interface SecurityResult<out T> {
    data class Success<T>(val value: T) : SecurityResult<T>

    data class Failure(val code: SecurityError) : SecurityResult<Nothing>
}

internal fun <T> SecurityResult<T>.valueOrNull(): T? =
    (this as? SecurityResult.Success<T>)?.value

internal fun <T> failure(code: SecurityError): SecurityResult<T> =
    SecurityResult.Failure(code)
