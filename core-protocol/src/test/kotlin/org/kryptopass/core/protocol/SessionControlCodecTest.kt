package org.kryptopass.core.protocol

import com.squareup.wire.Message
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Test
import org.kryptopass.protocol.v1.Envelope
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SessionClose
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.protocol.v1.SessionPing
import org.kryptopass.protocol.v1.SessionPong

class SessionControlCodecTest {
    @Test
    fun pingAndPongPreserveUnsignedUint64NonceBitsAcrossTypedAndPayloadApis() {
        for (nonce in NONCES) {
            assertRoundTrip(
                type = MessageType.MESSAGE_TYPE_SESSION_PING,
                payload = SessionPing(nonce = nonce),
                expected = nonce,
            ) { decoded ->
                assertEquals(nonce, (decoded as SessionPing).nonce)
            }
            assertRoundTrip(
                type = MessageType.MESSAGE_TYPE_SESSION_PONG,
                payload = SessionPong(nonce = nonce),
                expected = nonce,
            ) { decoded ->
                assertEquals(nonce, (decoded as SessionPong).nonce)
            }
        }
    }

    @Test
    fun pingAndPongRejectZeroNonceOnTypedEncodePayloadEncodeAndDecode() {
        assertInvalidField("nonce") {
            SessionCodec(sessionId()).encode(MessageType.MESSAGE_TYPE_SESSION_PING, SessionPing(nonce = 0L))
        }
        assertInvalidField("nonce") {
            SessionCodec(sessionId()).encodePayload(
                MessageType.MESSAGE_TYPE_SESSION_PING,
                SessionPing(nonce = 0L).encode(),
            )
        }
        assertInvalidField("nonce") {
            SessionCodec(sessionId()).decode(rawFrame(MessageType.MESSAGE_TYPE_SESSION_PING, SessionPing(nonce = 0L).encode()))
        }

        assertInvalidField("nonce") {
            SessionCodec(sessionId()).encode(MessageType.MESSAGE_TYPE_SESSION_PONG, SessionPong(nonce = 0L))
        }
        assertInvalidField("nonce") {
            SessionCodec(sessionId()).encodePayload(
                MessageType.MESSAGE_TYPE_SESSION_PONG,
                SessionPong(nonce = 0L).encode(),
            )
        }
        assertInvalidField("nonce") {
            SessionCodec(sessionId()).decode(rawFrame(MessageType.MESSAGE_TYPE_SESSION_PONG, SessionPong(nonce = 0L).encode()))
        }
    }

    @Test
    fun sessionHelloAcceptsOnlyReconnectPortsInUnsignedSixteenBitRange() {
        for (port in listOf(0, 65_535)) {
            assertRoundTrip(
                type = MessageType.MESSAGE_TYPE_SESSION_HELLO,
                payload = sessionHello(port),
                expected = port.toLong(),
            ) { decoded ->
                assertEquals(port, (decoded as SessionHello).reconnect_port)
            }
        }

        assertInvalidField("reconnect_port") {
            SessionCodec(sessionId()).encode(
                MessageType.MESSAGE_TYPE_SESSION_HELLO,
                sessionHello(65_536),
            )
        }
        assertInvalidField("reconnect_port") {
            SessionCodec(sessionId()).encodePayload(
                MessageType.MESSAGE_TYPE_SESSION_HELLO,
                sessionHello(65_536).encode(),
            )
        }
        assertInvalidField("reconnect_port") {
            SessionCodec(sessionId()).decode(
                rawFrame(MessageType.MESSAGE_TYPE_SESSION_HELLO, sessionHello(65_536).encode()),
            )
        }
    }

    @Test
    fun syncRoundsCapabilityRoundTripsAndRejectsDuplicateOrOverflow() {
        for (version in listOf(0, 1)) {
            val hello = sessionHello(port = 0, syncVersion = 1, syncRoundsVersion = version)
            val typedFrame = SessionCodec(sessionId()).encode(
                MessageType.MESSAGE_TYPE_SESSION_HELLO,
                hello,
            )
            val typedDecoded = SessionCodec(sessionId()).decode(typedFrame, Channel.CONTROL)
            assertEquals(version, (typedDecoded.payload as SessionHello).sync_rounds_version)

            val payloadFrame = SessionCodec(sessionId()).encodePayload(
                MessageType.MESSAGE_TYPE_SESSION_HELLO,
                hello.encode(),
            )
            val payloadDecoded = SessionCodec(sessionId()).decode(payloadFrame, Channel.CONTROL)
            assertEquals(version, (payloadDecoded.payload as SessionHello).sync_rounds_version)
        }

        val basePayload = sessionHello(port = 0, syncVersion = 1).encode()
        val duplicateCapability = basePayload + byteArrayOf(
            0x30, 0x00, // sync_rounds_version = 0
            0x30, 0x01, // duplicate sync_rounds_version = 1
        )
        assertMalformedPayload {
            SessionCodec(sessionId()).decode(
                rawFrame(MessageType.MESSAGE_TYPE_SESSION_HELLO, duplicateCapability),
            )
        }

        val overflowingCapability = basePayload + byteArrayOf(
            0x30, 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x10,
        ) // sync_rounds_version = 2^32, outside uint32.
        assertInvalidField("session_capability") {
            SessionCodec(sessionId()).decode(
                rawFrame(MessageType.MESSAGE_TYPE_SESSION_HELLO, overflowingCapability),
            )
        }
    }

