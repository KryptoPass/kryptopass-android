package org.kryptopass.core.protocol

/** Public limits shared with the desktop `kp-protocol` crate. */
object ProtocolLimits {
    const val VERSION: Int = 1
    const val MAX_FRAME_SIZE: Int = 64 * 1024
    const val MAX_PAIRING_INVITE_SIZE: Int = 512
    const val MAX_PAYLOAD_SIZE: Int = MAX_FRAME_SIZE - 64
    const val MAX_FRAGMENT_SIZE: Int = 48 * 1024
    const val MAX_TRANSFER_SIZE: Int = 8 * 1024 * 1024
    const val MAX_FRAGMENT_COUNT: Int = 256
    const val MAX_ACTIVE_TRANSFERS: Int = 2
    const val MAX_BUFFERED_TRANSFER_BYTES: Int = 8 * 1024 * 1024
    const val MAX_MANIFEST_HEADS: Int = 1024
    const val MAX_REQUESTED_REVISIONS: Int = 256
    /** Most certificates and revocations in one SyncTrust page. */
    const val MAX_TRUST_PAGE_STATEMENTS: Int = 64
    const val MAX_CONFLICT_REVISIONS: Int = 16
}

/** Stable error categories. Messages contain no decoded payload values. */
enum class ProtocolErrorCode {
    INVALID_SESSION_ID,
    FRAME_TOO_LARGE,
    MALFORMED_ENVELOPE,
    MALFORMED_PAYLOAD,
    UNSUPPORTED_VERSION,
    SESSION_MISMATCH,
    INVALID_MESSAGE_ID,
    REPLAY,
    OUT_OF_ORDER,
    SEQUENCE_EXHAUSTED,
    UNKNOWN_MESSAGE_TYPE,
    PAYLOAD_TOO_LARGE,
    INVALID_FIELD,
    WRONG_CHANNEL,
    UNEXPECTED_NOISE_STEP,
    OUT_OF_BAND_MESSAGE,
    LIMIT_EXCEEDED,
}

/**
 * Validation failure from the wire protocol. The optional field name is a
 * schema identifier only; peer-provided values are never included.
 */
class ProtocolException(
    val code: ProtocolErrorCode,
    val fieldName: String? = null,
) : IllegalArgumentException(
    buildString {
        append("KryptoPass protocol error: ")
        append(code.name)
        if (fieldName != null) append(" (").append(fieldName).append(')')
    },
)

/** The logical lane a peer transport must preserve for each frame. */
enum class Channel {
    /** Pairing, sync metadata, and commit/control messages. */
    CONTROL,

    /** Opaque sync/key-transfer data fragments. */
    DATA,
}
