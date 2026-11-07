package org.kryptopass.core.protocol

import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.protocol.v1.Envelope
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.PairingHello
import org.kryptopass.protocol.v1.PairingInvite
import org.kryptopass.protocol.v1.SyncHead
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncManifest

class ProtocolContractTest {
    @Test
    fun sessionCodecRejectsReplayAndReorderingWithoutConsumingExpectedId() {
        val sender = SessionCodec(SESSION_ID)
        val receiver = SessionCodec(SESSION_ID)
        val first = sender.encode(MessageType.MESSAGE_TYPE_PAIRING_HELLO, hello(1))
        val second = sender.encode(MessageType.MESSAGE_TYPE_PAIRING_HELLO, hello(2))

        expectProtocolError(ProtocolErrorCode.OUT_OF_ORDER) { receiver.decode(second) }
        assertEquals(1L, receiver.decode(first, Channel.CONTROL).messageId)
        expectProtocolError(ProtocolErrorCode.REPLAY) { receiver.decode(first) }
        assertEquals(2L, receiver.decode(second).messageId)
    }

    @Test
    fun versionSessionIdUnsignedMessageIdAndWrongChannelAreValidatedBeforeAdvance() {
        val codec = SessionCodec(SESSION_ID)
        val validPayload = PairingHello.ADAPTER.encode(hello(3))

        expectProtocolError(ProtocolErrorCode.UNSUPPORTED_VERSION) {
            codec.decode(envelope(messageId = 1L, version = 2, payload = validPayload))
        }
        expectProtocolError(ProtocolErrorCode.SESSION_MISMATCH) {
            codec.decode(envelope(messageId = 1L, sessionId = ByteArray(16) { 0x33 }, payload = validPayload))
        }
        expectProtocolError(ProtocolErrorCode.INVALID_MESSAGE_ID) {
            codec.decode(envelope(messageId = 0L, payload = validPayload))
        }
        expectProtocolError(ProtocolErrorCode.OUT_OF_ORDER) {
            codec.decode(envelope(messageId = -1L, payload = validPayload))
        }

        val dataCodec = SessionCodec(SESSION_ID)
        val dataFrame = dataCodec.encode(MessageType.MESSAGE_TYPE_SYNC_CHUNK, validChunk())
        expectProtocolError(ProtocolErrorCode.WRONG_CHANNEL) { SessionCodec(SESSION_ID).decode(dataFrame, Channel.CONTROL) }
        assertEquals(1L, SessionCodec(SESSION_ID).decode(dataFrame, Channel.DATA).messageId)

        val accepted = codec.decode(envelope(messageId = 1L, payload = validPayload))
        assertEquals(1L, accepted.messageId)
        assertEquals(Channel.CONTROL, accepted.channel)
    }

    @Test
    fun unknownWireEnumValuesAreRejectedWithoutConsumingTheSessionSequence() {
        val codec = SessionCodec(SESSION_ID)
        val abortWithUnknownCode = byteArrayOf(0x08, 0x63) // PairingAbort.code = 99.
        val ackWithUnknownStatus = byteArrayOf(
            0x0a, 0x10,
            *idBytes(31),
            0x10, 0x63, // SyncAck.status = 99.
        )

        expectProtocolError(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE) {
            codec.decode(rawEnvelope(messageType = 99, payload = PairingHello.ADAPTER.encode(hello(8))))
        }
        expectProtocolError(ProtocolErrorCode.INVALID_FIELD) {
            codec.decode(rawEnvelope(messageType = MessageType.MESSAGE_TYPE_PAIRING_ABORT.value, payload = abortWithUnknownCode))
        }
        expectProtocolError(ProtocolErrorCode.INVALID_FIELD) {
            codec.decode(rawEnvelope(messageType = MessageType.MESSAGE_TYPE_SYNC_ACK.value, payload = ackWithUnknownStatus))
        }

        // Failed enum preflight must leave the first valid message ID available.
        assertEquals(1L, codec.decode(envelope(messageId = 1L, payload = PairingHello.ADAPTER.encode(hello(9)))).messageId)
    }

