package org.kryptopass.core.protocol

import com.squareup.wire.Message
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SessionHello
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt

/** Wire-contract tests for the synthetic-only transfer messages. */
class SyntheticKeyTransferProtocolTest {
    @Test
    fun syntheticTransferPayloadsMatchSharedRustKotlinVectorsAndChannels() {
        val transferId = ByteArray(16) { (it + 1).toByte() }
        val fingerprint = ByteArray(20) { 0x41 }
        val digest = ByteArray(32) { 0x42 }
        val challengeDigest = ByteArray(32) { 0x44 }
        val idHex = transferId.toHex()
        val fingerprintHex = fingerprint.toHex()
        val digestHex = digest.toHex()
        val challengeDigestHex = challengeDigest.toHex()
        val id = ByteString.of(*transferId)
        val fp = ByteString.of(*fingerprint)
        val sha256 = ByteString.of(*digest)

        val vectors = listOf(
            Vector(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                SyntheticKeyOffer(
                    transfer_id = id,
                    openpgp_fingerprint = fp,
                    total_size = 3L,
                    sha256_digest = sha256,
                    encrypted_challenge = ByteString.of(0x43.toByte()),
                ),
                "0a10${idHex}1214${fingerprintHex}18032220${digestHex}2a0143",
                Channel.CONTROL,
            ),
            Vector(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                SyntheticKeyDecision(transfer_id = id, accepted = true),
                "0a10${idHex}1001",
                Channel.CONTROL,
            ),
            Vector(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                SyntheticKeyChunk(
                    transfer_id = id,
                    chunk_index = 0,
                    chunk_count = 1,
                    total_size = 1L,
                    sha256_digest = sha256,
                    data_ = ByteString.of(0x43.toByte()),
                ),
                "0a10${idHex}180120012a20${digestHex}320143",
                Channel.DATA,
            ),
            Vector(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE,
                SyntheticKeyComplete(transfer_id = id),
                "0a10${idHex}",
                Channel.CONTROL,
            ),
            Vector(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT,
                SyntheticKeyReceipt(
                    transfer_id = id,
                    openpgp_fingerprint = fp,
                    challenge_sha256 = ByteString.of(*challengeDigest),
                ),
                "0a10${idHex}1214${fingerprintHex}1a20${challengeDigestHex}",
                Channel.CONTROL,
            ),
            Vector(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                SyntheticKeyAbort(
                    transfer_id = id,
                    code = AbortCode.ABORT_CODE_USER_CANCELLED,
                ),
                "0a10${idHex}1001",
                Channel.CONTROL,
            ),
        )

        assertEquals(listOf(23, 24, 25, 26, 27, 28), vectors.map { it.type.value })
        vectors.forEach { vector ->
            assertEquals(vector.expectedPayloadHex, vector.payload.encode().toHex())

            val frame = SessionCodec(SESSION_ID).encode(vector.type, vector.payload)
            val decoded = SessionCodec(SESSION_ID).decode(frame, vector.channel)
            assertEquals(vector.type, decoded.messageType)
            assertEquals(vector.channel, decoded.channel)
        }

        val chunk = vectors.single { it.type == MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK }
        val frame = SessionCodec(SESSION_ID).encode(chunk.type, chunk.payload)
        expectProtocolError(ProtocolErrorCode.WRONG_CHANNEL) {
            SessionCodec(SESSION_ID).decode(frame, Channel.CONTROL)
        }
    }

