package org.kryptopass.keystore

import org.pgpainless.exception.KeyException
import org.pgpainless.exception.MalformedOpenPgpMessageException
import org.pgpainless.exception.MessageNotIntegrityProtectedException
import org.pgpainless.exception.MissingDecryptionMethodException
import org.pgpainless.exception.ModificationDetectionException
import org.pgpainless.exception.UnacceptableAlgorithmException
import org.pgpainless.exception.WrongPassphraseException

/** Stable, sanitized failure categories for the OpenPGP boundary. */
enum class OpenPgpErrorCode(val safeMessage: String) {
    INVALID_INPUT("The OpenPGP input is invalid."),
    INPUT_TOO_LARGE("The OpenPGP input exceeds the supported size."),
    MALFORMED_KEY("The OpenPGP key could not be read."),
    PUBLIC_KEY_ONLY("A private OpenPGP key is required."),
    SECRET_KEY_NOT_ALLOWED("A public OpenPGP certificate is required."),
    MULTIPLE_KEYS("Exactly one OpenPGP key or certificate is required."),
    KEY_NOT_PROTECTED("The private key must be protected by a passphrase."),
    UNSUPPORTED_KEY("This OpenPGP key format or key type is not supported."),
    INVALID_FINGERPRINT("A full version 4 fingerprint is required."),
    FINGERPRINT_MISMATCH("The OpenPGP fingerprint does not match the selected key."),
    WRONG_PASSPHRASE("The OpenPGP passphrase is incorrect."),
    KEY_CLOSED("The unlocked OpenPGP key has been closed."),
    PLAINTEXT_TOO_LARGE("The plaintext exceeds the supported size."),
    CIPHERTEXT_TOO_LARGE("The ciphertext exceeds the supported size."),
    OUTPUT_TOO_LARGE("The OpenPGP output exceeds the supported size."),
    RECIPIENT_NOT_ENCRYPTION_CAPABLE("The recipient certificate cannot be used for encryption."),
    CIPHERTEXT_NOT_ENCRYPTED("The OpenPGP message is not encrypted."),
    SUBKEY_LOCKED("The subkey of this message has another passphrase."),
    WRONG_RECIPIENT("The selected key is not a recipient of this message."),
    INTEGRITY_FAILURE("The encrypted message failed integrity verification."),
    MALFORMED_CIPHERTEXT("The encrypted message is malformed or truncated."),
    UNSUPPORTED_ALGORITHM("The OpenPGP message uses an unsupported algorithm."),
    SIGNING_NOT_SUPPORTED("This OpenPGP key cannot sign."),
    SIGNING_FAILED("The OpenPGP signing operation failed."),
    ENCRYPTION_FAILED("The OpenPGP encryption operation failed."),
    DECRYPTION_FAILED("The OpenPGP decryption operation failed."),
}

/** An OpenPGP operation failure with no provider details or key material in its message. */
class OpenPgpException(val code: OpenPgpErrorCode) : Exception(code.safeMessage) {
    override fun toString(): String = "OpenPgpException(code=$code)"
}

/** Runs [operation] and leaves only the category of what it throws: a message of the library could say something of the key. */
@KeyMaterial
inline fun <T> runSanitized(
    fallback: OpenPgpErrorCode,
    operation: () -> T,
): T =
    try {
        operation()
    } catch (failure: OpenPgpException) {
        throw failure
    } catch (failure: Throwable) {
        rethrowFatal(failure)
        throw OpenPgpException(classifyFailure(failure, fallback))
    }

@KeyMaterial
fun classifyFailure(
    failure: Throwable,
    fallback: OpenPgpErrorCode,
): OpenPgpErrorCode {
    var current: Throwable? = failure
    var depth = 0
    while (current != null && depth++ < MAX_CAUSE_DEPTH) {
        when (current) {
            is WrongPassphraseException -> return OpenPgpErrorCode.WRONG_PASSPHRASE
            is MissingDecryptionMethodException -> return OpenPgpErrorCode.WRONG_RECIPIENT
            is MessageNotIntegrityProtectedException,
            is ModificationDetectionException -> return OpenPgpErrorCode.INTEGRITY_FAILURE
            is UnacceptableAlgorithmException -> return OpenPgpErrorCode.UNSUPPORTED_ALGORITHM
            is MalformedOpenPgpMessageException -> return OpenPgpErrorCode.MALFORMED_CIPHERTEXT
            is KeyException -> return OpenPgpErrorCode.RECIPIENT_NOT_ENCRYPTION_CAPABLE
        }
        current = current.cause
    }
    return fallback
}

@KeyMaterial
fun rethrowFatal(failure: Throwable) {
    when (failure) {
        is VirtualMachineError -> throw failure
        is ThreadDeath -> throw failure
        is LinkageError -> throw failure
    }
    if (failure is InterruptedException) {
        Thread.currentThread().interrupt()
    }
}

@KeyMaterial
const val MAX_CAUSE_DEPTH = 16