    @Test
    fun malformedOversizedAndPayloadLimitFramesFailBeforeCursorAdvance() {
        val codec = SessionCodec(SESSION_ID)
        expectProtocolError(ProtocolErrorCode.MALFORMED_ENVELOPE) { codec.decode(byteArrayOf(0x0a, 0x80.toByte())) }
        expectProtocolError(ProtocolErrorCode.FRAME_TOO_LARGE) {
            codec.decode(ByteArray(ProtocolLimits.MAX_FRAME_SIZE + 1))
        }
        expectProtocolError(ProtocolErrorCode.PAYLOAD_TOO_LARGE) {
            codec.encodePayload(MessageType.MESSAGE_TYPE_PAIRING_HELLO, ByteArray(ProtocolLimits.MAX_PAYLOAD_SIZE + 1))
        }
        expectProtocolError(ProtocolErrorCode.INVALID_FIELD) {
            codec.encode(MessageType.MESSAGE_TYPE_SYNC_CHUNK, oversizedChunk())
        }

        val oversizedWirePayload = SyncChunk.ADAPTER.encode(oversizedChunk())
        expectProtocolError(ProtocolErrorCode.LIMIT_EXCEEDED) {
            codec.decode(envelope(messageId = 1L, type = MessageType.MESSAGE_TYPE_SYNC_CHUNK, payload = oversizedWirePayload), Channel.DATA)
        }

        assertEquals(1L, codec.decode(envelope(messageId = 1L, payload = PairingHello.ADAPTER.encode(hello(4)))).messageId)
    }

    @Test
    fun negativeProtobufLengthsAndDeepGroupsBecomeTypedFailuresWithoutAdvancing() {
        val sessionCodec = SessionCodec(SESSION_ID)
        val negativeLength = byteArrayOf(0x12) + ByteArray(10) { 0xff.toByte() }.also { it[9] = 0x01 }
        expectProtocolFailure { sessionCodec.decode(negativeLength) }

        val invalidPayload = byteArrayOf(0x0a) + ByteArray(10) { 0xff.toByte() }.also { it[9] = 0x01 }
        expectProtocolFailure {
            sessionCodec.decode(
                envelope(
                    messageId = 1L,
                    type = MessageType.MESSAGE_TYPE_PAIRING_HELLO,
                    payload = invalidPayload,
                ),
            )
        }

        val nestedGroups = ByteArray(202).also { groups ->
            repeat(101) { groups[it] = 0x53 }
            repeat(101) { groups[101 + it] = 0x54 }
        }
        expectProtocolFailure {
            sessionCodec.decode(
                envelope(
                    messageId = 1L,
                    type = MessageType.MESSAGE_TYPE_PAIRING_HELLO,
                    payload = nestedGroups,
                ),
            )
        }

        assertEquals(1L, sessionCodec.decode(envelope(messageId = 1L, payload = PairingHello.ADAPTER.encode(hello(6)))).messageId)
    }

    @Test
    fun repeatedFieldAndUnsignedCounterLimitsAreEnforcedOnTypedMessages() {
        val codec = SessionCodec(SESSION_ID)
        val heads = (0..ProtocolLimits.MAX_MANIFEST_HEADS).map { index ->
            SyncHead(
                record_kind = 1,
                record_id = ByteString.of(*idBytes(index + 1)),
                version_id = ByteString.of(*idBytes(index + 1000)),
                object_hash = ByteString.of(*ByteArray(32) { (it + index).toByte() }),
            )
        }
        val tooManyHeads = SyncManifest(
            snapshot_id = ByteString.of(*idBytes(90)),
            heads = heads,
        )
        expectProtocolError(ProtocolErrorCode.LIMIT_EXCEEDED) {
            codec.encode(MessageType.MESSAGE_TYPE_SYNC_MANIFEST, tooManyHeads)
        }

        val negativeAsUnsigned = org.kryptopass.protocol.v1.SyncHello(
            device_id = ByteString.of(*idBytes(92, 32)),
            known_object_count = -1L,
            keys = listOf(ByteString.of(*idBytes(93, 20))),
        )
        expectProtocolError(ProtocolErrorCode.INVALID_FIELD) {
            codec.encode(MessageType.MESSAGE_TYPE_SYNC_HELLO, negativeAsUnsigned)
        }
        val firstValid = codec.encode(MessageType.MESSAGE_TYPE_PAIRING_HELLO, hello(5))
        assertEquals(1L, Envelope.ADAPTER.decode(firstValid).message_id)
    }

    @Test
    fun bootstrapInvitationIsOutOfBandAndItsWrapperRedactsBearerToken() {
        val inviteId = idBytes(7)
        val token = ByteArray(32) { (it + 31).toByte() }
        val invitation = PairingInvitation.create(inviteId, token, 1_800_000_123_456uL)
        val qr = invitation.toQrBytes()
        val wireInvite = PairingInvite.ADAPTER.decode(qr)
        assertEquals(1, wireInvite.protocol_version)
        assertEquals(32, wireInvite.single_use_token.size)
        assertFalse(invitation.toString().contains(token.toHex()))
        assertFalse(invitation.tokenHash().toString().contains(token.toHex()))

        expectProtocolError(ProtocolErrorCode.OUT_OF_BAND_MESSAGE) {
            SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_PAIRING_INVITE, wireInvite)
        }
        val decoded = PairingInvitation.fromQrBytes(qr)
        assertTrue(decoded.inviteId().contentEquals(inviteId))
        assertTrue(decoded.tokenHash().copyBytes().contentEquals(invitation.tokenHash().copyBytes()))

