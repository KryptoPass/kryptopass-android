package org.kryptopass.core.protocol

import com.squareup.wire.FieldEncoding
import com.squareup.wire.Message
import com.squareup.wire.ProtoReader
import okio.Buffer
import okio.ByteString
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.AckStatus
import org.kryptopass.protocol.v1.ApprovalCancel
import org.kryptopass.protocol.v1.ApprovalRequest
import org.kryptopass.protocol.v1.ApprovalResponse
import org.kryptopass.protocol.v1.Envelope
import org.kryptopass.protocol.v1.KeyTransferAbort
import org.kryptopass.protocol.v1.KeyTransferChunk
import org.kryptopass.protocol.v1.KeyTransferComplete
import org.kryptopass.protocol.v1.KeyTransferOffer
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.NoiseHandshake
import org.kryptopass.protocol.v1.PairingAbort
import org.kryptopass.protocol.v1.PairingComplete
import org.kryptopass.protocol.v1.PairingConfirmation
import org.kryptopass.protocol.v1.PairingHello
import org.kryptopass.protocol.v1.PairingIdentity
import org.kryptopass.protocol.v1.PairingInvite
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncCommit
import org.kryptopass.protocol.v1.SyncHead
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest
import org.kryptopass.protocol.v1.SyncWanted
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyReceipt
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SessionClose
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.protocol.v1.SessionPing
import org.kryptopass.protocol.v1.SessionPong
import org.kryptopass.protocol.v1.VaultKeys

/** A message that passed envelope, channel, sequence, preflight, and field validation. */
class DecodedMessage internal constructor(
    val messageId: Long,
    val messageType: MessageType,
    val channel: Channel,
    /** Generated Wire message. Avoid logging generated messages; their `toString()` is not redacted. */
    val payload: Message<*, *>,
) {
    override fun toString(): String =
        "DecodedMessage(messageId=$messageId, messageType=$messageType, channel=$channel, payload=[redacted])"
}

/**
 * Session-scoped Protocol Buffers codec. Create one instance per peer direction
 * and session; it is safe to share between threads. IDs are unsigned 64-bit
 * values represented as raw `Long` bits and must be consumed without gaps.
 */
class SessionCodec(sessionId: ByteArray) {
    private val sessionId = sessionId.copyOf()
    private var nextSendId: Long? = 1L
    private var nextReceiveId: Long? = 1L

    /** Returns a defensive copy of the configured session identifier. */
    fun sessionId(): ByteArray = synchronized(this) { sessionId.copyOf() }

    /** Validates, serializes, and envelopes a generated Wire message. */
    fun encode(type: MessageType, payload: Message<*, *>): ByteArray = synchronized(this) {
        validateSessionId()
        val messageId = nextSendId ?: fail(ProtocolErrorCode.SEQUENCE_EXHAUSTED)
        if (type == MessageType.MESSAGE_TYPE_UNSPECIFIED) {
            fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
        }
        if (type == MessageType.MESSAGE_TYPE_PAIRING_INVITE) {
            fail(ProtocolErrorCode.OUT_OF_BAND_MESSAGE)
        }
        validatePayloadType(type, payload)
        validatePayload(type, payload)
        val payloadBytes = payload.encode()
        if (payloadBytes.size > ProtocolLimits.MAX_PAYLOAD_SIZE) {
            fail(ProtocolErrorCode.PAYLOAD_TOO_LARGE)
        }
        preflightPayload(type, payloadBytes)
        val frame = encodeEnvelope(type, messageId, payloadBytes)
        nextSendId = nextAfter(messageId)
        frame
    }

    /**
     * Encodes already serialized payload bytes after running the same validation
     * as the typed API. This is useful to protocol layers that already hold a
     * Wire-encoded payload; it does not permit malformed payloads onto the wire.
     */
    fun encodePayload(type: MessageType, payloadBytes: ByteArray): ByteArray = synchronized(this) {
        validateSessionId()
        val messageId = nextSendId ?: fail(ProtocolErrorCode.SEQUENCE_EXHAUSTED)
        if (type == MessageType.MESSAGE_TYPE_UNSPECIFIED) {
            fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
        }
        if (type == MessageType.MESSAGE_TYPE_PAIRING_INVITE) {
            fail(ProtocolErrorCode.OUT_OF_BAND_MESSAGE)
        }
        if (payloadBytes.size > ProtocolLimits.MAX_PAYLOAD_SIZE) {
            fail(ProtocolErrorCode.PAYLOAD_TOO_LARGE)
        }
        val payloadSnapshot = payloadBytes.copyOf()
        try {
            preflightPayload(type, payloadSnapshot)
            val decodedPayload = decodePayload(type, payloadSnapshot)
            validatePayload(type, decodedPayload)
            val frame = encodeEnvelope(type, messageId, payloadSnapshot)
            nextSendId = nextAfter(messageId)
            frame
        } finally {
            payloadSnapshot.fill(0)
        }
    }

