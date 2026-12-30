package org.kryptopass.connection

/** Close reason carried by the authenticated active-session message. */
internal enum class SessionCloseReason(val wireValue: Int) {
    USER_REQUESTED(1),
    APP_CLOSING(2),
    SUPERSEDED(3),
    TRUST_REVOKED(4),
    PROTOCOL_ERROR(5),

    /** The person removed this pairing on the side that closes; the other drops its half too. */
    UNPAIRED(6),
}
