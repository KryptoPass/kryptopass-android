package org.kryptopass.core.protocol

import java.util.Random
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.protocol.v1.Envelope
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.PairingHello

/** Deterministic, bounded property-style checks; these are not a coverage-guided fuzz campaign. */
class ProtocolPropertiesTest {
    @Test
    fun arbitraryFramesAndWrappedPayloadsNeverPanicAndErrorsDoNotAdvanceSequence() {
        val random = Random(0x4b50524f544fL)
        repeat(CASES) { caseIndex ->
            val codec = SessionCodec(SESSION_ID)
            val rawFrame = ByteArray(random.nextInt(0, 513)) { random.nextInt(256).toByte() }
            val rawWasAccepted = try {
                codec.decode(rawFrame)
                true
            } catch (_: ProtocolException) {
                false
            }
            val afterRawId = if (rawWasAccepted) 2L else 1L
            assertEquals(afterRawId, codec.decode(helloEnvelope(afterRawId, caseIndex + 1)).messageId)

            val payloadCodec = SessionCodec(SESSION_ID)
            val arbitraryPayload = ByteArray(random.nextInt(0, 257)) { random.nextInt(256).toByte() }
            val wrapped = envelope(
                messageId = 1L,
                type = MessageType.MESSAGE_TYPE_PAIRING_HELLO,
                payload = arbitraryPayload,
            )
            val payloadWasAccepted = try {
                payloadCodec.decode(wrapped)
                true
            } catch (_: ProtocolException) {
                false
            }
            val afterPayloadId = if (payloadWasAccepted) 2L else 1L
            assertEquals(
                afterPayloadId,
                payloadCodec.decode(helloEnvelope(afterPayloadId, caseIndex + 1000)).messageId,
            )
        }
    }

    @Test
    fun randomNoiseTurnAttemptsNeverAdvanceStateUnlessTheExactTurnSucceeds() {
        val random = Random(0x4e4f495345L)
        repeat(CASES) {
            val role = if (random.nextBoolean()) HandshakeRole.INITIATOR else HandshakeRole.RESPONDER
            val order = NoiseHandshakeOrder(role)
            val accepted = mutableListOf<String>()

            repeat(24) {
                val step = random.nextInt(-1, 6)
                val outgoing = random.nextBoolean()
                val beforeOutgoing = order.nextOutgoing()
                val beforeIncoming = order.nextIncoming()
                val beforeComplete = order.isComplete()
                try {
                    if (outgoing) {
                        order.recordOutgoing(step)
                        accepted += "out:$step"
                    } else {
                        order.recordIncoming(step)
                        accepted += "in:$step"
                    }
                } catch (error: ProtocolException) {
                    assertEquals(ProtocolErrorCode.UNEXPECTED_NOISE_STEP, error.code)
                    assertEquals(beforeOutgoing, order.nextOutgoing())
                    assertEquals(beforeIncoming, order.nextIncoming())
                    assertEquals(beforeComplete, order.isComplete())
                }
            }

            while (!order.isComplete()) {
                val outgoingStep = order.nextOutgoing()
                if (outgoingStep != null) {
                    order.recordOutgoing(outgoingStep)
                    accepted += "out:$outgoingStep"
                } else {
                    val incomingStep = checkNotNull(order.nextIncoming())
                    order.recordIncoming(incomingStep)
                    accepted += "in:$incomingStep"
                }
            }

            assertTrue(order.isComplete())
            val expected = if (role == HandshakeRole.INITIATOR) {
                listOf("out:1", "in:2", "out:3")
            } else {
                listOf("in:1", "out:2", "in:3")
            }
            assertEquals(expected, accepted)
        }
    }

    @Test
    fun arbitraryBoundedQrBytesFailAsProtocolErrorsOrProduceClosableValidInvitations() {
        val random = Random(0x5152434f4445L)
        repeat(CASES) {
            val input = ByteArray(random.nextInt(0, ProtocolLimits.MAX_PAIRING_INVITE_SIZE + 2)) {
                random.nextInt(256).toByte()
            }
            try {
                val invitation = PairingInvitation.fromQrBytes(input)
                assertTrue(invitation.inviteId().size == 16)
                invitation.close()
            } catch (_: ProtocolException) {
                // Malformed, oversized, or unsupported QR input is a typed protocol failure.
            }
        }
    }

    private fun helloEnvelope(messageId: Long, seed: Int): ByteArray = envelope(
        messageId = messageId,
        type = MessageType.MESSAGE_TYPE_PAIRING_HELLO,
        payload = PairingHello(
            invite_id = ByteString.of(*ByteArray(16) { ((seed + it) % 255 + 1).toByte() }),
        ).encode(),
    )

    private fun envelope(messageId: Long, type: MessageType, payload: ByteArray): ByteArray =
        Envelope(
            protocol_version = ProtocolLimits.VERSION,
            session_id = ByteString.of(*SESSION_ID),
            message_id = messageId,
            message_type = type,
            payload = ByteString.of(*payload),
        ).encode()

    companion object {
        private const val CASES = 256
        private val SESSION_ID = ByteArray(16) { (it + 1).toByte() }
    }
}
