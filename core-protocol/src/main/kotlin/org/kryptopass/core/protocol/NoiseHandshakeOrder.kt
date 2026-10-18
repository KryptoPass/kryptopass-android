package org.kryptopass.core.protocol

/** Role used only to validate the order of the three Noise XX messages. */
enum class HandshakeRole {
    /** Sends step 1, receives step 2, then sends step 3. */
    INITIATOR,

    /** Receives step 1, sends step 2, then receives step 3. */
    RESPONDER,
}

/**
 * Tracks the single global order for Noise XX. It does not implement Noise or
 * perform cryptography. Record an outgoing step only after its transport has
 * accepted the frame, and an incoming step only after the payload is validated.
 */
class NoiseHandshakeOrder(private val role: HandshakeRole) {
    private var nextStep: Int = 1

    /** The only outgoing step currently permitted, or `null` when it is the peer's turn. */
    @Synchronized
    fun nextOutgoing(): Int? = when (nextStep) {
        1 -> if (role == HandshakeRole.INITIATOR) 1 else null
        2 -> if (role == HandshakeRole.RESPONDER) 2 else null
        3 -> if (role == HandshakeRole.INITIATOR) 3 else null
        else -> null
    }

    /** The only incoming step currently permitted, or `null` when it is our turn. */
    @Synchronized
    fun nextIncoming(): Int? = when (nextStep) {
        1 -> if (role == HandshakeRole.RESPONDER) 1 else null
        2 -> if (role == HandshakeRole.INITIATOR) 2 else null
        3 -> if (role == HandshakeRole.RESPONDER) 3 else null
        else -> null
    }

    /** Records a successful send of the currently expected step. */
    @Synchronized
    fun recordOutgoing(step: Int) {
        val expected = nextOutgoing() ?: fail(step)
        if (step != expected) fail(step)
        nextStep++
    }

    /** Records a validated message received from the peer. */
    @Synchronized
    fun recordIncoming(step: Int) {
        val expected = nextIncoming() ?: fail(step)
        if (step != expected) fail(step)
        nextStep++
    }

    /** True only after all three turns were recorded in order. */
    @Synchronized
    fun isComplete(): Boolean = nextStep > 3

    private fun fail(actual: Int): Nothing =
        throw ProtocolException(ProtocolErrorCode.UNEXPECTED_NOISE_STEP, "step_$actual")
}