    /** Decodes a frame when its transport lane is not separately available. */
    fun decode(frame: ByteArray): DecodedMessage = decodeInner(frame, null)

    /** Decodes one frame and checks its declared logical transport lane. */
    fun decode(frame: ByteArray, receivedChannel: Channel): DecodedMessage = decodeInner(frame, receivedChannel)

    private fun decodeInner(frame: ByteArray, receivedChannel: Channel?): DecodedMessage = synchronized(this) {
        validateSessionId()
        if (frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
            fail(ProtocolErrorCode.FRAME_TOO_LARGE)
        }
        val frameSnapshot = frame.copyOf()
        try {
            val rawType = preflightEnvelope(frameSnapshot)
            val envelope = try {
                Envelope.ADAPTER.decode(frameSnapshot)
            } catch (_: Exception) {
                fail(ProtocolErrorCode.MALFORMED_ENVELOPE)
            }
            if (envelope.protocol_version != ProtocolLimits.VERSION) {
                fail(ProtocolErrorCode.UNSUPPORTED_VERSION)
            }
            val actualSession = envelope.session_id.toByteArray()
            if (actualSession.size != SESSION_ID_SIZE || actualSession.all { it == 0.toByte() }) {
                fail(ProtocolErrorCode.INVALID_SESSION_ID)
            }
            if (!actualSession.contentEquals(sessionId)) {
                fail(ProtocolErrorCode.SESSION_MISMATCH)
            }
            val messageId = envelope.message_id
            if (messageId == 0L) fail(ProtocolErrorCode.INVALID_MESSAGE_ID)
            val expectedId = nextReceiveId ?: fail(ProtocolErrorCode.SEQUENCE_EXHAUSTED)
            if (messageId != expectedId) {
                if (compareUnsigned(messageId, expectedId) < 0) {
                    fail(ProtocolErrorCode.REPLAY)
                } else {
                    fail(ProtocolErrorCode.OUT_OF_ORDER)
                }
            }
            val type = MessageType.fromValue(rawType) ?: fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
            if (type == MessageType.MESSAGE_TYPE_UNSPECIFIED) {
                fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
            }
            if (type == MessageType.MESSAGE_TYPE_PAIRING_INVITE) {
                fail(ProtocolErrorCode.OUT_OF_BAND_MESSAGE)
            }
            val channel = channelForType(type)
            if (receivedChannel != null && receivedChannel != channel) {
                fail(ProtocolErrorCode.WRONG_CHANNEL)
            }
            val payloadBytes = envelope.payload.toByteArray()
            if (payloadBytes.size > ProtocolLimits.MAX_PAYLOAD_SIZE) {
                fail(ProtocolErrorCode.PAYLOAD_TOO_LARGE)
            }
            preflightPayload(type, payloadBytes)
            val payload = decodePayload(type, payloadBytes)
            validatePayload(type, payload)
            nextReceiveId = nextAfter(messageId)
            DecodedMessage(messageId, type, channel, payload)
        } finally {
            frameSnapshot.fill(0)
        }
    }

    private fun encodeEnvelope(type: MessageType, messageId: Long, payloadBytes: ByteArray): ByteArray {
        val envelope = Envelope(
            protocol_version = ProtocolLimits.VERSION,
            session_id = ByteString.of(*sessionId),
            message_id = messageId,
            message_type = type,
            payload = ByteString.of(*payloadBytes),
        )
        val frame = Envelope.ADAPTER.encode(envelope)
        if (frame.size > ProtocolLimits.MAX_FRAME_SIZE) fail(ProtocolErrorCode.FRAME_TOO_LARGE)
        return frame
    }

    private fun validateSessionId() {
        if (sessionId.size != SESSION_ID_SIZE || sessionId.all { it == 0.toByte() }) {
            fail(ProtocolErrorCode.INVALID_SESSION_ID)
        }
    }

    private fun preflightEnvelope(frame: ByteArray): Int {
        val reader = ProtoReader(Buffer().write(frame))
        val token = try {
            reader.beginMessage()
        } catch (_: Exception) {
            fail(ProtocolErrorCode.MALFORMED_ENVELOPE)
        }
        var messageType: Int? = null
        try {
            while (true) {
                val tag = reader.nextTag()
                if (tag == -1) break
                if (tag == ENVELOPE_MESSAGE_TYPE_TAG) {
                    if (reader.peekFieldEncoding() != FieldEncoding.VARINT) {
                        fail(ProtocolErrorCode.MALFORMED_ENVELOPE)
                    }
                    val value = reader.readVarint32()
                    val parsed = MessageType.fromValue(value)
                        ?: fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
                    if (parsed == MessageType.MESSAGE_TYPE_UNSPECIFIED) {
                        fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
                    }
                    messageType = value
                } else {
                    reader.skip()
                }
            }
            reader.endMessageAndGetUnknownFields(token)
        } catch (error: ProtocolException) {
            throw error
        } catch (_: Exception) {
            fail(ProtocolErrorCode.MALFORMED_ENVELOPE)
        }
        return messageType ?: fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
    }

