package org.kryptopass.connection

import com.squareup.wire.Message
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.ByteString
import org.kryptopass.devices.DeviceId
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt

internal data class KeyFrame(
    val type: MessageType,
    val payload: Message<*, *>,
    val receiptId: String? = null,
    val decisionId: String? = null,
    val decisionAccepted: Boolean? = null,
)

/**
 * One Noise-session receiver. All inbound protocol handling and outbound frames are driven by
 * SessionRuntime; UI callbacks only change local decisions or start the import flow.
 *
 * The key arrives as the sender keeps it, locked with its password. It is kept only once the person
 * types that password, and the receipt proves that this device can read with it.
 */
internal class KeyReceiver(
    private val keys: HeldKeys,
    peer: DeviceId,
    private val generation: Long,
    private val scope: CoroutineScope,
    private val isCurrent: () -> Boolean,
    private val publish: (Long, IncomingKey?) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
    /** Certifies this device with the received key and turns Sync on with the peer, before the receipt. */
    private val enableSync: suspend (fingerprint: String) -> Unit = {},
    /** The receipt of a key accepted with Sync left: the session may be renewed. */
    private val onSyncReady: () -> Unit = {},
) : AutoCloseable {
    private val peerIdHex = deviceIdHex(peer)
    private val lock = Any()
    private val outbound = ConcurrentLinkedQueue<KeyFrame>()

    private var offerSeen = false
    private var transferId: ByteArray? = null
    private var transferIdHex: String? = null
    private var fingerprint: String? = null
    private var totalSize = 0
    private var expectedDigest: ByteArray? = null
    private var encryptedChallenge: ByteArray? = null
    private var assembly: ByteArray? = null
    private var bytesWritten = 0
    private var nextChunkIndex = 0
    private var expectedChunkCount = 0
    private var decision: CompletableFuture<Boolean>? = null
    private var deadlineNanos = 0L
    private var state: IncomingKey? = null
    private var importEpoch = 0L
    private var importJob: Job? = null
    private var persisted = false
    private var persistenceAttempted = false
    private var closed = false
    private var owner: Pair<String, String>? = null
    private var wrongPassword = false
    private var syncEnabled = false

    /** The session calls this only when both hellos announced key transfer. */
    fun onOffer(
        offer: SyntheticKeyOffer,
        /** The person is waiting for a key from this very device. That is their consent to receive it. */
        awaited: Boolean,
    ): Boolean = synchronized(lock) {
        if (closed || offerSeen || !isCurrent()) {
            return@synchronized false
        }
        offerSeen = true
        val ofPerson = when (offer.key_purpose) {
            PURPOSE_TEST -> false
            PURPOSE_VAULT_IDENTITY -> true
            else -> return@synchronized false
        }
        val incomingId = offer.transfer_id.toByteArray()
        val incomingFingerprint = offer.openpgp_fingerprint.toByteArray()
        val incomingDigest = offer.sha256_digest.toByteArray()
        val matches = try {
            incomingId.size == TRANSFER_ID_BYTES && incomingId.any { it != 0.toByte() } &&
                incomingFingerprint.size == FINGERPRINT_BYTES && incomingFingerprint.any { it != 0.toByte() } &&
                incomingDigest.size == DIGEST_BYTES &&
                offer.total_size in 1L..MAX_KEY_BYTES.toLong() &&
                offer.encrypted_challenge.size in 1..MAX_ENCRYPTED_CHALLENGE_BYTES
        } finally {
            incomingDigest.fill(0)
        }
        if (!matches) {
            incomingFingerprint.fill(0)
            incomingId.fill(0)
            return@synchronized false
        }
        transferId = incomingId
        transferIdHex = incomingId.toHex()
        fingerprint = incomingFingerprint.toHex()
        incomingFingerprint.fill(0)
        totalSize = offer.total_size.toInt()
        expectedDigest = offer.sha256_digest.toByteArray()
        encryptedChallenge = offer.encrypted_challenge.toByteArray()
        expectedChunkCount = (totalSize + CHUNK_SIZE - 1) / CHUNK_SIZE
        deadlineNanos = nowNanos() + TRANSFER_TIMEOUT_NANOS
        android.util.Log.i("KryptoPassKeyTransfer", "Offer received awaited=$awaited size=$totalSize")
        val refusal = when {
            !awaited -> Reason.KeyNotExpected
            !ofPerson -> Reason.KeyUnusable
            else -> storeRefusalLocked()
        }
        if (refusal != null) {
            // The reason of the person does not say this one: the log does.
            val reason = if (awaited && !ofPerson) "reason=not_of_person" else "reason=$refusal"
            android.util.Log.w("KryptoPassKeyTransfer", "Offer refused: $reason")
            val idHex = checkNotNull(transferIdHex)
            outbound += KeyFrame(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                SyntheticKeyDecision(transfer_id = ByteString.of(*incomingId), accepted = false),
                decisionId = idHex,
                decisionAccepted = false,
            )
            state = snapshot(IncomingPhase.REJECTED, refusal)
            clearSecretMaterialLocked()
            // Nothing of it was taken, so it can be offered again: the person may be waiting by then.
            offerSeen = false
            publish(generation, state)
            return@synchronized true
        }
        // Waiting for a key of this device is what accepts it.
        decision = CompletableFuture.completedFuture(true)
        state = snapshot(IncomingPhase.OFFERED)
        publish(generation, state)
        true
    }

    fun onChunk(chunk: SyntheticKeyChunk): Boolean = synchronized(lock) {
        if (closed || !isCurrent()) return@synchronized false
        if (state?.phase != IncomingPhase.RECEIVING) {
            val incomingId = chunk.transfer_id.toByteArray()
            val ignored = isTerminalPhase(state?.phase) && matchesKnownTransferId(incomingId)
            incomingId.fill(0)
            // A peer can have data frames in flight when a local cancel/background reject wins.
            // Consume only late frames for this exact operation; never close the Noise session.
            return@synchronized ignored
        }
        if (isExpiredLocked()) {
            failLocked(Reason.KeyTimeout, persisted, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized true
        }
        val id = transferId ?: return@synchronized false
        val incomingId = chunk.transfer_id.toByteArray()
        val incomingDigest = chunk.sha256_digest.toByteArray()
        val digest = expectedDigest ?: return@synchronized false
        val target = assembly ?: return@synchronized false
        val data = chunk.data_.toByteArray()
        val remaining = totalSize - bytesWritten
        val expectedLength = minOf(CHUNK_SIZE, remaining)
        val valid = try {
            MessageDigest.isEqual(incomingId, id) &&
                chunk.chunk_index == nextChunkIndex &&
                chunk.chunk_count == expectedChunkCount &&
                chunk.total_size == totalSize.toLong() &&
                MessageDigest.isEqual(incomingDigest, digest) &&
                data.size == expectedLength &&
                bytesWritten.toLong() + data.size <= totalSize
        } finally {
            incomingId.fill(0)
            incomingDigest.fill(0)
        }
        if (!valid) {
            data.fill(0)
            failLocked(Reason.KeyDamaged, persisted = false)
            return@synchronized false
        }
        data.copyInto(target, bytesWritten)
        data.fill(0)
        bytesWritten += expectedLength
        nextChunkIndex++
        publish(generation, snapshot(IncomingPhase.RECEIVING))
        true
    }

    /** Returns an abort frame when completion or fixture validation fails. */
    fun onComplete(message: SyntheticKeyComplete): KeyFrame? = synchronized(lock) {
        if (closed || !isCurrent()) {
            return@synchronized abortLocked(Reason.KeyIncomplete, AbortCode.ABORT_CODE_FAILED)
        }
        if (state?.phase != IncomingPhase.RECEIVING) {
            val incomingId = message.transfer_id.toByteArray()
            val ignored = isTerminalPhase(state?.phase) && matchesKnownTransferId(incomingId)
            incomingId.fill(0)
            return@synchronized if (ignored) null else abortLocked(
                Reason.KeyIncomplete,
                AbortCode.ABORT_CODE_FAILED,
            )
        }
        if (isExpiredLocked()) {
            failLocked(Reason.KeyTimeout, persisted, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized null
        }
        val id = transferId ?: return@synchronized abortLocked(Reason.KeyIncomplete, AbortCode.ABORT_CODE_FAILED)
        val suppliedId = message.transfer_id.toByteArray()
        val bytes = assembly ?: return@synchronized abortLocked(Reason.KeyIncomplete, AbortCode.ABORT_CODE_FAILED)
        val digest = expectedDigest ?: return@synchronized abortLocked(Reason.KeyIncomplete, AbortCode.ABORT_CODE_FAILED)
        if (!MessageDigest.isEqual(id, suppliedId) || bytesWritten != totalSize || nextChunkIndex != expectedChunkCount) {
            suppliedId.fill(0)
            return@synchronized abortLocked(Reason.KeyDamaged, AbortCode.ABORT_CODE_FAILED)
        }
        suppliedId.fill(0)
        val actualDigest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val checksumMatches = MessageDigest.isEqual(actualDigest, digest)
        actualDigest.fill(0)
        if (!checksumMatches) return@synchronized abortLocked(Reason.KeyDamaged, AbortCode.ABORT_CODE_FAILED)

        try {
            val summary = keys.inspect(bytes)
            if (!summary.hasSecret || summary.fingerprint.value != fingerprint || !summary.canEncrypt) {
                return@synchronized abortLocked(Reason.KeyMismatch, AbortCode.ABORT_CODE_FAILED)
            }
            if (!keys.hasPassword(bytes)) {
                return@synchronized abortLocked(
                    Reason.KeyWithoutPassword,
                    AbortCode.ABORT_CODE_FAILED,
                )
            }
            owner = summary.primaryUserId?.let { it.name.orEmpty() to it.email.orEmpty() }
        } catch (failure: Exception) {
            android.util.Log.w("KryptoPassKeyTransfer", "Received key not usable error=${failure.javaClass.simpleName}")
            return@synchronized abortLocked(Reason.KeyUnusable, AbortCode.ABORT_CODE_FAILED)
        }
        state = snapshot(IncomingPhase.IMPORT_READY)
        publish(generation, state)
        null
    }

    fun onRemoteAbort(message: SyntheticKeyAbort): Boolean = synchronized(lock) {
            val incomingId = message.transfer_id.toByteArray()
            val currentPhase = state?.phase
            val matches = if (transferId != null) {
                MessageDigest.isEqual(checkNotNull(transferId), incomingId)
            } else {
                isTerminalPhase(currentPhase) && matchesKnownTransferId(incomingId)
            }
            incomingId.fill(0)
            if (!matches || closed || !isCurrent()) return@synchronized false
            if (isTerminalPhase(currentPhase)) return@synchronized true
            failLocked(Reason.CancelledThere, persisted, queueAbort = false)
            true
    }

    /** Called by the actor between receive polls so heartbeats keep running during human approval. */
    fun pollOutbound(nowNanos: Long = this.nowNanos()): KeyFrame? {
        synchronized(lock) {
            if (closed) return outbound.poll()
            val activePhase = state?.phase in setOf(
                IncomingPhase.OFFERED,
                IncomingPhase.RECEIVING,
                IncomingPhase.IMPORT_READY,
                IncomingPhase.IMPORTING,
            )
            if (activePhase && deadlineNanos != 0L && nowNanos - deadlineNanos >= 0L) {
                failLocked(Reason.KeyTimeout, persisted, AbortCode.ABORT_CODE_EXPIRED)
                return outbound.poll()
            }
            val answer = decision
            if (state?.phase == IncomingPhase.OFFERED && answer?.isDone == true) {
                val accepted = runCatching { answer.getNow(false) }.getOrDefault(false)
                decision = null
                val id = transferId ?: return null
                if (!accepted) {
                    val messageId = ByteString.of(*id)
                    state = snapshot(IncomingPhase.REJECTED, Reason.KeyRefusedHere)
                    clearSecretMaterialLocked()
                    publish(generation, state)
                    return KeyFrame(
                        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                        SyntheticKeyDecision(transfer_id = messageId, accepted = false),
                        decisionId = transferIdHex,
                        decisionAccepted = false,
                    )
                }
                assembly = ByteArray(totalSize)
                state = snapshot(IncomingPhase.RECEIVING)
                publish(generation, state)
                return KeyFrame(
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                    SyntheticKeyDecision(transfer_id = ByteString.of(*id), accepted = true),
                    decisionId = transferIdHex,
                    decisionAccepted = true,
                )
            }
            while (true) {
                val next = outbound.poll() ?: return null
                if (next.receiptId == null) return next
                if (state?.phase == IncomingPhase.IMPORTING && persisted &&
                    transferIdHex == next.receiptId && isCurrent() && nowNanos - deadlineNanos < 0L
                ) return next
            }
        }
    }

    fun import(
        idHex: String,
        passphrase: CharArray,
    ) {
        if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) {
            passphrase.fill('\u0000')
            synchronized(lock) {
                if (matchesCurrentId(idHex) && state?.phase == IncomingPhase.IMPORT_READY) {
                    wrongPassword = true
                    state = snapshot(IncomingPhase.IMPORT_READY)
                    publish(generation, state)
                }
            }
            return
        }
        val job = synchronized(lock) {
            if (closed || state?.phase != IncomingPhase.IMPORT_READY ||
                !matchesCurrentId(idHex) || !isCurrent() || importJob?.isActive == true
            ) {
                passphrase.fill('\u0000')
                return
            }
            val currentEpoch = ++importEpoch
            wrongPassword = false
            val keyBytes = assembly?.copyOf() ?: run {
                passphrase.fill('\u0000')
                return
            }
            val challenge = encryptedChallenge?.copyOf() ?: run {
                keyBytes.fill(0)
                passphrase.fill('\u0000')
                return
            }
            val expectedFingerprint = fingerprint ?: run {
                keyBytes.fill(0)
                challenge.fill(0)
                passphrase.fill('\u0000')
                return
            }
            state = snapshot(IncomingPhase.IMPORTING)
            publish(generation, state)
            scope.launch(Dispatchers.Main.immediate, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                performImport(currentEpoch, keyBytes, challenge, expectedFingerprint, passphrase)
            }.also { importJob = it }
        }
        job?.start()
    }

    fun cancel(idHex: String) {
        synchronized(lock) {
            if (!matchesCurrentId(idHex)) return
            cancelLocked(Reason.Cancelled, AbortCode.ABORT_CODE_USER_CANCELLED)
        }
    }

    fun cancelForBackground() {
        synchronized(lock) {
            if (state?.phase in setOf(
                    IncomingPhase.OFFERED,
                    IncomingPhase.RECEIVING,
                    IncomingPhase.IMPORT_READY,
                    IncomingPhase.IMPORTING,
                )
            ) cancelLocked(Reason.CancelledOnLeaving, AbortCode.ABORT_CODE_USER_CANCELLED)
        }
    }

    /** Serializes an authenticated Decision with cancellation/background invalidation. */
    fun sendDecision(idHex: String, accepted: Boolean, send: () -> Unit): Boolean = synchronized(lock) {
        if (closed || !isCurrent() || !matchesCurrentId(idHex) ||
            (accepted && state?.phase != IncomingPhase.RECEIVING) ||
            (!accepted && state?.phase != IncomingPhase.REJECTED)
        ) return@synchronized false
        if (accepted && isExpiredLocked()) {
            failLocked(Reason.KeyTimeout, persisted, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized false
        }
        try {
            send()
            true
        } catch (failure: Exception) {
            failLocked(Reason.ConnectionLost, persisted, queueAbort = false)
            throw failure
        }
    }

    fun cancelForSessionStop() {
        synchronized(lock) {
            if (state?.phase in setOf(
                    IncomingPhase.OFFERED,
                    IncomingPhase.RECEIVING,
                    IncomingPhase.IMPORT_READY,
                    IncomingPhase.IMPORTING,
                )
            ) cancelLocked(Reason.ConnectionLost, AbortCode.ABORT_CODE_USER_CANCELLED)
        }
    }

    /** Serializes the receipt write with cancellation, expiry and session invalidation. */
    fun sendReceipt(idHex: String, send: () -> Unit): Boolean = synchronized(lock) {
        if (closed || state?.phase != IncomingPhase.IMPORTING || !persisted ||
            !matchesCurrentId(idHex) || !isCurrent()
        ) return@synchronized false
        if (nowNanos() - deadlineNanos >= 0L) {
            failLocked(Reason.KeyKeptUnknownThere, true, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized false
        }
        try {
            send()
        } catch (failure: Exception) {
            failLocked(Reason.KeyKeptUnknownThere, true, queueAbort = false)
            throw failure
        }
        state = snapshot(IncomingPhase.COMPLETE, Reason.KeyKept)
        clearSecretMaterialLocked()
        publish(generation, state)
        if (syncEnabled) onSyncReady()
        true
    }

    fun currentSnapshot(): IncomingKey? = synchronized(lock) { state }

    /** True from the offer until the receipt or a terminal outcome; the session must stay open. */
    val inProgress: Boolean get() = synchronized(lock) {
        state?.phase in setOf(
            IncomingPhase.OFFERED,
            IncomingPhase.RECEIVING,
            IncomingPhase.IMPORT_READY,
            IncomingPhase.IMPORTING,
        )
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            if (state?.phase in setOf(
                    IncomingPhase.OFFERED,
                    IncomingPhase.RECEIVING,
                    IncomingPhase.IMPORT_READY,
                    IncomingPhase.IMPORTING,
                )
            ) {
                state = if (persisted || persistenceAttempted) {
                    snapshot(IncomingPhase.UNCERTAIN, uncertainMessageLocked())
                } else {
                    snapshot(IncomingPhase.FAILED, Reason.ConnectionLost)
                }
                publish(generation, state)
            }
            importEpoch++
            importJob?.cancel()
            importJob = null
            decision?.complete(false)
            decision = null
            clearSecretMaterialLocked()
            outbound.clear()
        }
    }

    private suspend fun performImport(
        operationEpoch: Long,
        protectedKey: ByteArray,
        challengeCiphertext: ByteArray,
        expectedFingerprint: String,
        passphrase: CharArray,
    ) {
        var challengePlaintext: ByteArray? = null
        // Diagnostic step name only; never key material, passphrases or fingerprints.
        var stage = "inspect"
        fun step(name: String) {
            stage = name
            android.util.Log.i("KryptoPassKeyTransfer", "Import stage=$name")
        }
        try {
            withContext(Dispatchers.Default) {
                ensureImportCurrent(operationEpoch)
                storeRefusalLocked()?.let { throw TransferFailure(it) }
                if (keys.inspect(protectedKey).fingerprint.value != expectedFingerprint) {
                    throw TransferFailure(Reason.KeyMismatch)
                }
            }
            step("persist")
            synchronized(lock) {
                ensureImportCurrentLocked(operationEpoch)
                persistenceAttempted = true
            }
            // Create-only: adds this identity after the held ones; never replaces any of them.
            val kept = keys.keep(protectedKey, passphrase)
            // Whether it is on the disk is asked again when the answer is not clear.
            val stored = kept is KeyAnswer.Done || kept is KeyAnswer.Failed &&
                withContext(Dispatchers.IO) { keys.certificates()?.containsKey(expectedFingerprint) != false }
            synchronized(lock) {
                persisted = persisted || stored
                persistenceAttempted = false
            }
            when (kept) {
                is KeyAnswer.Done -> Unit
                KeyAnswer.WrongPassword -> throw WrongPassword()
                KeyAnswer.Cancelled, KeyAnswer.Locked, KeyAnswer.NeedsPerson -> throw UserCancelledImport()
                else -> throw TransferFailure(Reason.KeyNotKept)
            }
            step("persisted")
            synchronized(lock) {
                if (importEpoch != operationEpoch || closed || !isCurrent()) {
                    android.util.Log.w("KryptoPassKeyTransfer", "Import invalidated after persist" +
                        " epochChanged=${importEpoch != operationEpoch} closed=$closed current=${isCurrent()}")
                    state = snapshot(IncomingPhase.UNCERTAIN, uncertainMessageLocked())
                    clearSecretMaterialLocked()
                    publish(generation, state)
                    throw CancellationException("key_transfer_invalidated")
                }
            }
            step("challenge")
            ensureImportCurrent(operationEpoch)
            val challenge = keys.decrypt(expectedFingerprint, challengeCiphertext)
            challengePlaintext = (challenge as? KeyAnswer.Done)?.value
            if (challengePlaintext?.size != CHALLENGE_BYTES) throw TransferFailure(Reason.KeyNotChecked)
            step("enable_sync")
            // The key is stored either way; without this the person turns Sync on later.
            val enabled = withContext(Dispatchers.IO) { runCatching { enableSync(expectedFingerprint) } }
            enabled.exceptionOrNull()?.let {
                android.util.Log.w("KryptoPassKeyTransfer", "Sync not enabled with the key error=${it.javaClass.simpleName}")
            }
            synchronized(lock) { syncEnabled = enabled.isSuccess }
            val challengeDigest = MessageDigest.getInstance("SHA-256").digest(checkNotNull(challengePlaintext))
            try {
                synchronized(lock) {
                    ensureImportCurrentLocked(operationEpoch)
                    val id = transferId ?: throw CancellationException("key_transfer_ended")
                    val idCopy = id.copyOf()
                    val fingerprintBytes = decodeHex(expectedFingerprint)
                    try {
                        outbound += KeyFrame(
                            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT,
                            SyntheticKeyReceipt(
                                transfer_id = ByteString.of(*idCopy),
                                openpgp_fingerprint = ByteString.of(*fingerprintBytes),
                                challenge_sha256 = ByteString.of(*challengeDigest),
                            ),
                            receiptId = transferIdHex,
                        )
                        state = snapshot(IncomingPhase.IMPORTING)
                        publish(generation, state)
                    } finally {
                        idCopy.fill(0)
                        fingerprintBytes.fill(0)
                    }
                }
            } finally {
                challengeDigest.fill(0)
            }
        } catch (_: UserCancelledImport) {
            android.util.Log.i("KryptoPassKeyTransfer", "Import cancelled by user stage=$stage")
            synchronized(lock) {
                if (importEpoch == operationEpoch && !closed) {
                    cancelLocked(Reason.Cancelled, AbortCode.ABORT_CODE_USER_CANCELLED)
                }
            }
        } catch (cancelled: CancellationException) {
            android.util.Log.w("KryptoPassKeyTransfer", "Import cancelled stage=$stage reason=${cancelled.message}")
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KryptoPassKeyTransfer", "Import failed stage=$stage persisted=$persisted" +
                " error=${failure.javaClass.simpleName}")
            synchronized(lock) {
                if (importEpoch == operationEpoch && !closed && state?.phase == IncomingPhase.IMPORTING) {
                    if (persisted) {
                        failLocked(Reason.KeyKeptNotChecked, true)
                    } else if (failure is WrongPassword) {
                        wrongPassword = true
                        state = snapshot(IncomingPhase.IMPORT_READY)
                        publish(generation, state)
                    } else {
                        failLocked(safeTransferError(failure), persisted)
                    }
                }
            }
        } finally {
            passphrase.fill('\u0000')
            protectedKey.fill(0)
            challengeCiphertext.fill(0)
            challengePlaintext?.fill(0)
            synchronized(lock) {
                if (importJob?.isActive == true) importJob = null
            }
        }
    }

    private fun ensureImportCurrent(operationEpoch: Long) {
        synchronized(lock) { ensureImportCurrentLocked(operationEpoch) }
    }

    private fun ensureImportCurrentLocked(operationEpoch: Long) {
        if (isExpiredLocked()) {
            failLocked(Reason.KeyTimeout, persisted, AbortCode.ABORT_CODE_EXPIRED)
            throw CancellationException("key_transfer_expired")
        }
        if (closed || importEpoch != operationEpoch || state?.phase != IncomingPhase.IMPORTING || !isCurrent()) {
            throw CancellationException("key_transfer_invalidated")
        }
    }

    private fun isExpiredLocked(): Boolean = deadlineNanos != 0L && nowNanos() - deadlineNanos >= 0L

    private fun cancelLocked(message: Reason, abortCode: AbortCode) {
        val previousPhase = state?.phase
        android.util.Log.w("KryptoPassKeyTransfer", "Transfer cancelled phase=$previousPhase code=$abortCode" +
            " persisted=$persisted attempted=$persistenceAttempted: $message")
        if (previousPhase !in setOf(
                IncomingPhase.OFFERED,
                IncomingPhase.RECEIVING,
                IncomingPhase.IMPORT_READY,
                IncomingPhase.IMPORTING,
            )
        ) return
        val job = importJob
        importJob = null
        importEpoch++
        if (previousPhase == IncomingPhase.OFFERED) {
            val id = transferId
            val idHex = transferIdHex
            if (id != null && idHex != null) {
                outbound.removeIf { it.decisionId != null }
                outbound += KeyFrame(
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                    SyntheticKeyDecision(transfer_id = ByteString.of(*id), accepted = false),
                    decisionId = idHex,
                    decisionAccepted = false,
                )
            }
            decision = null
            state = snapshot(IncomingPhase.REJECTED, message)
            clearSecretMaterialLocked()
        } else {
            val id = transferId
            if (id != null) outbound += KeyFrame(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                SyntheticKeyAbort(transfer_id = ByteString.of(*id), code = abortCode),
            )
            state = if (persisted || persistenceAttempted) snapshot(IncomingPhase.UNCERTAIN, uncertainMessageLocked())
            else snapshot(IncomingPhase.FAILED, message)
        }
        if (previousPhase != IncomingPhase.OFFERED) {
            outbound.removeIf { it.receiptId != null }
            decision = null
            clearSecretMaterialLocked()
        }
        publish(generation, state)
        job?.cancel()
    }

    private fun failLocked(
        message: Reason,
        persisted: Boolean,
        abortCode: AbortCode = AbortCode.ABORT_CODE_FAILED,
        queueAbort: Boolean = true,
    ) {
        android.util.Log.w("KryptoPassKeyTransfer", "Transfer failed phase=${state?.phase} code=$abortCode" +
            " persisted=${this.persisted || persisted} attempted=$persistenceAttempted: $message")
        val id = transferId
        outbound.removeIf { it.receiptId != null }
        if (queueAbort && id != null && state?.phase !in setOf(IncomingPhase.COMPLETE, IncomingPhase.REJECTED)) {
            outbound += KeyFrame(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                SyntheticKeyAbort(transfer_id = ByteString.of(*id), code = abortCode),
            )
        }
        val job = importJob
        importJob = null
        importEpoch++
        this.persisted = this.persisted || persisted
        state = if (this.persisted || persistenceAttempted) snapshot(IncomingPhase.UNCERTAIN, uncertainMessageLocked())
        else snapshot(IncomingPhase.FAILED, message)
        decision?.complete(false)
        decision = null
        clearSecretMaterialLocked()
        publish(generation, state)
        job?.cancel()
    }

    private fun abortLocked(message: Reason, code: AbortCode): KeyFrame {
        val id = transferId?.copyOf() ?: ByteArray(TRANSFER_ID_BYTES)
        failLocked(message, persisted, code, queueAbort = false)
        return KeyFrame(
            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
            SyntheticKeyAbort(transfer_id = ByteString.of(*id), code = code),
        ).also { id.fill(0) }
    }

    private fun clearSecretMaterialLocked() {
        assembly?.fill(0)
        assembly = null
        encryptedChallenge?.fill(0)
        encryptedChallenge = null
        expectedDigest?.fill(0)
        expectedDigest = null
        transferId?.fill(0)
        transferId = null
        decision = null
        bytesWritten = 0
        nextChunkIndex = 0
    }

    private fun uncertainMessageLocked(): Reason = if (persisted) {
        Reason.KeyKeptUnknownThere
    } else {
        Reason.KeyMaybeKept
    }

    private fun snapshot(phase: IncomingPhase, message: Reason? = null) = IncomingKey(
        transferId = transferIdHex.orEmpty(),
        phase = phase,
        fingerprint = fingerprint.orEmpty(),
        senderIdHex = peerIdHex,
        message = message,
        name = owner?.first.orEmpty(),
        email = owner?.second.orEmpty(),
        wrongPassword = wrongPassword,
        syncEnabled = syncEnabled,
    )

    /** Refuses before any secret byte arrives when this key could not be kept. Any other one is added after the held ones. */
    private fun storeRefusalLocked(): Reason? {
        val held = keys.certificates() ?: return Reason.KeysUnreadable
        return if (fingerprint in held) Reason.KeyAlreadyHere else null
    }

    private fun matchesCurrentId(value: String): Boolean = transferIdHex == value

    private fun matchesKnownTransferId(bytes: ByteArray): Boolean {
        val hex = transferIdHex ?: return false
        if (bytes.size != TRANSFER_ID_BYTES) return false
        val expected = decodeHex(hex)
        return try {
            MessageDigest.isEqual(expected, bytes)
        } finally {
            expected.fill(0)
        }
    }

    private fun isTerminalPhase(phase: IncomingPhase?): Boolean = phase in setOf(
        IncomingPhase.COMPLETE,
        IncomingPhase.REJECTED,
        IncomingPhase.FAILED,
        IncomingPhase.UNCERTAIN,
    )

    private fun safeTransferError(failure: Exception): Reason =
        (failure as? TransferFailure)?.reason ?: Reason.KeyNotKept

    private fun decodeHex(value: String): ByteArray = ByteArray(value.length / 2) { index ->
        value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

    private class TransferFailure(val reason: Reason) : Exception("key_transfer_failed")
    private class WrongPassword : Exception("key_import_wrong_password")
    private class UserCancelledImport : Exception("key_import_cancelled")

    companion object {
        private const val PURPOSE_TEST = 0
        private const val PURPOSE_VAULT_IDENTITY = 1
        private const val FINGERPRINT_BYTES = 20
        private const val DIGEST_BYTES = 32
        private const val MAX_KEY_BYTES = 1024 * 1024
        private const val TRANSFER_ID_BYTES = 16
        private const val CHUNK_SIZE = 32 * 1024
        private const val MAX_ENCRYPTED_CHALLENGE_BYTES = 16 * 1024
        private const val MAX_PASSPHRASE_CHARS = 256
        private const val CHALLENGE_BYTES = 32
        private const val TRANSFER_TIMEOUT_NANOS = 120_000_000_000L
    }
}
