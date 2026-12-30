package org.kryptopass.openpgp

/**
 * Typed failures. Variants say what went wrong, not how to phrase it; wording and
 * translation belong to the caller. Mirrors Desktop kp-keyring's `Error`.
 */
sealed class KeyringError {
    data class InvalidInput(val reason: org.kryptopass.openpgp.InvalidInput) : KeyringError()
    /** The input is not exactly one supported OpenPGP key or certificate. */
    object MalformedKey : KeyringError()
    /** The operation needs secret key material and the input is only a certificate. */
    object NoSecretMaterial : KeyringError()
    object WrongPassphrase : KeyringError()
    object UserIdNotFound : KeyringError()
    object UserIdAlreadyPresent : KeyringError()
    object UserIdRevoked : KeyringError()
    object SubkeyNotFound : KeyringError()
    object AlreadyRevoked : KeyringError()
    /** The library refused or failed the step; the step names which one, never key data. */
    data class Failed(val step: Step) : KeyringError()
}

/** A value rejected before the OpenPGP library is involved. */
enum class InvalidInput {
    FINGERPRINT,
    USER_ID,
    EXPIRY_TOO_FAR,
    TOO_MANY_SUBKEYS,
    DUPLICATE_SUBKEY,
    PASSPHRASE,
}

/** The operation that failed, for logs and for choosing a message. */
enum class Step {
    READ,
    CREATE,
    EXPORT,
    SET_EXPIRY,
    ADD_USER_ID,
    SET_PRIMARY_USER_ID,
    REVOKE_USER_ID,
    ADD_SUBKEY,
    REVOKE_SUBKEY,
    CHANGE_PASSPHRASE,
    REVOCATION_CERTIFICATE,
    REVOKE_KEY,
}

class KeyringException(val error: KeyringError, cause: Throwable? = null) : Exception(null, cause) {
    // Never carries key material or user IDs; the variant name is safe to log.
    override val message: String get() = error.toString()
}