    /** Count repeated fields and inspect large byte fields without materializing values. */
    private fun preflightPayload(type: MessageType, payload: ByteArray) {
        val repeatedTagAndLimit = when (type) {
            MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> 2 to ProtocolLimits.MAX_MANIFEST_HEADS
            MessageType.MESSAGE_TYPE_SYNC_REQUEST -> 2 to ProtocolLimits.MAX_REQUESTED_REVISIONS
            MessageType.MESSAGE_TYPE_VAULT_KEYS -> 1 to MAX_VAULT_KEYS
            else -> null
        }
        val isChunk = type == MessageType.MESSAGE_TYPE_SYNC_CHUNK ||
            type == MessageType.MESSAGE_TYPE_KEY_TRANSFER_CHUNK ||
            type == MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK
        val reader = ProtoReader(Buffer().write(payload))
        val token = try {
            reader.beginMessage()
        } catch (_: Exception) {
            fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
        }
        var repeatedCount = 0
        val capabilitiesSeen = BooleanArray(5)
        try {
            while (true) {
                val tag = reader.nextTag()
                if (tag == -1) break
                val encoding = reader.peekFieldEncoding()
                val sessionField = when (type) {
                    MessageType.MESSAGE_TYPE_SESSION_HELLO -> when (tag) {
                        1 -> SESSION_HELLO_VERSION_FIELD
                        2 -> SESSION_HELLO_DEVICE_ID_FIELD
                        3 -> SESSION_HELLO_RECONNECT_PORT_FIELD
                        in 4..8 -> SESSION_CAPABILITY_FIELD
                        else -> null
                    }
                    MessageType.MESSAGE_TYPE_SESSION_PING,
                    MessageType.MESSAGE_TYPE_SESSION_PONG -> if (tag == 1) SESSION_NONCE_FIELD else null
                    MessageType.MESSAGE_TYPE_SESSION_CLOSE -> if (tag == 1) SESSION_CLOSE_REASON_FIELD else null
                    else -> null
                }
                if (sessionField != null) {
                    when (sessionField) {
                        SESSION_HELLO_VERSION_FIELD -> {
                            if (encoding != FieldEncoding.VARINT) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
                            if (reader.readVarint64() != SESSION_VERSION.toLong()) {
                                fail(ProtocolErrorCode.INVALID_FIELD, "session_version")
                            }
                        }
                        SESSION_HELLO_DEVICE_ID_FIELD -> {
                            if (encoding != FieldEncoding.LENGTH_DELIMITED) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
                            if (reader.nextFieldMinLengthInBytes() != DEVICE_ID_SIZE.toLong()) {
                                fail(ProtocolErrorCode.INVALID_FIELD, "device_id")
                            }
                            reader.skip()
                        }
                        SESSION_HELLO_RECONNECT_PORT_FIELD -> {
                            if (encoding != FieldEncoding.VARINT) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
                            val port = reader.readVarint64()
                            if (port !in 0L..MAX_RECONNECT_PORT.toLong()) {
                                fail(ProtocolErrorCode.INVALID_FIELD, "reconnect_port")
                            }
                        }
                        SESSION_CAPABILITY_FIELD -> {
                            if (encoding != FieldEncoding.VARINT || capabilitiesSeen[tag - 4]) {
                                fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
                            }
                            capabilitiesSeen[tag - 4] = true
                            val capabilityMax = if (tag == VAULT_KEYS_VERSION_TAG || tag == APPROVAL_VERSION_TAG) 1L else 0xffff_ffffL
                            if (reader.readVarint64() !in 0L..capabilityMax) {
                                fail(ProtocolErrorCode.INVALID_FIELD, "session_capability")
                            }
                        }
                        SESSION_NONCE_FIELD -> {
                            if (encoding != FieldEncoding.VARINT) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
                            if (reader.readVarint64() == 0L) fail(ProtocolErrorCode.INVALID_FIELD, "nonce")
                        }
                        SESSION_CLOSE_REASON_FIELD -> {
                            if (encoding != FieldEncoding.VARINT) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
                            val reason = reader.readVarint64()
                            if (reason !in SESSION_CLOSE_REASON_USER..SESSION_CLOSE_REASON_PROTOCOL_ERROR) {
                                fail(ProtocolErrorCode.INVALID_FIELD, "reason")
                            }
                        }
                    }
                    continue
                }
                if (type == MessageType.MESSAGE_TYPE_PAIRING_ABORT && tag == 1 ||
                    (type == MessageType.MESSAGE_TYPE_KEY_TRANSFER_ABORT ||
                        type == MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT) && tag == 2
                ) {
                    validateEnumField(reader, encoding, AbortCode::class.java) { raw ->
                        AbortCode.fromValue(raw)?.takeIf { it != AbortCode.ABORT_CODE_UNSPECIFIED } != null
                    }
                    continue
                }
                if (type == MessageType.MESSAGE_TYPE_SYNC_ACK && tag == 2) {
                    validateEnumField(reader, encoding, AckStatus::class.java) { raw ->
                        AckStatus.fromValue(raw)?.takeIf { it != AckStatus.ACK_STATUS_UNSPECIFIED } != null
                    }
                    continue
                }
                if (repeatedTagAndLimit?.first == tag && encoding == FieldEncoding.LENGTH_DELIMITED) {
                    repeatedCount++
                    if (repeatedCount > repeatedTagAndLimit.second) {
                        fail(ProtocolErrorCode.LIMIT_EXCEEDED)
                    }
                    val fieldSize = reader.nextFieldMinLengthInBytes()
                    if (type == MessageType.MESSAGE_TYPE_VAULT_KEYS && fieldSize != 20L && fieldSize != 32L) {
                        fail(ProtocolErrorCode.INVALID_FIELD, "openpgp_fingerprints")
                    }
                }
                if (isChunk && tag == CHUNK_DATA_TAG && encoding == FieldEncoding.LENGTH_DELIMITED) {
                    if (reader.nextFieldMinLengthInBytes() > ProtocolLimits.MAX_FRAGMENT_SIZE) {
                        fail(ProtocolErrorCode.LIMIT_EXCEEDED)
                    }
                }
                reader.skip()
            }
            reader.endMessageAndGetUnknownFields(token)
        } catch (error: ProtocolException) {
            throw error
        } catch (_: Exception) {
            fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
        }
    }

