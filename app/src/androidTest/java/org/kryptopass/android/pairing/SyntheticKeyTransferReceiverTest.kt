package org.kryptopass.android.pairing

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import org.junit.runner.RunWith
import org.kryptopass.android.ui.SyntheticKeyTransferPhase
import org.kryptopass.android.vault.SyntheticSyncFixture
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import java.security.MessageDigest

/** Receiver actor tests use only the machine-local debug fixture and never invoke key import. */
@RunWith(AndroidJUnit4::class)
class SyntheticKeyTransferReceiverTest {
    @Test
    fun localAcceptanceIsRequiredBeforeAChunkCanBeAccepted() = withReceiver { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), negotiated = true))
        assertEquals(SyntheticKeyTransferPhase.OFFERED, receiver.phase())
        assertNull("no decision is sent before local approval", receiver.actor.pollOutbound(receiver.nowNanos))

        val prematureChunk = receiver.chunk(data = ByteArray(receiver.manifest.totalSize) { 0x27 })
        assertFalse("chunks cannot advance the actor before its local approval", receiver.actor.onChunk(prematureChunk))
        assertEquals(SyntheticKeyTransferPhase.OFFERED, receiver.phase())
        assertNull("premature chunk does not produce an acceptance", receiver.actor.pollOutbound(receiver.nowNanos))

        assertTrue(receiver.actor.decide(receiver.idHex, accept = true))
        val response = receiver.actor.pollOutbound(receiver.nowNanos)
        assertNotNull("the local decision releases an acceptance frame", response)
        assertEquals(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION, response?.type)
        assertTrue((response?.payload as SyntheticKeyDecision).accepted)
        assertEquals(SyntheticKeyTransferPhase.RECEIVING, receiver.phase())
    }

    @Test
    fun repeatedOfferAndWrongTransferIdCannotReplaceThePendingDecision() = withReceiver { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), negotiated = true))
        assertFalse("one offer is allowed per actor", receiver.actor.onOffer(receiver.offer(id = OTHER_ID), negotiated = true))
        assertFalse("a callback for another transfer ID is ignored", receiver.actor.decide(OTHER_ID.hex(), accept = true))
        assertEquals(SyntheticKeyTransferPhase.OFFERED, receiver.phase())
        assertNull(receiver.actor.pollOutbound(receiver.nowNanos))
    }

    @Test
    fun chunksMustUseTheExpectedIdOrderAndExactLength() {
        withReceiver { receiver ->
            receiver.offerAndAccept()
            assertFalse(
                "the first chunk must have index zero",
                receiver.actor.onChunk(receiver.chunk(index = 1, data = ByteArray(receiver.manifest.totalSize) { 0x31 })),
            )
            assertEquals(SyntheticKeyTransferPhase.FAILED, receiver.phase())
            assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_FAILED)
        }
        withReceiver { receiver ->
            receiver.offerAndAccept()
            assertFalse(
                "a chunk cannot be shorter than its declared position requires",
                receiver.actor.onChunk(receiver.chunk(data = ByteArray(receiver.manifest.totalSize - 1) { 0x31 })),
            )
            assertEquals(SyntheticKeyTransferPhase.FAILED, receiver.phase())
            assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_FAILED)
        }
        withReceiver { receiver ->
            receiver.offerAndAccept()
            assertFalse(
                "a chunk for another transfer ID is rejected",
                receiver.actor.onChunk(receiver.chunk(id = OTHER_ID, data = ByteArray(receiver.manifest.totalSize) { 0x31 })),
            )
            assertEquals(SyntheticKeyTransferPhase.FAILED, receiver.phase())
            assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_FAILED)
        }
    }

    @Test
    fun oversizeOfferIsRejectedBeforeReceiverAllocation() = withReceiver { receiver ->
        val tooLarge = receiver.offer(totalSize = (1024 * 1024 + 1).toLong())
        assertFalse(receiver.actor.onOffer(tooLarge, negotiated = true))
        assertNull(receiver.actor.currentSnapshot())
        assertNull(receiver.actor.pollOutbound(receiver.nowNanos))
    }

    @Test
    fun offerExpiresAtTheFixed120SecondDeadline() = withReceiver { receiver ->
        assertTrue(receiver.actor.onOffer(receiver.offer(), negotiated = true))
        val deadline = receiver.nowNanos + TRANSFER_TIMEOUT_NANOS
        assertNull(receiver.actor.pollOutbound(deadline - 1))
        assertEquals(SyntheticKeyTransferPhase.OFFERED, receiver.phase())

        assertAbort(receiver.actor.pollOutbound(deadline), AbortCode.ABORT_CODE_EXPIRED)
        assertEquals(SyntheticKeyTransferPhase.FAILED, receiver.phase())
    }

    @Test
    fun localCancellationAfterAcceptanceQueuesOnlyAUserCancelledAbort() = withReceiver { receiver ->
        receiver.offerAndAccept()
        receiver.actor.cancel(receiver.idHex)
        assertEquals(SyntheticKeyTransferPhase.FAILED, receiver.phase())
        assertAbort(receiver.actor.pollOutbound(receiver.nowNanos), AbortCode.ABORT_CODE_USER_CANCELLED)
        assertNull("cancellation never creates a receipt", receiver.actor.pollOutbound(receiver.nowNanos))
    }

    @Test
    fun chunksWithTheOfferedDigestMustMatchTheAssembledBytes() = withReceiver { receiver ->
        receiver.offerAndAccept()
        val data = ByteArray(receiver.manifest.totalSize) { index -> ((index * 17 + 3) % 251).toByte() }
        val actualDigest = MessageDigest.getInstance("SHA-256").digest(data)
        val expectedDigest = receiver.manifest.digestCopy()
        try {
            assertFalse("test bytes must differ from the local fixture digest", MessageDigest.isEqual(actualDigest, expectedDigest))
            assertTrue(
                "metadata-valid bytes are assembled before the final checksum check",
                receiver.actor.onChunk(receiver.chunk(data = data)),
            )
            val failure = receiver.actor.onComplete(SyntheticKeyComplete(transfer_id = receiver.idBytes()))
            assertAbort(failure, AbortCode.ABORT_CODE_FAILED)
            assertEquals(SyntheticKeyTransferPhase.FAILED, receiver.phase())
            assertNull("a checksum failure cannot produce a receipt", receiver.actor.pollOutbound(receiver.nowNanos))
        } finally {
            data.fill(0)
            actualDigest.fill(0)
            expectedDigest.fill(0)
        }
    }

    @Test
    fun validFixtureCompletesOnlyToImportReadyAndCannotSendReceiptYet() = withReceiver { receiver ->
        val context = receiver.context
        val fixture = SyntheticSyncFixture.load(context)
        try {
            assertEquals(receiver.manifest.fingerprint, fixture.fingerprint)
            assertEquals(receiver.manifest.totalSize, fixture.size)
            receiver.offerAndAccept()
            assertTrue(receiver.actor.onChunk(receiver.chunk(data = fixture.secretKey)))

            val completion = receiver.actor.onComplete(
                SyntheticKeyComplete(transfer_id = receiver.idBytes()),
            )

            assertNull("receiving completion does not claim protected persistence", completion)
            assertEquals(SyntheticKeyTransferPhase.IMPORT_READY, receiver.phase())
            assertNull("no positive receipt exists before biometric import and persistence", receiver.actor.pollOutbound(receiver.nowNanos))
        } finally {
            fixture.clear()
        }
    }

    private class ReceiverHarness(val context: Context) : AutoCloseable {
        val manifest = checkNotNull(DebugSyntheticFixtureManifest.load(context)) {
            "the debug build must contain the machine-local synthetic fixture manifest"
        }
        private val current = true
        private val peerBytes = ByteArray(32) { (it + 1).toByte() }
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        private val id = ByteArray(16) { (it + 0x35).toByte() }
        val idHex: String = id.hex()
        val nowNanos: Long = 7_000_000L
        val actor = DebugSyntheticKeyTransfer(
            context = context,
            manifest = manifest,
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
            totalSize: Long = manifest.totalSize.toLong(),
            digest: ByteArray = manifest.digestCopy(),
        ): SyntheticKeyOffer {
            val fingerprint = manifest.fingerprint.decodeHex()
            val challenge = ByteArray(64) { 0x2A }
            return try {
                SyntheticKeyOffer(
                    transfer_id = ByteString.of(*id),
                    openpgp_fingerprint = ByteString.of(*fingerprint),
                    total_size = totalSize,
                    sha256_digest = ByteString.of(*digest),
                    encrypted_challenge = ByteString.of(*challenge),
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
            digest: ByteArray = manifest.digestCopy(),
        ): SyntheticKeyChunk {
            val dataCopy = data.copyOf()
            try {
                return SyntheticKeyChunk(
                    transfer_id = ByteString.of(*id),
                    chunk_index = index,
                    chunk_count = 1,
                    total_size = manifest.totalSize.toLong(),
                    sha256_digest = ByteString.of(*digest),
                    data_ = ByteString.of(*dataCopy),
                )
            } finally {
                dataCopy.fill(0)
                digest.fill(0)
            }
        }

        fun offerAndAccept() {
            assertTrue(actor.onOffer(offer(), negotiated = true))
            assertTrue(actor.decide(idHex, accept = true))
            val response = actor.pollOutbound(nowNanos)
            assertNotNull(response)
            assertEquals(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION, response?.type)
            assertTrue((response?.payload as SyntheticKeyDecision).accepted)
            assertEquals(SyntheticKeyTransferPhase.RECEIVING, phase())
        }

        fun phase(): SyntheticKeyTransferPhase? = actor.currentSnapshot()?.phase

        override fun close() {
            actor.close()
            scope.cancel()
            peerBytes.fill(0)
            id.fill(0)
        }
    }

    private fun withReceiver(block: (ReceiverHarness) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val receiver = ReceiverHarness(context)
        try {
            block(receiver)
        } finally {
            receiver.close()
        }
    }

    private fun assertAbort(frame: DebugSyntheticActorFrame?, code: AbortCode) {
        assertNotNull("the receiver rejects the malformed or cancelled transfer", frame)
        assertEquals(MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT, frame?.type)
        assertEquals(code, (frame?.payload as SyntheticKeyAbort).code)
    }

    companion object {
        private const val TRANSFER_TIMEOUT_NANOS = 120_000_000_000L
        private val OTHER_ID = ByteArray(16) { (it + 0x51).toByte() }
    }
}

private fun String.decodeHex(): ByteArray = ByteArray(length / 2) { index ->
    substring(index * 2, index * 2 + 2).toInt(16).toByte()
}

private fun ByteArray.hex(): String = joinToString("") { "%02X".format(it) }