        val wrongVersion = PairingInvite(
            invite_id = ByteString.of(*inviteId),
            single_use_token = ByteString.of(*token),
            expires_at_unix_ms = 1_800_000_123_456L,
            protocol_version = 2,
        )
        expectProtocolError(ProtocolErrorCode.UNSUPPORTED_VERSION) {
            PairingInvitation.fromQrBytes(PairingInvite.ADAPTER.encode(wrongVersion))
        }
        expectProtocolError(ProtocolErrorCode.FRAME_TOO_LARGE) {
            PairingInvitation.fromQrBytes(ByteArray(ProtocolLimits.MAX_PAIRING_INVITE_SIZE + 1))
        }
        invitation.close()
        decoded.close()
    }

    @Test
    fun qrInvitationRoundTripsMaximumUnsignedExpiry() {
        val invitation = PairingInvitation.create(idBytes(22), ByteArray(32) { (it + 1).toByte() }, ULong.MAX_VALUE)
        val decoded = PairingInvitation.fromQrBytes(invitation.toQrBytes())
        try {
            assertEquals(ULong.MAX_VALUE, decoded.expiresAtUnixMs)
        } finally {
            decoded.close()
            invitation.close()
        }
    }

    @Test
    fun defaultPairingBackendRemainsUnavailableUntilReviewedNoiseAdapterExists() {
        assertEquals(PairingBackendAvailability.UNAVAILABLE, PairingBackends.default.availability)
        assertTrue(PairingBackends.default.unavailableReason.orEmpty().isNotBlank())
    }

    private fun hello(value: Int): PairingHello =
        PairingHello(invite_id = ByteString.of(*idBytes(value)))

    private fun validChunk(): SyncChunk = SyncChunk(
        transfer_id = ByteString.of(*idBytes(9)),
        chunk_index = 0,
        chunk_count = 1,
        total_size = 2L,
        sha256_digest = ByteString.of(*ByteArray(32) { it.toByte() }),
        data_ = ByteString.of(0x11, 0x22),
    )

    private fun oversizedChunk(): SyncChunk = validChunk().copy(
        total_size = (ProtocolLimits.MAX_FRAGMENT_SIZE + 1).toLong(),
        data_ = ByteString.of(*ByteArray(ProtocolLimits.MAX_FRAGMENT_SIZE + 1) { 0x41 }),
    )

    private fun envelope(
        messageId: Long,
        version: Int = ProtocolLimits.VERSION,
        sessionId: ByteArray = SESSION_ID,
        type: MessageType = MessageType.MESSAGE_TYPE_PAIRING_HELLO,
        payload: ByteArray,
    ): ByteArray = Envelope(
        protocol_version = version,
        session_id = ByteString.of(*sessionId),
        message_id = messageId,
        message_type = type,
        payload = ByteString.of(*payload),
    ).encode()

    /** Encodes an Envelope with an arbitrary raw enum value (including unknown values). */
    private fun rawEnvelope(messageType: Int, payload: ByteArray): ByteArray =
        byteArrayOf(0x08, ProtocolLimits.VERSION.toByte(), 0x12, SESSION_ID.size.toByte()) +
            SESSION_ID +
            byteArrayOf(0x18, 0x01, 0x20) +
            encodeVarint(messageType) +
            byteArrayOf(0x2a) +
            encodeVarint(payload.size) +
            payload

    private fun encodeVarint(value: Int): ByteArray {
        require(value >= 0)
        var remaining = value
        val encoded = ArrayList<Byte>()
        while (remaining >= 0x80) {
            encoded += ((remaining and 0x7f) or 0x80).toByte()
            remaining = remaining ushr 7
        }
        encoded += remaining.toByte()
        return encoded.toByteArray()
    }

    private fun idBytes(seed: Int, size: Int = 16): ByteArray = ByteArray(size) { index ->
        ((seed + index) and 0xff).let { if (it == 0) 1 else it.toByte() }
    }

    private fun expectProtocolError(code: ProtocolErrorCode, block: () -> Unit) {
        try {
            block()
        } catch (error: ProtocolException) {
            assertEquals(code, error.code)
            return
        }
        throw AssertionError("Expected protocol error $code")
    }

    private fun expectProtocolFailure(block: () -> Unit) {
        try {
            block()
        } catch (_: ProtocolException) {
            return
        }
        throw AssertionError("Expected malformed protobuf to produce a typed protocol error")
    }

    companion object {
        private val SESSION_ID = ByteArray(16) { (it + 1).toByte() }
    }
}
