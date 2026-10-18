package org.kryptopass.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseHandshakeOrderTest {
    @Test
    fun initiatorAndResponderAdvanceOnlyOnTheirGlobalNoiseTurn() {
        val initiator = NoiseHandshakeOrder(HandshakeRole.INITIATOR)
        assertEquals(1, initiator.nextOutgoing())
        assertNull(initiator.nextIncoming())
        expectUnexpectedStep { initiator.recordIncoming(1) }
        initiator.recordOutgoing(1)
        assertEquals(2, initiator.nextIncoming())
        assertNull(initiator.nextOutgoing())
        expectUnexpectedStep { initiator.recordOutgoing(3) }
        initiator.recordIncoming(2)
        assertEquals(3, initiator.nextOutgoing())
        expectUnexpectedStep { initiator.recordOutgoing(2) }
        initiator.recordOutgoing(3)
        assertTrue(initiator.isComplete())
        assertNull(initiator.nextOutgoing())
        assertNull(initiator.nextIncoming())

        val responder = NoiseHandshakeOrder(HandshakeRole.RESPONDER)
        assertEquals(1, responder.nextIncoming())
        assertNull(responder.nextOutgoing())
        expectUnexpectedStep { responder.recordOutgoing(2) }
        responder.recordIncoming(1)
        assertEquals(2, responder.nextOutgoing())
        expectUnexpectedStep { responder.recordIncoming(3) }
        responder.recordOutgoing(2)
        assertEquals(3, responder.nextIncoming())
        responder.recordIncoming(3)
        assertTrue(responder.isComplete())
    }

    private fun expectUnexpectedStep(block: () -> Unit) {
        try {
            block()
        } catch (error: ProtocolException) {
            assertEquals(ProtocolErrorCode.UNEXPECTED_NOISE_STEP, error.code)
            return
        }
        throw AssertionError("Expected an invalid Noise turn to be rejected")
    }
}