    @Test
    fun sessionCloseAcceptsReasonsOneThroughFiveAndRejectsValuesOutsideRange() {
        for (reason in 1..5) {
            assertRoundTrip(
                type = MessageType.MESSAGE_TYPE_SESSION_CLOSE,
                payload = SessionClose(reason = reason),
                expected = reason.toLong(),
            ) { decoded ->
                assertEquals(reason, (decoded as SessionClose).reason)
            }
        }

        for (reason in listOf(0, 6)) {
            assertInvalidField("reason") {
                SessionCodec(sessionId()).encode(
                    MessageType.MESSAGE_TYPE_SESSION_CLOSE,
                    SessionClose(reason = reason),
                )
            }
            assertInvalidField("reason") {
                SessionCodec(sessionId()).encodePayload(
                    MessageType.MESSAGE_TYPE_SESSION_CLOSE,
                    SessionClose(reason = reason).encode(),
                )
            }
            assertInvalidField("reason") {
                SessionCodec(sessionId()).decode(
                    rawFrame(MessageType.MESSAGE_TYPE_SESSION_CLOSE, SessionClose(reason = reason).encode()),
                )
            }
        }
    }

    private fun assertRoundTrip(
        type: MessageType,
        payload: Message<*, *>,
        expected: Long,
        assertValue: (Message<*, *>) -> Unit,
    ) {
        val sessionId = sessionId()
        val typedFrame = SessionCodec(sessionId).encode(type, payload)
        val typedDecoded = SessionCodec(sessionId).decode(typedFrame, Channel.CONTROL)
        assertEquals(type, typedDecoded.messageType)
        assertEquals(1L, typedDecoded.messageId)
        assertValue(typedDecoded.payload)

        val payloadBytes = payload.encode()
        val payloadFrame = SessionCodec(sessionId).encodePayload(type, payloadBytes)
        val payloadDecoded = SessionCodec(sessionId).decode(payloadFrame, Channel.CONTROL)
        assertEquals(type, payloadDecoded.messageType)
        assertEquals(1L, payloadDecoded.messageId)
        assertValue(payloadDecoded.payload)

        // The expected value is also kept as raw Long bits for uint64 cases above 2^63.
        assertEquals(expected, valueOf(payloadDecoded.payload))
        typedFrame.fill(0)
        payloadFrame.fill(0)
        payloadBytes.fill(0)
        sessionId.fill(0)
    }

    private fun valueOf(payload: Message<*, *>): Long = when (payload) {
        is SessionPing -> payload.nonce
        is SessionPong -> payload.nonce
        is SessionHello -> payload.reconnect_port.toLong()
        is SessionClose -> payload.reason.toLong()
        else -> throw AssertionError("Unexpected session control payload")
    }

    private fun sessionHello(
        port: Int,
        syncVersion: Int = 0,
        syncRoundsVersion: Int = 0,
    ): SessionHello = SessionHello(
        session_version = 1,
        device_id = ByteString.of(*ByteArray(32) { 0x4b }),
        reconnect_port = port,
        synthetic_key_transfer_version = 0,
        sync_version = syncVersion,
        sync_rounds_version = syncRoundsVersion,
    )

    private fun rawFrame(type: MessageType, payload: ByteArray): ByteArray {
        val session = sessionId()
        return try {
            Envelope(
                protocol_version = ProtocolLimits.VERSION,
                session_id = ByteString.of(*session),
                message_id = 1L,
                message_type = type,
                payload = ByteString.of(*payload),
            ).encode()
        } finally {
            session.fill(0)
        }
    }

    private fun assertInvalidField(field: String, block: () -> Unit) {
        try {
            block()
        } catch (error: ProtocolException) {
            assertEquals(ProtocolErrorCode.INVALID_FIELD, error.code)
            assertEquals(field, error.fieldName)
            return
        }
        throw AssertionError("Expected invalid session control field $field")
    }

    private fun assertMalformedPayload(block: () -> Unit) {
        try {
            block()
        } catch (error: ProtocolException) {
            assertEquals(ProtocolErrorCode.MALFORMED_PAYLOAD, error.code)
            return
        }
        throw AssertionError("Expected malformed session hello payload")
    }

    private fun sessionId(): ByteArray = ByteArray(SESSION_ID_SIZE) { 0x5a }

    companion object {
        private const val SESSION_ID_SIZE = 16
        private val NONCES = listOf(
            1L,
            65_535L,
            65_536L,
            0x4b50544cL,
            Long.MAX_VALUE,
            Long.MIN_VALUE,
            -1L,
        )
    }
}