    @Test
    fun syntheticTransferFieldLimitsRejectMalformedIdsChunksAndChallenges() {
        val id = ByteString.of(*ID)
        val fingerprint = ByteString.of(*ByteArray(20) { 2 })
        val digest = ByteString.of(*ByteArray(32) { 3 })
        val validOffer = SyntheticKeyOffer(
            transfer_id = id,
            openpgp_fingerprint = fingerprint,
            total_size = 1L,
            sha256_digest = digest,
            encrypted_challenge = ByteString.of(4),
        )
        SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER, validOffer)
        SessionCodec(SESSION_ID).encode(
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
            validOffer.copy(
                total_size = MAX_SYNTHETIC_SIZE,
                encrypted_challenge = ByteString.of(*ByteArray(MAX_CHALLENGE_SIZE) { 4 }),
            ),
        )
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(transfer_id = ByteString.of(*ByteArray(16))),
            )
        }
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(transfer_id = ByteString.of(*ByteArray(15) { 1 })),
            )
        }
        assertInvalidField("openpgp_fingerprint") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(openpgp_fingerprint = ByteString.of(*ByteArray(19) { 2 })),
            )
        }
        assertInvalidField("sha256_digest") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(sha256_digest = ByteString.of(*ByteArray(31) { 3 })),
            )
        }
        assertInvalidField("total_size") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(total_size = 0L),
            )
        }
        assertInvalidField("total_size") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(total_size = MAX_SYNTHETIC_SIZE + 1),
            )
        }
        assertInvalidField("encrypted_challenge") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(encrypted_challenge = ByteString.EMPTY),
            )
        }
        assertInvalidField("encrypted_challenge") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER,
                validOffer.copy(
                    encrypted_challenge = ByteString.of(*ByteArray(MAX_CHALLENGE_SIZE + 1) { 4 }),
                ),
            )
        }

        val decision = SyntheticKeyDecision(transfer_id = id, accepted = false)
        SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION, decision)
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                decision.copy(transfer_id = ByteString.EMPTY),
            )
        }

        val validChunk = SyntheticKeyChunk(
            transfer_id = id,
            chunk_index = 0,
            chunk_count = 1,
            total_size = SYNTHETIC_CHUNK_SIZE.toLong(),
            sha256_digest = digest,
            data_ = ByteString.of(*ByteArray(SYNTHETIC_CHUNK_SIZE) { 5 }),
        )
        SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK, validChunk)
        SessionCodec(SESSION_ID).encode(
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
            validChunk.copy(
                chunk_count = 32,
                total_size = MAX_SYNTHETIC_SIZE,
            ),
        )
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(transfer_id = ByteString.EMPTY),
            )
        }
        assertInvalidField("chunk_index") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(chunk_index = 1),
            )
        }
        assertInvalidField("chunk_index") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(chunk_count = 0),
            )
        }
        assertInvalidField("sha256_digest") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(sha256_digest = ByteString.of(*ByteArray(31) { 3 })),
            )
        }
        assertInvalidField("total_size") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(total_size = 0L),
            )
        }
        assertInvalidField("total_size") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(total_size = MAX_SYNTHETIC_SIZE + 1),
            )
        }
        assertInvalidField("data") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(data_ = ByteString.EMPTY),
            )
        }
        assertInvalidField("total_size") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK,
                validChunk.copy(
                    total_size = (SYNTHETIC_CHUNK_SIZE + 1).toLong(),
                    data_ = ByteString.of(*ByteArray(SYNTHETIC_CHUNK_SIZE + 1) { 5 }),
                ),
            )
        }

        val complete = SyntheticKeyComplete(transfer_id = id)
        SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE, complete)
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE,
                complete.copy(transfer_id = ByteString.EMPTY),
            )
        }

        val receipt = SyntheticKeyReceipt(
            transfer_id = id,
            openpgp_fingerprint = fingerprint,
            challenge_sha256 = digest,
        )
        SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT, receipt)
        assertInvalidField("openpgp_fingerprint") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT,
                receipt.copy(openpgp_fingerprint = ByteString.of(*ByteArray(19) { 2 })),
            )
        }
        assertInvalidField("challenge_sha256") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT,
                receipt.copy(challenge_sha256 = ByteString.of(*ByteArray(31) { 3 })),
            )
        }
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT,
                receipt.copy(transfer_id = ByteString.EMPTY),
            )
        }

        val abort = SyntheticKeyAbort(transfer_id = id, code = AbortCode.ABORT_CODE_FAILED)
        SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT, abort)
        assertInvalidField("transfer_id") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                abort.copy(transfer_id = ByteString.EMPTY),
            )
        }
        assertInvalidField("code") {
            SessionCodec(SESSION_ID).encode(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                abort.copy(code = AbortCode.ABORT_CODE_UNSPECIFIED),
            )
        }
    }

    @Test
    fun syntheticTransferSessionHelloKeepsCapabilityDisabledByDefault() {
        val hello = SessionHello(
            session_version = 1,
            device_id = ByteString.of(*ByteArray(32) { 1 }),
            reconnect_port = 0,
            synthetic_key_transfer_version = 0,
        )
        val decoded = SessionCodec(SESSION_ID)
            .decode(SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SESSION_HELLO, hello))
        assertTrue(decoded.payload is SessionHello)
        assertEquals(0, (decoded.payload as SessionHello).synthetic_key_transfer_version)
    }

    @Test
    fun syntheticTransferWireDebugOutputRedactsPayloadBytes() {
        val marker = "synthetic-test-payload-marker".toByteArray(Charsets.US_ASCII)
        val offer = SyntheticKeyOffer(
            transfer_id = ByteString.of(*ID),
            openpgp_fingerprint = ByteString.of(*ByteArray(20) { 2 }),
            total_size = 1L,
            sha256_digest = ByteString.of(*ByteArray(32) { 3 }),
            encrypted_challenge = ByteString.of(*marker),
        )
        val decoded = SessionCodec(SESSION_ID)
            .decode(SessionCodec(SESSION_ID).encode(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER, offer))
        assertTrue(decoded.toString().contains("[redacted]"))
        assertFalse(decoded.toString().contains(marker.toString(Charsets.US_ASCII)))
    }

    private fun assertInvalidField(field: String, block: () -> Unit) {
        try {
            block()
        } catch (error: ProtocolException) {
            assertEquals(ProtocolErrorCode.INVALID_FIELD, error.code)
            assertEquals(field, error.fieldName)
            return
        }
        throw AssertionError("Expected invalid synthetic transfer field $field")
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

    private data class Vector(
        val type: MessageType,
        val payload: Message<*, *>,
        val expectedPayloadHex: String,
        val channel: Channel,
    )

    companion object {
        private const val MAX_SYNTHETIC_SIZE = 1024L * 1024
        private const val MAX_CHALLENGE_SIZE = 16 * 1024
        private const val SYNTHETIC_CHUNK_SIZE = 32 * 1024
        private val SESSION_ID = ByteArray(16) { 0x5a }
        private val ID = ByteArray(16) { (it + 1).toByte() }
    }
}
