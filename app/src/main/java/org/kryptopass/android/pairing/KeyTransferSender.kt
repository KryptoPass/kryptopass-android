package org.kryptopass.android.pairing

import com.squareup.wire.Message
import okio.ByteString.Companion.toByteString
import org.kryptopass.android.sync.KeyTransferToDesktop
import org.kryptopass.android.sync.KeyTransferToDesktop.Phase
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt
import java.security.MessageDigest

/**
 * Bounded phone → Desktop sender of the protected vault identity (docs/key-transfer.md),
 * the Kotlin counterpart of Desktop's `SyntheticTransferSender`. It never holds the key
 * unprotected; the session owner enforces trust and generation. Not thread-confined: every
 * method synchronizes because the UI starts transfers while the session loop polls.
 */
internal class KeyTransferSender(private val nowNanos: () -> Long = System::nanoTime) : AutoCloseable {
    private val lock = Any()
    private var phase = Phase.IDLE
    private var transferId: ByteArray? = null
    private var offer: SyntheticKeyOffer? = null
    private var key: ByteArray? = null
    private var challengeSha256: ByteArray? = null
    private var deadline = 0L
    private var nextChunk = 0
    private var pendingOffer = false
    private var queuedAbort: Pair<MessageType, Message<*, *>>? = null

    val hasPendingOutput: Boolean get() = synchronized(lock) { pendingOffer || queuedAbort != null || phase == Phase.SENDING }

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
        setPhaseLocked(Phase.WAITING_ACCEPTANCE)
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
        if (phase != Phase.SENDING) return null
        val bytes = key ?: return failLocked("missing_key")
        val id = checkNotNull(transferId)
        val count = (bytes.size + CHUNK_BYTES - 1) / CHUNK_BYTES
        if (nextChunk == count) {
            setPhaseLocked(Phase.WAITING_RECEIPT)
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
        if (!matchesLocked(decision.transfer_id.toByteArray()) || phase != Phase.WAITING_ACCEPTANCE || pendingOffer) {
            android.util.Log.w(TAG, "Key send decision ignored phase=$phase")
            return false
        }
        if (decision.accepted) {
            android.util.Log.i(TAG, "Key send accepted by Desktop")
            setPhaseLocked(Phase.SENDING)
        } else {
            android.util.Log.i(TAG, "Key send rejected by Desktop")
            finishLocked(Phase.REJECTED, "Desktop rechazó la clave.")
        }
        true
    }

    fun onReceipt(receipt: SyntheticKeyReceipt): Boolean = synchronized(lock) {
        if (!matchesLocked(receipt.transfer_id.toByteArray()) || phase != Phase.WAITING_RECEIPT) {
            android.util.Log.w(TAG, "Key send receipt ignored phase=$phase")
            return false
        }
        val valid = receipt.openpgp_fingerprint == offer?.openpgp_fingerprint &&
            challengeSha256?.let { MessageDigest.isEqual(it, receipt.challenge_sha256.toByteArray()) } == true
        if (!valid) {
            android.util.Log.w(TAG, "Key send receipt mismatch")
            finishLocked(Phase.UNCERTAIN, "Desktop respondió con un recibo que no coincide.")
            return true
        }
        android.util.Log.i(TAG, "Key send confirmed by Desktop")
        finishLocked(Phase.COMPLETE, "Desktop guardó la clave y comprobó el desafío.")
        true
    }

    fun onAbort(abort: SyntheticKeyAbort): Boolean = synchronized(lock) {
        if (!matchesLocked(abort.transfer_id.toByteArray())) return false
        android.util.Log.i(TAG, "Key send aborted by Desktop code=${abort.code.name} phase=$phase")
        val unconfirmed = phase == Phase.WAITING_RECEIPT
        when (abort.code) {
            AbortCode.ABORT_CODE_USER_CANCELLED -> finishLocked(if (unconfirmed) Phase.UNCERTAIN else Phase.CANCELLED, "Se canceló en Desktop.")
            AbortCode.ABORT_CODE_EXPIRED -> finishLocked(if (unconfirmed) Phase.UNCERTAIN else Phase.EXPIRED, "Se agotó el tiempo en Desktop.")
            AbortCode.ABORT_CODE_REJECTED -> finishLocked(Phase.REJECTED, "Desktop rechazó la clave.")
            else -> finishLocked(if (unconfirmed) Phase.UNCERTAIN else Phase.FAILED, "Desktop no pudo importar la clave. Revisa Desktop.")
        }
        true
    }

