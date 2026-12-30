package org.kryptopass.connection

import org.kryptopass.devices.DeviceId

/** Why a code of this phone ended without linking. */
internal enum class InvitationFailure {
    /** Neither the local network nor the relay could be reached. */
    NO_NETWORK,
    PROFILE,
    TRUST,
    CONNECTION,
    REJECTED,
}

/** The life of one code. It arrives in order and always ends in exactly one terminal state. */
internal sealed interface InvitationState {
    val terminal: Boolean get() = false

    data object Preparing : InvitationState
    /** [code] is the text of the QR. It is a secret and must never be logged. */
    data class Ready(val code: String, val expiresAtMillis: Long, val relayLost: Boolean = false) : InvitationState {
        override fun toString() = "Ready(expiresAtMillis=$expiresAtMillis, relayLost=$relayLost)"
    }
    /** A device answered; the code is spent. */
    data object Connecting : InvitationState
    data object Verifying : InvitationState
    data class Paired(val device: DeviceId) : InvitationState { override val terminal get() = true }
    data object Expired : InvitationState { override val terminal get() = true }
    data object Cancelled : InvitationState { override val terminal get() = true }
    data class Failed(val reason: InvitationFailure) : InvitationState { override val terminal get() = true }
}

/** One attempt to link. Cancelling it is idempotent and never touches a session that is already up. */
internal fun interface Attempt {
    fun cancel()
}
