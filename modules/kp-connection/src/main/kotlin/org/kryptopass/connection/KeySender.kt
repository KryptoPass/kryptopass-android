package org.kryptopass.connection

import com.squareup.wire.Message
import java.security.MessageDigest
import okio.ByteString.Companion.toByteString
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt

/**
 * Sends the key of the person to the device of this session, with a limit of time and size. It never holds the key
 * unprotected; the session owner enforces trust and generation. Not thread-confined: every
 * method synchronizes because the UI starts transfers while the session loop polls.
 */
internal class KeySender(
    private val publish: (OutgoingKey) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
) : AutoCloseable {
    private val lock = Any()
    private var phase = OutgoingPhase.IDLE
    private var transferId: ByteArray? = null
    private var offer: SyntheticKeyOffer? = null
    private var key: ByteArray? = null
    private var challengeSha256: ByteArray? = null
    private var deadline = 0L
    private var nextChunk = 0
    private var pendingOffer = false
    private var queuedAbort: Pair<MessageType, Message<*, *>>? = null

    val hasPendingOutput: Boolean get() = synchronized(lock) { pendingOffer || queuedAbort != null || phase == OutgoingPhase.SENDING }

    /** True while an operation of either direction must refuse new offers. */
    val active: Boolean get() = synchronized(lock) { phase in ACTIVE_PHASES }

    fun owns(id: ByteArray): Boolean = synchronized(lock) { transferId?.contentEquals(id) == true && phase in ACTIVE_PHASES }

    /** Queues an offer; the protected key and challenge are copied and wiped on finish. */
    fun start(
        fingerprint20: ByteArray,
        protectedKey: ByteArray,
        encryptedChallenge: ByteArray,
        challengeSha256: ByteArray,
        transferId: ByteArray,
    ): Boolean = synchronized(lock) {
        if (phase in ACTIVE_PHASES) {
            android.util.Log.w(TAG, "Key send refused: another operation is active phase=$phase")
            return false
        }
        if (fingerprint20.size != 20 || fingerprint20.all { it == 0.toByte() } ||
            protectedKey.isEmpty() || protectedKey.size > MAX_KEY_BYTES ||
            encryptedChallenge.isEmpty() || encryptedChallenge.size > MAX_CHALLENGE_BYTES ||
            challengeSha256.size != 32 || transferId.size != 16 || transferId.all { it == 0.toByte() }
        ) {
            android.util.Log.w(TAG, "Key send refused: invalid local preparation size=${protectedKey.size}")
            return false
        }
        clearLocked()
        this.key = protectedKey.copyOf()
        this.challengeSha256 = challengeSha256.copyOf()
        this.transferId = transferId.copyOf()
        val digest = MessageDigest.getInstance("SHA-256").digest(protectedKey)
        offer = SyntheticKeyOffer(
            transfer_id = transferId.toByteString(),
            openpgp_fingerprint = fingerprint20.toByteString(),
            total_size = protectedKey.size.toLong(),
            sha256_digest = digest.toByteString(),
            encrypted_challenge = encryptedChallenge.toByteString(),
            key_purpose = PURPOSE_VAULT_IDENTITY,
        )
        nextChunk = 0
        pendingOffer = true
        deadline = nowNanos() + TIMEOUT_NANOS
        setPhaseLocked(OutgoingPhase.WAITING_ACCEPTANCE)
        android.util.Log.i(TAG, "Key send queued bytes=${protectedKey.size}")
        true
    }

    /** At most one frame per call so the owner can interleave keepalives and Sync. */
    fun nextOutbound(): Pair<MessageType, Message<*, *>>? = synchronized(lock) {
        queuedAbort?.let { queuedAbort = null; return it }
        expireLocked()?.let { return it }
        if (pendingOffer) {
            pendingOffer = false
            android.util.Log.i(TAG, "Key send offer sent")
            return MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_OFFER to checkNotNull(offer)
        }
        if (phase != OutgoingPhase.SENDING) return null
        val bytes = key ?: return failLocked("missing_key")
        val id = checkNotNull(transferId)
        val count = (bytes.size + CHUNK_BYTES - 1) / CHUNK_BYTES
        if (nextChunk == count) {
            setPhaseLocked(OutgoingPhase.WAITING_RECEIPT)
            android.util.Log.i(TAG, "Key send stream complete chunks=$count")
            return MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_COMPLETE to SyntheticKeyComplete(transfer_id = id.toByteString())
        }
        val start = nextChunk * CHUNK_BYTES
        val end = minOf(start + CHUNK_BYTES, bytes.size)
        val chunk = SyntheticKeyChunk(
            transfer_id = id.toByteString(),
            chunk_index = nextChunk,
            chunk_count = count,
            total_size = bytes.size.toLong(),
            sha256_digest = checkNotNull(offer).sha256_digest,
            data_ = bytes.copyOfRange(start, end).toByteString(),
        )
        nextChunk++
        publishLocked()
        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_CHUNK to chunk
    }

    /** Returns false when the message does not belong to this sender's active operation. */
    fun onDecision(decision: SyntheticKeyDecision): Boolean = synchronized(lock) {
        if (!matchesLocked(decision.transfer_id.toByteArray()) || phase != OutgoingPhase.WAITING_ACCEPTANCE || pendingOffer) {
            android.util.Log.w(TAG, "Key send decision ignored phase=$phase")
            return false
        }
        if (decision.accepted) {
            android.util.Log.i(TAG, "Key send accepted by the peer")
            setPhaseLocked(OutgoingPhase.SENDING)
        } else {
            android.util.Log.i(TAG, "Key send rejected by the peer")
            finishLocked(OutgoingPhase.REJECTED, Reason.KeyRefusedThere)
        }
        true
    }

    fun onReceipt(receipt: SyntheticKeyReceipt): Boolean = synchronized(lock) {
        if (!matchesLocked(receipt.transfer_id.toByteArray()) || phase != OutgoingPhase.WAITING_RECEIPT) {
            android.util.Log.w(TAG, "Key send receipt ignored phase=$phase")
            return false
        }
        val valid = receipt.openpgp_fingerprint == offer?.openpgp_fingerprint &&
            challengeSha256?.let { MessageDigest.isEqual(it, receipt.challenge_sha256.toByteArray()) } == true
        if (!valid) {
            android.util.Log.w(TAG, "Key send receipt mismatch")
            finishLocked(OutgoingPhase.UNCERTAIN, Reason.KeyMaybeSent)
            return true
        }
        android.util.Log.i(TAG, "Key send confirmed by the peer")
        finishLocked(OutgoingPhase.COMPLETE, Reason.KeySent)
        true
    }

    fun onAbort(abort: SyntheticKeyAbort): Boolean = synchronized(lock) {
        if (!matchesLocked(abort.transfer_id.toByteArray())) return false
        android.util.Log.i(TAG, "Key send aborted by the peer code=${abort.code.name} phase=$phase")
        val unconfirmed = phase == OutgoingPhase.WAITING_RECEIPT
        when (abort.code) {
            AbortCode.ABORT_CODE_USER_CANCELLED -> finishLocked(if (unconfirmed) OutgoingPhase.UNCERTAIN else OutgoingPhase.CANCELLED, Reason.CancelledThere)
            AbortCode.ABORT_CODE_EXPIRED -> finishLocked(if (unconfirmed) OutgoingPhase.UNCERTAIN else OutgoingPhase.EXPIRED, Reason.KeyNotAcceptedInTime)
            AbortCode.ABORT_CODE_REJECTED -> finishLocked(OutgoingPhase.REJECTED, Reason.KeyRefusedThere)
            else -> finishLocked(if (unconfirmed) OutgoingPhase.UNCERTAIN else OutgoingPhase.FAILED, Reason.KeyNotKeptThere)
        }
        true
    }

    /** Explicit local cancellation; the session loop sends the queued abort frame. */
    fun cancel() = synchronized(lock) {
        if (phase !in ACTIVE_PHASES) return
        val id = checkNotNull(transferId)
        android.util.Log.i(TAG, "Key send cancelled locally phase=$phase")
        finishLocked(if (phase == OutgoingPhase.WAITING_RECEIPT) OutgoingPhase.UNCERTAIN else OutgoingPhase.CANCELLED, Reason.SendingCancelled)
        queuedAbort = MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT to
            SyntheticKeyAbort(transfer_id = id.toByteString(), code = AbortCode.ABORT_CODE_USER_CANCELLED)
    }

    fun disconnected() = synchronized(lock) {
        if (phase in ACTIVE_PHASES) {
            android.util.Log.w(TAG, "Key send interrupted by disconnect phase=$phase")
            finishLocked(
                if (phase == OutgoingPhase.WAITING_RECEIPT) OutgoingPhase.UNCERTAIN else OutgoingPhase.FAILED,
                if (phase == OutgoingPhase.WAITING_RECEIPT) Reason.LostWhileSending else Reason.ConnectionLost,
            )
        }
    }

    override fun close() = disconnected()

    private fun expireLocked(): Pair<MessageType, Message<*, *>>? {
        if (phase !in ACTIVE_PHASES || nowNanos() - deadline < 0L) return null
        val id = checkNotNull(transferId)
        android.util.Log.w(TAG, "Key send expired phase=$phase")
        finishLocked(if (phase == OutgoingPhase.WAITING_RECEIPT) OutgoingPhase.UNCERTAIN else OutgoingPhase.EXPIRED, Reason.KeyNotAcceptedInTime)
        return MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT to
            SyntheticKeyAbort(transfer_id = id.toByteString(), code = AbortCode.ABORT_CODE_EXPIRED)
    }

    private fun failLocked(reason: String): Pair<MessageType, Message<*, *>>? {
        android.util.Log.w(TAG, "Key send failed reason=$reason")
        val id = transferId
        finishLocked(OutgoingPhase.FAILED, Reason.KeyNotSent)
        return id?.let {
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT to
                SyntheticKeyAbort(transfer_id = it.toByteString(), code = AbortCode.ABORT_CODE_FAILED)
        }
    }

    private fun matchesLocked(id: ByteArray) = transferId?.contentEquals(id) == true && phase in ACTIVE_PHASES

    private fun setPhaseLocked(next: OutgoingPhase, message: Reason? = null) {
        phase = next
        publishLocked(message)
    }

    private fun finishLocked(next: OutgoingPhase, message: Reason) {
        clearLocked()
        setPhaseLocked(next, message)
    }

    private fun clearLocked() {
        key?.fill(0)
        key = null
        challengeSha256?.fill(0)
        challengeSha256 = null
        offer = null
        pendingOffer = false
    }

    private fun publishLocked(message: Reason? = null) = publish(OutgoingKey(phase, message))

    companion object {
        private const val TAG = "KryptoPassKeySend"
        const val PURPOSE_VAULT_IDENTITY = 1
        /** `synthetic_key_transfer_version` in the hello: both directions; 0 means unsupported. */
        const val CAPABILITY_VERSION = 1
        private const val MAX_KEY_BYTES = 1024 * 1024
        private const val MAX_CHALLENGE_BYTES = 16 * 1024
        private const val CHUNK_BYTES = 32 * 1024
        private const val TIMEOUT_NANOS = 300L * 1_000_000_000L
        private val ACTIVE_PHASES = setOf(OutgoingPhase.WAITING_ACCEPTANCE, OutgoingPhase.SENDING, OutgoingPhase.WAITING_RECEIPT)
    }
}