    private fun validateEnumField(
        reader: ProtoReader,
        encoding: FieldEncoding?,
        enumClass: Class<*>,
        isAllowed: (Int) -> Boolean,
    ) {
        if (encoding != FieldEncoding.VARINT) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
        val raw = reader.readVarint32()
        if (!isAllowed(raw)) fail(ProtocolErrorCode.INVALID_FIELD, enumClass.simpleName)
    }

    private fun decodePayload(type: MessageType, payload: ByteArray): Message<*, *> = try {
        when (type) {
            MessageType.MESSAGE_TYPE_PAIRING_HELLO -> PairingHello.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE -> NoiseHandshake.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_PAIRING_IDENTITY -> PairingIdentity.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION -> PairingConfirmation.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_PAIRING_COMPLETE -> PairingComplete.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_PAIRING_ABORT -> PairingAbort.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNC_HELLO -> SyncHello.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> SyncManifest.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNC_REQUEST -> SyncRequest.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNC_CHUNK -> SyncChunk.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNC_COMMIT -> SyncCommit.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNC_ACK -> SyncAck.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_OFFER -> KeyTransferOffer.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_CHUNK -> KeyTransferChunk.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_COMPLETE -> KeyTransferComplete.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_ABORT -> KeyTransferAbort.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER -> SyntheticKeyOffer.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION -> SyntheticKeyDecision.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK -> SyntheticKeyChunk.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE -> SyntheticKeyComplete.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT -> SyntheticKeyReceipt.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT -> SyntheticKeyAbort.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SESSION_HELLO -> SessionHello.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SESSION_PING -> SessionPing.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SESSION_PONG -> SessionPong.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_SESSION_CLOSE -> SessionClose.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_VAULT_KEYS -> VaultKeys.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_APPROVAL_REQUEST -> ApprovalRequest.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_APPROVAL_RESPONSE -> ApprovalResponse.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_APPROVAL_CANCEL -> ApprovalCancel.ADAPTER.decode(payload)
            MessageType.MESSAGE_TYPE_PAIRING_INVITE -> fail(ProtocolErrorCode.OUT_OF_BAND_MESSAGE)
            MessageType.MESSAGE_TYPE_UNSPECIFIED -> fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
        }
    } catch (error: ProtocolException) {
        throw error
    } catch (_: Exception) {
        fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
    }

