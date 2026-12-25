package org.kryptopass.android.pairing

import org.kryptopass.devicecore.DeviceId

/** Close reason carried by the authenticated active-session message. */
enum class SessionCloseReason(val wireValue: Int) {
    USER_REQUESTED(1),
    APP_CLOSING(2),
    SUPERSEDED(3),
    TRUST_REVOKED(4),
    PROTOCOL_ERROR(5),

    /** The person removed this pairing on the side that closes; the other drops its half too. */
    UNPAIRED(6),
}

/** Explicit handle for the sustained session retained after pairing succeeds. */
class SessionHandle internal constructor(
    val deviceId: DeviceId,
    val generation: Long,
    private val isActiveProvider: () -> Boolean,
    private val disconnectRequest: (SessionCloseReason) -> Unit,
) {
    val isActive: Boolean
        get() = isActiveProvider()

    fun disconnect(reason: SessionCloseReason = SessionCloseReason.USER_REQUESTED) = disconnectRequest(reason)
}
