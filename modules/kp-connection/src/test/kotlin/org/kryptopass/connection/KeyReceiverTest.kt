package org.kryptopass.connection

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.devices.DeviceId
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import java.security.MessageDigest

/** What arrives is checked before anything is kept. Keeping it is in TwoPhonesTest, with a real key. */
class KeyReceiverTest {
    @Test
    fun aKeyNobodyWaitsForIsTurnedDownAndItCanBeOfferedAgain() = withReceiver { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), awaited = false))
        assertEquals(IncomingPhase.REJECTED, receiver.phase())
        val refusal = receiver.actor.pollOutbound(receiver.nowNanos)
        assertFalse((refusal?.payload as SyntheticKeyDecision).accepted)
        assertTrue("its data is ignored", receiver.actor.onChunk(receiver.chunk(data = ByteArray(SIZE))))
        assertEquals(IncomingPhase.REJECTED, receiver.phase())

        receiver.offerAndAccept()
    }

    @Test
    fun aKeyThatIsAlreadyHereIsTurnedDown() = withReceiver(FakeKeys(held = mapOf(FINGERPRINT to ByteArray(1)))) { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), awaited = true))
        assertEquals(IncomingPhase.REJECTED, receiver.phase())
    }

    @Test
    fun withKeysThatCannotBeReadNothingIsAccepted() = withReceiver(FakeKeys(held = null)) { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), awaited = true))
        assertEquals(IncomingPhase.REJECTED, receiver.phase())
    }

    @Test
    fun aSecondOfferCannotReplaceTheFirst() = withReceiver { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), awaited = true))
        assertFalse(receiver.actor.onOffer(receiver.offer(id = OTHER_ID), awaited = true))
        assertEquals(IncomingPhase.OFFERED, receiver.phase())
    }

    @Test
    fun chunksMustUseTheExpectedIdOrderAndExactLength() {
        withReceiver { receiver ->
            receiver.offerAndAccept()
            assertFalse(
                "the first chunk must have index zero",
                receiver.actor.onChunk(receiver.chunk(index = 1, data = ByteArray(SIZE) { 0x31 })),
            )
            assertEquals(IncomingPhase.FAILED, receiver.phase())
            assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_FAILED)
        }
        withReceiver { receiver ->
            receiver.offerAndAccept()
            assertFalse(
                "a chunk cannot be shorter than its declared position requires",
                receiver.actor.onChunk(receiver.chunk(data = ByteArray(SIZE - 1) { 0x31 })),
            )
            assertEquals(IncomingPhase.FAILED, receiver.phase())
            assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_FAILED)
        }
        withReceiver { receiver ->
            receiver.offerAndAccept()
            assertFalse(
                "a chunk for another transfer ID is rejected",
                receiver.actor.onChunk(receiver.chunk(id = OTHER_ID, data = ByteArray(SIZE) { 0x31 })),
            )
            assertEquals(IncomingPhase.FAILED, receiver.phase())
            assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_FAILED)
        }
    }

    @Test
    fun oversizeOfferIsRejectedBeforeReceiverAllocation() = withReceiver { receiver ->
        val tooLarge = receiver.offer(totalSize = (1024 * 1024 + 1).toLong())
        assertFalse(receiver.actor.onOffer(tooLarge, awaited = true))
        assertNull(receiver.actor.currentSnapshot())
        assertNull(receiver.actor.pollOutbound(receiver.nowNanos))
    }

    @Test
    fun theKeyHasToArriveWithin120SecondsOfTheOffer() = withReceiver { receiver ->
        receiver.offerAndAccept()
        val deadline = receiver.nowNanos + TRANSFER_TIMEOUT_NANOS
        assertNull(receiver.actor.pollOutbound(deadline - 1))
        assertEquals(IncomingPhase.RECEIVING, receiver.phase())

        assertAbort(receiver.actor.pollOutbound(deadline), AbortCode.ABORT_CODE_EXPIRED)
        assertEquals(IncomingPhase.FAILED, receiver.phase())
    }

    @Test
    fun localCancellationAfterAcceptanceQueuesOnlyAUserCancelledAbort() = withReceiver { receiver ->
        receiver.offerAndAccept()
        receiver.actor.cancel(receiver.idHex)
        assertEquals(IncomingPhase.FAILED, receiver.phase())
        assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_USER_CANCELLED)
        assertNull("cancellation never creates a receipt", receiver.actor.pollOutbound(receiver.nowNanos))
    }

    @Test
    fun chunksWithTheOfferedDigestMustMatchTheAssembledBytes() = withReceiver { receiver ->
        receiver.offerAndAccept()
        val data = ByteArray(SIZE) { index -> ((index * 17 + 3) % 251).toByte() }
        val actualDigest = MessageDigest.getInstance("SHA-256").digest(data)
        val expectedDigest = DIGEST.copyOf()
        try {
            assertFalse("test bytes must differ from the offered digest", MessageDigest.isEqual(actualDigest, expectedDigest))
            assertTrue(
                "metadata-valid bytes are assembled before the final checksum check",
                receiver.actor.onChunk(receiver.chunk(data = data)),
            )
            val failure = receiver.actor.onComplete(SyntheticKeyComplete(transfer_id = receiver.idBytes()))
            assertAbort(failure, AbortCode.ABORT_CODE_FAILED)
            assertEquals(IncomingPhase.FAILED, receiver.phase())
            assertNull("a checksum failure cannot produce a receipt", receiver.actor.pollOutbound(receiver.nowNanos))
        } finally {
            data.fill(0)
            actualDigest.fill(0)
            expectedDigest.fill(0)
        }
    }

    private class ReceiverHarness(keys: HeldKeys) : AutoCloseable {
        private val current = true
        private val peerBytes = ByteArray(32) { (it + 1).toByte() }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val id = ByteArray(16) { (it + 0x35).toByte() }
        val idHex: String = id.hex()
        val nowNanos: Long = 7_000_000L
        val actor = KeyReceiver(
            keys = keys,
            peer = DeviceId(peerBytes),
            generation = 19L,
            scope = scope,
            isCurrent = { current },
            publish = { _, _ -> },
            nowNanos = { nowNanos },
        )

        fun idBytes(): ByteString = ByteString.of(*id)

        fun offer(
            id: ByteArray = this.id,
            totalSize: Long = SIZE.toLong(),
            digest: ByteArray = DIGEST.copyOf(),
        ): SyntheticKeyOffer {
            val fingerprint = FINGERPRINT.decodeHex()
            val challenge = ByteArray(64) { 0x2A }
            return try {
                SyntheticKeyOffer(
                    transfer_id = ByteString.of(*id),
                    openpgp_fingerprint = ByteString.of(*fingerprint),
                    total_size = totalSize,
                    sha256_digest = ByteString.of(*digest),
                    encrypted_challenge = ByteString.of(*challenge),
                    key_purpose = 1,
                )
            } finally {
                fingerprint.fill(0)
                challenge.fill(0)
                digest.fill(0)
            }
        }

        fun chunk(
            id: ByteArray = this.id,
            index: Int = 0,
            data: ByteArray,
            digest: ByteArray = DIGEST.copyOf(),
        ): SyntheticKeyChunk {
            val dataCopy = data.copyOf()
            try {
                return SyntheticKeyChunk(
                    transfer_id = ByteString.of(*id),
                    chunk_index = index,
                    chunk_count = 1,
                    total_size = SIZE.toLong(),
                    sha256_digest = ByteString.of(*digest),
                    data_ = ByteString.of(*dataCopy),
                )
            } finally {
                dataCopy.fill(0)
                digest.fill(0)
            }
        }

        fun offerAndAccept() {
            assertTrue(actor.onOffer(offer(), awaited = true))
            val response = actor.pollOutbound(nowNanos)
            assertNotNull(response)
            assertEquals(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION, response?.type)
            assertTrue((response?.payload as SyntheticKeyDecision).accepted)
            assertEquals(IncomingPhase.RECEIVING, phase())
        }

        fun phase(): IncomingPhase? = actor.currentSnapshot()?.phase

        override fun close() {
            actor.close()
            scope.cancel()
            peerBytes.fill(0)
            id.fill(0)
        }
    }

    private fun withReceiver(keys: HeldKeys = FakeKeys(emptyMap()), block: (ReceiverHarness) -> Unit) {
        val receiver = ReceiverHarness(keys)
        try {
            block(receiver)
        } finally {
            receiver.close()
        }
    }

    private class FakeKeys(private val held: Map<String, ByteArray>?) : HeldKeys {
        override fun certificates() = held
        override fun verify(certificate: ByteArray, fingerprint: String, message: ByteArray, signature: ByteArray) = false
        override fun isRevoked(certificate: ByteArray) = false
        override fun inspect(encoded: ByteArray) = error("not_reached")
        override fun hasPassword(encoded: ByteArray) = error("not_reached")
        override fun encrypt(message: ByteArray, certificate: ByteArray, fingerprint: String) = error("not_reached")
        override suspend fun sign(fingerprint: String, message: ByteArray) = error("not_reached")
        override suspend fun decrypt(fingerprint: String, message: ByteArray) = error("not_reached")
        override suspend fun locked(fingerprint: String) = error("not_reached")
        override suspend fun keep(locked: ByteArray, password: CharArray) = error("not_reached")
    }

    private fun assertAbort(frame: KeyFrame?, code: AbortCode) {
        assertNotNull("the receiver rejects the malformed or cancelled transfer", frame)
        assertEquals(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT, frame?.type)
        assertEquals(code, (frame?.payload as SyntheticKeyAbort).code)
    }

    companion object {
        private const val SIZE = 900
        private val DIGEST = ByteArray(32) { 0x44 }
        private val FINGERPRINT = "A1".repeat(20)
        private const val TRANSFER_TIMEOUT_NANOS = 120_000_000_000L
        private val OTHER_ID = ByteArray(16) { (it + 0x51).toByte() }
    }
}

private fun String.decodeHex(): ByteArray = ByteArray(length / 2) { index ->
    substring(index * 2, index * 2 + 2).toInt(16).toByte()
}

private fun ByteArray.hex(): String = joinToString("") { "%02X".format(it) }