    /** Explicit local cancellation; the session loop sends the queued abort frame. */
    fun cancel() = synchronized(lock) {
        if (phase !in ACTIVE_PHASES) return
        val id = checkNotNull(transferId)
        android.util.Log.i(TAG, "Key send cancelled locally phase=$phase")
        finishLocked(if (phase == Phase.WAITING_RECEIPT) Phase.UNCERTAIN else Phase.CANCELLED, "Envío cancelado.")
        queuedAbort = MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT to
            SyntheticKeyAbort(transfer_id = id.toByteString(), code = AbortCode.ABORT_CODE_USER_CANCELLED)
    }

    fun disconnected() = synchronized(lock) {
        if (phase in ACTIVE_PHASES) {
            android.util.Log.w(TAG, "Key send interrupted by disconnect phase=$phase")
            finishLocked(
                if (phase == Phase.WAITING_RECEIPT) Phase.UNCERTAIN else Phase.FAILED,
                if (phase == Phase.WAITING_RECEIPT) "Se cortó la conexión antes del recibo; revisa Desktop." else "Se cortó la conexión.",
            )
        }
    }

    override fun close() = disconnected()

    private fun expireLocked(): Pair<MessageType, Message<*, *>>? {
        if (phase !in ACTIVE_PHASES || nowNanos() - deadline < 0L) return null
        val id = checkNotNull(transferId)
        android.util.Log.w(TAG, "Key send expired phase=$phase")
        finishLocked(if (phase == Phase.WAITING_RECEIPT) Phase.UNCERTAIN else Phase.EXPIRED, "Se agotó el tiempo.")
        return MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT to
            SyntheticKeyAbort(transfer_id = id.toByteString(), code = AbortCode.ABORT_CODE_EXPIRED)
    }

    private fun failLocked(reason: String): Pair<MessageType, Message<*, *>>? {
        android.util.Log.w(TAG, "Key send failed reason=$reason")
        val id = transferId
        finishLocked(Phase.FAILED, "No se pudo enviar la clave.")
        return id?.let {
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT to
                SyntheticKeyAbort(transfer_id = it.toByteString(), code = AbortCode.ABORT_CODE_FAILED)
        }
    }

    private fun matchesLocked(id: ByteArray) = transferId?.contentEquals(id) == true && phase in ACTIVE_PHASES

    private fun setPhaseLocked(next: Phase, message: String? = null) {
        phase = next
        publishLocked(message)
    }

    private fun finishLocked(next: Phase, message: String) {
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

    private fun publishLocked(message: String? = null) {
        val total = offer?.total_size?.toInt() ?: 0
        KeyTransferToDesktop.publish(
            KeyTransferToDesktop.State(
                phase = phase,
                sentBytes = minOf(nextChunk * CHUNK_BYTES, total),
                totalBytes = total,
                message = message,
            ),
        )
    }

    companion object {
        private const val TAG = "KryptoPassKeySend"
        const val PURPOSE_VAULT_IDENTITY = 1
        /** `synthetic_key_transfer_version` in the hello: both directions; 0 means unsupported. */
        const val CAPABILITY_VERSION = 1
        private const val MAX_KEY_BYTES = 1024 * 1024
        private const val MAX_CHALLENGE_BYTES = 16 * 1024
        private const val CHUNK_BYTES = 32 * 1024
        private const val TIMEOUT_NANOS = 300L * 1_000_000_000L
        private val ACTIVE_PHASES = setOf(Phase.WAITING_ACCEPTANCE, Phase.SENDING, Phase.WAITING_RECEIPT)
    }
}