    private fun validatePayloadType(type: MessageType, payload: Message<*, *>) {
        val matches = when (type) {
            MessageType.MESSAGE_TYPE_PAIRING_HELLO -> payload is PairingHello
            MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE -> payload is NoiseHandshake
            MessageType.MESSAGE_TYPE_PAIRING_IDENTITY -> payload is PairingIdentity
            MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION -> payload is PairingConfirmation
            MessageType.MESSAGE_TYPE_PAIRING_COMPLETE -> payload is PairingComplete
            MessageType.MESSAGE_TYPE_PAIRING_ABORT -> payload is PairingAbort
            MessageType.MESSAGE_TYPE_SYNC_HELLO -> payload is SyncHello
            MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> payload is SyncManifest
            MessageType.MESSAGE_TYPE_SYNC_REQUEST -> payload is SyncRequest
            MessageType.MESSAGE_TYPE_SYNC_CHUNK -> payload is SyncChunk
            MessageType.MESSAGE_TYPE_SYNC_COMMIT -> payload is SyncCommit
            MessageType.MESSAGE_TYPE_SYNC_ACK -> payload is SyncAck
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_OFFER -> payload is KeyTransferOffer
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_CHUNK -> payload is KeyTransferChunk
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_COMPLETE -> payload is KeyTransferComplete
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_ABORT -> payload is KeyTransferAbort
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER -> payload is SyntheticKeyOffer
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION -> payload is SyntheticKeyDecision
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK -> payload is SyntheticKeyChunk
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE -> payload is SyntheticKeyComplete
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT -> payload is SyntheticKeyReceipt
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT -> payload is SyntheticKeyAbort
            MessageType.MESSAGE_TYPE_SESSION_HELLO -> payload is SessionHello
            MessageType.MESSAGE_TYPE_SESSION_PING -> payload is SessionPing
            MessageType.MESSAGE_TYPE_SESSION_PONG -> payload is SessionPong
            MessageType.MESSAGE_TYPE_SESSION_CLOSE -> payload is SessionClose
            MessageType.MESSAGE_TYPE_VAULT_KEYS -> payload is VaultKeys
            MessageType.MESSAGE_TYPE_APPROVAL_REQUEST -> payload is ApprovalRequest
            MessageType.MESSAGE_TYPE_APPROVAL_RESPONSE -> payload is ApprovalResponse
            MessageType.MESSAGE_TYPE_APPROVAL_CANCEL -> payload is ApprovalCancel
            MessageType.MESSAGE_TYPE_PAIRING_INVITE -> false
            MessageType.MESSAGE_TYPE_UNSPECIFIED -> false
        }
        if (!matches) fail(ProtocolErrorCode.MALFORMED_PAYLOAD)
    }

