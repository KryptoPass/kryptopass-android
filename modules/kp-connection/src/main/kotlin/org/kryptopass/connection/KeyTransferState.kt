package org.kryptopass.connection

/** Where a key that arrives from another device is. */
internal enum class IncomingPhase {
    OFFERED,
    RECEIVING,
    IMPORT_READY,
    IMPORTING,
    COMPLETE,
    REJECTED,
    FAILED,
    UNCERTAIN;

    val finished: Boolean get() = this == COMPLETE || this == REJECTED || this == FAILED || this == UNCERTAIN
}

/** Nothing secret: the key and its challenge never get here. */
internal data class IncomingKey(
    val transferId: String,
    val phase: IncomingPhase,
    val fingerprint: String,
    val senderIdHex: String,
    val message: Reason? = null,
    /** Whose it is. Known once it has arrived whole and was checked. */
    val name: String = "",
    val email: String = "",
    /** The password that was typed is not the one of the key. */
    val wrongPassword: Boolean = false,
    /** Sync was turned on together with this key. */
    val syncEnabled: Boolean = false,
) {
    override fun toString(): String = "IncomingKey(phase=$phase)"
}

internal enum class OutgoingPhase {
    IDLE,
    WAITING_ACCEPTANCE,
    SENDING,
    WAITING_RECEIPT,
    COMPLETE,
    REJECTED,
    CANCELLED,
    EXPIRED,
    FAILED,
    UNCERTAIN,
}

/** The key that this phone sends. */
internal data class OutgoingKey(val phase: OutgoingPhase = OutgoingPhase.IDLE, val message: Reason? = null) {
    val active: Boolean
        get() = phase == OutgoingPhase.WAITING_ACCEPTANCE || phase == OutgoingPhase.SENDING || phase == OutgoingPhase.WAITING_RECEIPT
}