    private fun validatePayload(type: MessageType, payload: Message<*, *>) {
        when (type) {
            MessageType.MESSAGE_TYPE_PAIRING_HELLO -> {
                val value = payload as PairingHello
                requireId(value.invite_id, ID_SIZE, "invite_id")
            }
            MessageType.MESSAGE_TYPE_NOISE_HANDSHAKE -> {
                val value = payload as NoiseHandshake
                if (value.step !in 1..3) fail(ProtocolErrorCode.INVALID_FIELD, "step")
                if (value.handshake_message.size == 0 || value.handshake_message.size > ProtocolLimits.MAX_PAYLOAD_SIZE) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "handshake_message")
                }
            }
            MessageType.MESSAGE_TYPE_PAIRING_IDENTITY -> {
                val value = payload as PairingIdentity
                requireId(value.device_id, 32, "device_id")
                requireLength(value.signing_public_key, 32, "signing_public_key")
                requireLength(value.transcript_hash, 32, "transcript_hash")
                requireLength(value.proof, 64, "proof")
            }
            MessageType.MESSAGE_TYPE_PAIRING_CONFIRMATION ->
                requireLength((payload as PairingConfirmation).transcript_hash, 32, "transcript_hash")
            MessageType.MESSAGE_TYPE_PAIRING_COMPLETE ->
                requireLength((payload as PairingComplete).transcript_hash, 32, "transcript_hash")
            MessageType.MESSAGE_TYPE_PAIRING_ABORT -> {
                val code = (payload as PairingAbort).code
                if (code == AbortCode.ABORT_CODE_UNSPECIFIED) fail(ProtocolErrorCode.INVALID_FIELD, "code")
            }
            MessageType.MESSAGE_TYPE_SYNC_HELLO -> {
                val value = payload as SyncHello
                requireId(value.device_id, 32, "device_id")
                if (value.keys.size !in 1..MAX_SYNC_KEYS || value.keys.any { it.size !in listOf(20, 32) }) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "keys")
                }
                if (unsignedGreaterThan(value.known_object_count, MAX_REVISION_COUNT)) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "known_object_count")
                }
            }
            MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> {
                val value = payload as SyncManifest
                requireId(value.snapshot_id, ID_SIZE, "snapshot_id")
                if (value.heads.size > ProtocolLimits.MAX_MANIFEST_HEADS) fail(ProtocolErrorCode.LIMIT_EXCEEDED)
                val seen = HashSet<Pair<ByteString, ByteString>>(value.heads.size)
                value.heads.forEach { head: SyncHead ->
                    requireId(head.record_id, ID_SIZE, "record_id")
                    // A deletion mark has no version.
                    if (head.version_id.size != 0) requireId(head.version_id, ID_SIZE, "version_id")
                    requireLength(head.object_hash, 32, "object_hash")
                    if (!seen.add(head.record_id to head.version_id)) {
                        fail(ProtocolErrorCode.INVALID_FIELD, "duplicate_manifest_head")
                    }
                }
            }
            MessageType.MESSAGE_TYPE_SYNC_REQUEST -> {
                val value = payload as SyncRequest
                requireId(value.snapshot_id, ID_SIZE, "snapshot_id")
                if (value.wanted.size > ProtocolLimits.MAX_REQUESTED_REVISIONS) fail(ProtocolErrorCode.LIMIT_EXCEEDED)
                val seen = HashSet<Pair<ByteString, ByteString>>(value.wanted.size)
                value.wanted.forEach { wanted: SyncWanted ->
                    requireId(wanted.record_id, ID_SIZE, "record_id")
                    if (wanted.version_id.size != 0) requireId(wanted.version_id, ID_SIZE, "version_id")
                    if (!seen.add(wanted.record_id to wanted.version_id)) {
                        fail(ProtocolErrorCode.INVALID_FIELD, "duplicate_wanted")
                    }
                }
            }
            MessageType.MESSAGE_TYPE_SYNC_CHUNK -> {
                val value = payload as SyncChunk
                validateChunk(
                    value.transfer_id,
                    value.chunk_index,
                    value.chunk_count,
                    value.total_size,
                    value.sha256_digest,
                    value.data_,
                )
            }
            MessageType.MESSAGE_TYPE_SYNC_COMMIT -> {
                val value = payload as SyncCommit
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                requireLength(value.sha256_digest, 32, "sha256_digest")
            }
            MessageType.MESSAGE_TYPE_SYNC_ACK -> {
                val value = payload as SyncAck
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                if (value.status == AckStatus.ACK_STATUS_UNSPECIFIED) fail(ProtocolErrorCode.INVALID_FIELD, "status")
            }
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_OFFER -> {
                val value = payload as KeyTransferOffer
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                requireFingerprint(value.openpgp_fingerprint)
                if (unsignedGreaterThan(value.total_size, ProtocolLimits.MAX_TRANSFER_SIZE.toLong()) || value.total_size == 0L) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "total_size")
                }
            }
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_CHUNK -> {
                val value = payload as KeyTransferChunk
                validateChunk(
                    value.transfer_id,
                    value.chunk_index,
                    value.chunk_count,
                    value.total_size,
                    value.sha256_digest,
                    value.data_,
                )
            }
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_COMPLETE -> {
                val value = payload as KeyTransferComplete
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                requireFingerprint(value.openpgp_fingerprint)
            }
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_ABORT -> {
                val value = payload as KeyTransferAbort
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                if (value.code == AbortCode.ABORT_CODE_UNSPECIFIED) fail(ProtocolErrorCode.INVALID_FIELD, "code")
            }
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER -> {
                val value = payload as SyntheticKeyOffer
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                requireLength(value.openpgp_fingerprint, 20, "openpgp_fingerprint")
                requireLength(value.sha256_digest, 32, "sha256_digest")
                if (value.total_size !in 1L..SYNTHETIC_MAX_SIZE) fail(ProtocolErrorCode.INVALID_FIELD, "total_size")
                if (value.encrypted_challenge.size !in 1..16 * 1024) fail(ProtocolErrorCode.INVALID_FIELD, "encrypted_challenge")
            }
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION ->
                requireId((payload as SyntheticKeyDecision).transfer_id, ID_SIZE, "transfer_id")
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK -> {
                val value = payload as SyntheticKeyChunk
                validateChunk(value.transfer_id, value.chunk_index, value.chunk_count, value.total_size,
                    value.sha256_digest, value.data_)
                if (value.total_size > SYNTHETIC_MAX_SIZE || value.data_.size > SYNTHETIC_CHUNK_SIZE ||
                    value.total_size > value.chunk_count.toLong() * SYNTHETIC_CHUNK_SIZE) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "total_size")
                }
            }
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE ->
                requireId((payload as SyntheticKeyComplete).transfer_id, ID_SIZE, "transfer_id")
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT -> {
                val value = payload as SyntheticKeyReceipt
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                requireLength(value.openpgp_fingerprint, 20, "openpgp_fingerprint")
                requireLength(value.challenge_sha256, 32, "challenge_sha256")
            }
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT -> {
                val value = payload as SyntheticKeyAbort
                requireId(value.transfer_id, ID_SIZE, "transfer_id")
                if (value.code == AbortCode.ABORT_CODE_UNSPECIFIED) fail(ProtocolErrorCode.INVALID_FIELD, "code")
            }
            MessageType.MESSAGE_TYPE_SESSION_HELLO -> {
                val value = payload as SessionHello
                if (value.session_version != SESSION_VERSION) fail(ProtocolErrorCode.INVALID_FIELD, "session_version")
                requireId(value.device_id, DEVICE_ID_SIZE, "device_id")
                if (value.reconnect_port !in 0..MAX_RECONNECT_PORT) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "reconnect_port")
                }
                if (value.vault_keys_version !in 0..1) fail(ProtocolErrorCode.INVALID_FIELD, "vault_keys_version")
                if (value.approval_version !in 0..1) fail(ProtocolErrorCode.INVALID_FIELD, "approval_version")
            }
            MessageType.MESSAGE_TYPE_VAULT_KEYS -> {
                val fingerprints = (payload as VaultKeys).openpgp_fingerprints
                if (fingerprints.size > MAX_VAULT_KEYS) fail(ProtocolErrorCode.LIMIT_EXCEEDED)
                val seen = HashSet<ByteString>()
                for (fingerprint in fingerprints) {
                    requireFingerprint(fingerprint)
                    if (allZero(fingerprint) || !seen.add(fingerprint)) {
                        fail(ProtocolErrorCode.INVALID_FIELD, "openpgp_fingerprints")
                    }
                }
            }
            MessageType.MESSAGE_TYPE_APPROVAL_REQUEST -> {
                val value = payload as ApprovalRequest
                requireId(value.request_id, ID_SIZE, "request_id")
                if (value.kind !in APPROVAL_KIND_CONFIRM..APPROVAL_KIND_PASSPHRASE) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "kind")
                }
                requireUtf8Max(value.key_info, MAX_APPROVAL_KEY_INFO, "key_info")
                requireUtf8Max(value.description, MAX_APPROVAL_DESCRIPTION, "description")
                requireUtf8Max(value.requester, MAX_APPROVAL_REQUESTER, "requester")
                requireUtf8Max(value.host_name, MAX_APPROVAL_HOST_NAME, "host_name")
                if (value.expires_in_millis !in 1..MAX_APPROVAL_EXPIRES_MILLIS) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "expires_in_millis")
                }
            }
            MessageType.MESSAGE_TYPE_APPROVAL_RESPONSE -> {
                val value = payload as ApprovalResponse
                requireId(value.request_id, ID_SIZE, "request_id")
                if (value.decision !in APPROVAL_DECISION_APPROVED..APPROVAL_DECISION_UNAVAILABLE) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "decision")
                }
                val passphraseSize = value.passphrase.size
                if (value.decision == APPROVAL_DECISION_PASSPHRASE) {
                    if (passphraseSize !in 1..MAX_APPROVAL_PASSPHRASE) fail(ProtocolErrorCode.INVALID_FIELD, "passphrase")
                } else if (passphraseSize != 0) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "passphrase")
                }
            }
            MessageType.MESSAGE_TYPE_APPROVAL_CANCEL ->
                requireId((payload as ApprovalCancel).request_id, ID_SIZE, "request_id")
            MessageType.MESSAGE_TYPE_SESSION_PING ->
                if ((payload as SessionPing).nonce == 0L) fail(ProtocolErrorCode.INVALID_FIELD, "nonce")
            MessageType.MESSAGE_TYPE_SESSION_PONG ->
                if ((payload as SessionPong).nonce == 0L) fail(ProtocolErrorCode.INVALID_FIELD, "nonce")
            MessageType.MESSAGE_TYPE_SESSION_CLOSE -> {
                val reason = (payload as SessionClose).reason.toLong()
                if (reason !in SESSION_CLOSE_REASON_USER..SESSION_CLOSE_REASON_PROTOCOL_ERROR) {
                    fail(ProtocolErrorCode.INVALID_FIELD, "reason")
                }
            }
            MessageType.MESSAGE_TYPE_PAIRING_INVITE -> fail(ProtocolErrorCode.OUT_OF_BAND_MESSAGE)
            MessageType.MESSAGE_TYPE_UNSPECIFIED -> fail(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
        }
    }

    private fun validateChunk(
        transferId: ByteString,
        chunkIndex: Int,
        chunkCount: Int,
        totalSize: Long,
        digest: ByteString,
        data: ByteString,
    ) {
        requireId(transferId, ID_SIZE, "transfer_id")
        if (chunkCount !in 1..ProtocolLimits.MAX_FRAGMENT_COUNT || chunkIndex < 0 || chunkIndex >= chunkCount) {
            fail(ProtocolErrorCode.INVALID_FIELD, "chunk_index")
        }
        requireLength(digest, 32, "sha256_digest")
        if (data.size == 0 || data.size > ProtocolLimits.MAX_FRAGMENT_SIZE) {
            fail(ProtocolErrorCode.INVALID_FIELD, "data")
        }
        if (totalSize <= 0L || unsignedGreaterThan(totalSize, ProtocolLimits.MAX_TRANSFER_SIZE.toLong())) {
            fail(ProtocolErrorCode.INVALID_FIELD, "total_size")
        }
        val total = totalSize.toInt()
        if (total < chunkCount || total > chunkCount * ProtocolLimits.MAX_FRAGMENT_SIZE || data.size > total) {
            fail(ProtocolErrorCode.INVALID_FIELD, "total_size")
        }
    }

    private fun requireUtf8Max(value: String, maxBytes: Int, field: String) {
        if (value.length > maxBytes || value.toByteArray(Charsets.UTF_8).size > maxBytes) {
            fail(ProtocolErrorCode.INVALID_FIELD, field)
        }
    }

    private fun requireFingerprint(value: ByteString) {
        if (value.size != 20 && value.size != 32) fail(ProtocolErrorCode.INVALID_FIELD, "openpgp_fingerprint")
    }

    private fun requireId(value: ByteString, expectedSize: Int, field: String) {
        requireLength(value, expectedSize, field)
        if (allZero(value)) fail(ProtocolErrorCode.INVALID_FIELD, field)
    }

    private fun requireLength(value: ByteString, expectedSize: Int, field: String) {
        if (value.size != expectedSize) fail(ProtocolErrorCode.INVALID_FIELD, field)
    }

    private fun allZero(value: ByteString): Boolean {
        for (index in 0 until value.size) if (value[index] != 0.toByte()) return false
        return true
    }

    private fun unsignedGreaterThan(value: Long, maximum: Long): Boolean =
        compareUnsigned(value, maximum) > 0

    private fun compareUnsigned(first: Long, second: Long): Int =
        (first xor Long.MIN_VALUE).compareTo(second xor Long.MIN_VALUE)

    private fun nextAfter(value: Long): Long? = if (value == -1L) null else value + 1L

    private fun fail(code: ProtocolErrorCode, field: String? = null): Nothing =
        throw ProtocolException(code, field)

    companion object {
        private const val SESSION_ID_SIZE = 16
        private const val ID_SIZE = 16
        private const val DEVICE_ID_SIZE = 32
        private const val SESSION_VERSION = 1
        private const val MAX_RECONNECT_PORT = 65_535
        private const val SESSION_CLOSE_REASON_USER = 1L
        private const val SESSION_CLOSE_REASON_PROTOCOL_ERROR = 5L
        // Internal validation selectors, not protobuf tags: every value must be distinct.
        private const val SESSION_HELLO_VERSION_FIELD = 1
        private const val SESSION_HELLO_DEVICE_ID_FIELD = 2
        private const val SESSION_HELLO_RECONNECT_PORT_FIELD = 3
        private const val SESSION_NONCE_FIELD = 4
        private const val SESSION_CLOSE_REASON_FIELD = 5
        private const val SESSION_CAPABILITY_FIELD = 6
        private const val VAULT_KEYS_VERSION_TAG = 7
        private const val APPROVAL_VERSION_TAG = 8
        private const val MAX_VAULT_KEYS = 8
        private const val APPROVAL_KIND_CONFIRM = 1
        private const val APPROVAL_KIND_PASSPHRASE = 2
        private const val APPROVAL_DECISION_APPROVED = 1
        private const val APPROVAL_DECISION_PASSPHRASE = 3
        private const val APPROVAL_DECISION_UNAVAILABLE = 4
        private const val MAX_APPROVAL_KEY_INFO = 128
        private const val MAX_APPROVAL_DESCRIPTION = 2048
        private const val MAX_APPROVAL_REQUESTER = 256
        private const val MAX_APPROVAL_HOST_NAME = 128
        private const val MAX_APPROVAL_EXPIRES_MILLIS = 120_000
        private const val MAX_APPROVAL_PASSPHRASE = 1024
        private const val MAX_SYNC_KEYS = 32
        private const val ENVELOPE_MESSAGE_TYPE_TAG = 4
        private const val SYNTHETIC_MAX_SIZE = 1024L * 1024
        private const val SYNTHETIC_CHUNK_SIZE = 32 * 1024
        private const val CHUNK_DATA_TAG = 6
        private const val MAX_REVISION_COUNT = 1_000_000L

        /** Maps a generated message type to the channel required by the protocol. */
        @JvmStatic
        fun channelForType(type: MessageType): Channel = when (type) {
            MessageType.MESSAGE_TYPE_SYNC_CHUNK,
            MessageType.MESSAGE_TYPE_KEY_TRANSFER_CHUNK,
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
            -> Channel.DATA
            MessageType.MESSAGE_TYPE_UNSPECIFIED -> throw ProtocolException(ProtocolErrorCode.UNKNOWN_MESSAGE_TYPE)
            else -> Channel.CONTROL
        }
    }
}
