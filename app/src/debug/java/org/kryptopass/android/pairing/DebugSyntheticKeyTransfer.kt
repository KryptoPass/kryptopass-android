package org.kryptopass.android.pairing

import android.content.Context
import com.squareup.wire.Message
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.kryptopass.android.ui.SyntheticKeyTransferPhase
import org.kryptopass.android.ui.SyntheticKeyTransferSnapshot
import org.kryptopass.android.vault.AuthenticateVault
import org.kryptopass.android.vault.storage.OpenPgpKeyStoreProfile
import org.kryptopass.android.vault.storage.AddIdentityOutcome
import org.kryptopass.android.vault.storage.OpenPgpKeyRing
import org.kryptopass.android.vault.storage.PendingOpenPgpKeysRead
import org.kryptopass.android.vault.storage.ProtectedKeyBlock
import org.kryptopass.android.vault.storage.wipeAll
import org.kryptopass.android.security.SecurityError
import org.kryptopass.android.security.SecurityResult
import org.kryptopass.devicecore.DeviceId
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.OpenPgpErrorCode
import org.kryptopass.openpgp.OpenPgpException
import org.kryptopass.openpgp.UnlockedOpenPgpKey
import org.kryptopass.protocol.v1.AbortCode
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyntheticKeyAbort
import org.kryptopass.protocol.v1.SyntheticKeyChunk
import org.kryptopass.protocol.v1.SyntheticKeyComplete
import org.kryptopass.protocol.v1.SyntheticKeyDecision
import org.kryptopass.protocol.v1.SyntheticKeyOffer
import org.kryptopass.protocol.v1.SyntheticKeyReceipt
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue

internal data class DebugSyntheticActorFrame(
    val type: MessageType,
    val payload: Message<*, *>,
    val receiptId: String? = null,
    val decisionId: String? = null,
    val decisionAccepted: Boolean? = null,
)

internal data class DebugSyntheticFixtureManifest(
    val fingerprint: String,
    val totalSize: Int,
    private val digest: ByteArray,
) {
    fun digestCopy(): ByteArray = digest.copyOf()

    companion object {
        private const val MANIFEST_ASSET = "synthetic-sync-v1/fixture.json"
        private const val MAX_MANIFEST_SIZE = 8 * 1024

        fun load(context: Context): DebugSyntheticFixtureManifest? = try {
            val raw = context.applicationContext.assets.open(MANIFEST_ASSET).use { readBounded(it) }
            try {
                val json = JSONObject(String(raw, Charsets.UTF_8))
                val fingerprint = json.getString("fingerprint").uppercase()
                val digestText = json.getString("sha256")
                val totalSize = json.getInt("size")
                val warning = json.getString("warning")
                if (json.getString("fixture_id") != "kp-synthetic-key-v1" ||
                    !fingerprint.matches(Regex("[0-9A-F]{40}")) ||
                    !digestText.matches(Regex("[0-9a-f]{64}")) ||
                    totalSize !in 1..MAX_KEY_BYTES ||
                    !warning.contains("PUBLIC SYNTHETIC", ignoreCase = true) ||
                    !warning.contains("NEVER USE", ignoreCase = true)
                ) return null
                DebugSyntheticFixtureManifest(
                    fingerprint = fingerprint,
                    totalSize = totalSize,
                    digest = decodeHex(digestText),
                )
            } finally {
                raw.fill(0)
            }
        } catch (_: Exception) {
            null
        }

        private fun readBounded(input: InputStream): ByteArray {
            val output = ByteArrayOutputStream(MAX_MANIFEST_SIZE)
            val buffer = ByteArray(1024)
            try {
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0 || output.size() + read > MAX_MANIFEST_SIZE) {
                        throw IllegalArgumentException("fixture_manifest_invalid")
                    }
                    output.write(buffer, 0, read)
                }
                return output.toByteArray()
            } finally {
                buffer.fill(0)
                output.reset()
            }
        }

        private fun decodeHex(value: String): ByteArray = ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

        private const val MAX_KEY_BYTES = 1024 * 1024
    }
}

/**
 * One Noise-session receiver. All inbound protocol handling and outbound frames are driven by
 * SessionRuntime; UI callbacks only change local decisions or start the import flow.
 *
 * An offer carries either the synthetic fixture, kept in its isolated store, or the sender's
 * vault identity (extension version 2), which goes to the normal store the vault unlocks with.
 */
internal class DebugSyntheticKeyTransfer(
    context: Context,
    private val manifest: DebugSyntheticFixtureManifest?,
    peer: DeviceId,
    private val generation: Long,
    private val scope: CoroutineScope,
    private val isCurrent: () -> Boolean,
    private val publish: (Long, SyntheticKeyTransferSnapshot?) -> Unit,
    private val nowNanos: () -> Long = System::nanoTime,
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val peerLabel = peer.copyBytes().take(6).joinToString("") { "%02X".format(it) }
    private val lock = Any()
    private val outbound = ConcurrentLinkedQueue<DebugSyntheticActorFrame>()
    private val engine = OpenPgpEngine()
    private var vaultIdentity = false
    private var store = storeFor(vaultIdentity = false)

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
    private var state: SyntheticKeyTransferSnapshot? = null
    private var importEpoch = 0L
    private var importJob: Job? = null
    private var persisted = false
    private var persistenceAttempted = false
    private var closed = false

    /** Synthetic-only negotiation, as extension version 1. */
    fun onOffer(
        offer: SyntheticKeyOffer,
        negotiated: Boolean,
        allowHumanAcceptance: Boolean = true,
    ): Boolean = onOffer(offer, if (negotiated) 1 else 0, allowHumanAcceptance)

    fun onOffer(
        offer: SyntheticKeyOffer,
        negotiatedVersion: Int,
        allowHumanAcceptance: Boolean = true,
    ): Boolean = synchronized(lock) {
        if (closed || negotiatedVersion !in 1..CAPABILITY_VERSION || offerSeen || !isCurrent()) {
            return@synchronized false
        }
        offerSeen = true
        val offeredVaultIdentity = when (offer.key_purpose) {
            PURPOSE_SYNTHETIC_FIXTURE -> false
            PURPOSE_VAULT_IDENTITY -> if (negotiatedVersion >= 2) true else return@synchronized false
            else -> return@synchronized false
        }
        val incomingId = offer.transfer_id.toByteArray()
        val incomingFingerprint = offer.openpgp_fingerprint.toByteArray()
        val incomingDigest = offer.sha256_digest.toByteArray()
        val pinned = if (offeredVaultIdentity) null else manifest
        val localDigest = pinned?.digestCopy()
        val matches = try {
            incomingId.size == TRANSFER_ID_BYTES && incomingId.any { it != 0.toByte() } &&
                incomingFingerprint.size == FINGERPRINT_BYTES && incomingFingerprint.any { it != 0.toByte() } &&
                incomingDigest.size == DIGEST_BYTES &&
                offer.total_size in 1L..MAX_KEY_BYTES.toLong() &&
                offer.encrypted_challenge.size in 1..MAX_ENCRYPTED_CHALLENGE_BYTES &&
                (offeredVaultIdentity || pinned == null || (
                    incomingFingerprint.contentEquals(decodeHex(pinned.fingerprint)) &&
                        offer.total_size == pinned.totalSize.toLong() &&
                        MessageDigest.isEqual(incomingDigest, localDigest)
                    ))
        } finally {
            incomingDigest.fill(0)
            localDigest?.fill(0)
        }
        if (!matches) {
            incomingFingerprint.fill(0)
            incomingId.fill(0)
            return@synchronized false
        }
        vaultIdentity = offeredVaultIdentity
        store = storeFor(offeredVaultIdentity)
        transferId = incomingId
        transferIdHex = incomingId.toHex()
        fingerprint = incomingFingerprint.toHex()
        incomingFingerprint.fill(0)
        totalSize = offer.total_size.toInt()
        expectedDigest = offer.sha256_digest.toByteArray()
        encryptedChallenge = offer.encrypted_challenge.toByteArray()
        expectedChunkCount = (totalSize + CHUNK_SIZE - 1) / CHUNK_SIZE
        deadlineNanos = nowNanos() + TRANSFER_TIMEOUT_NANOS
        android.util.Log.i("KryptoPassKeyTransfer", "Offer received vaultIdentity=$offeredVaultIdentity size=$totalSize")
        val refusal = when {
            !allowHumanAcceptance -> "Oferta rechazada porque la app no estaba en primer plano."
            !offeredVaultIdentity && pinned == null -> "Esta build no tiene la fixture sintética; se rechazó la clave de prueba."
            else -> storeRefusalLocked()
        }
        if (refusal != null) {
            android.util.Log.w("KryptoPassKeyTransfer", "Offer refused: $refusal")
            val idHex = checkNotNull(transferIdHex)
            outbound += DebugSyntheticActorFrame(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                SyntheticKeyDecision(transfer_id = ByteString.of(*incomingId), accepted = false),
                decisionId = idHex,
                decisionAccepted = false,
            )
            state = snapshot(SyntheticKeyTransferPhase.REJECTED, refusal)
            clearSecretMaterialLocked()
            publish(generation, state)
            return@synchronized true
        }
        decision = CompletableFuture()
        state = snapshot(SyntheticKeyTransferPhase.OFFERED)
        publish(generation, state)
        true
    }

    fun onChunk(chunk: SyntheticKeyChunk): Boolean = synchronized(lock) {
        if (closed || !isCurrent()) return@synchronized false
        if (state?.phase != SyntheticKeyTransferPhase.RECEIVING) {
            val incomingId = chunk.transfer_id.toByteArray()
            val ignored = isTerminalPhase(state?.phase) && matchesKnownTransferId(incomingId)
            incomingId.fill(0)
            // A peer can have data frames in flight when a local cancel/background reject wins.
            // Consume only late frames for this exact operation; never close the Noise session.
            return@synchronized ignored
        }
        if (isExpiredLocked()) {
            failLocked("La oferta de transferencia expiró.", persisted, AbortCode.ABORT_CODE_EXPIRED)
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
            failLocked("La transferencia no respetó el orden o tamaño anunciado.", persisted = false)
            return@synchronized false
        }
        data.copyInto(target, bytesWritten)
        data.fill(0)
        bytesWritten += expectedLength
        nextChunkIndex++
        publish(generation, snapshot(SyntheticKeyTransferPhase.RECEIVING))
        true
    }

    /** Returns an abort frame when completion or fixture validation fails. */
    fun onComplete(message: SyntheticKeyComplete): DebugSyntheticActorFrame? = synchronized(lock) {
        if (closed || !isCurrent()) {
            return@synchronized abortLocked("La transferencia se cerró antes de completarse.", AbortCode.ABORT_CODE_FAILED)
        }
        if (state?.phase != SyntheticKeyTransferPhase.RECEIVING) {
            val incomingId = message.transfer_id.toByteArray()
            val ignored = isTerminalPhase(state?.phase) && matchesKnownTransferId(incomingId)
            incomingId.fill(0)
            return@synchronized if (ignored) null else abortLocked(
                "La transferencia se cerró antes de completarse.",
                AbortCode.ABORT_CODE_FAILED,
            )
        }
        if (isExpiredLocked()) {
            failLocked("La oferta de transferencia expiró.", persisted, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized null
        }
        val id = transferId ?: return@synchronized abortLocked("La transferencia ya no está activa.", AbortCode.ABORT_CODE_FAILED)
        val suppliedId = message.transfer_id.toByteArray()
        val bytes = assembly ?: return@synchronized abortLocked("No se recibió la clave completa.", AbortCode.ABORT_CODE_FAILED)
        val digest = expectedDigest ?: return@synchronized abortLocked("La oferta dejó de ser válida.", AbortCode.ABORT_CODE_FAILED)
        if (!MessageDigest.isEqual(id, suppliedId) || bytesWritten != totalSize || nextChunkIndex != expectedChunkCount) {
            suppliedId.fill(0)
            return@synchronized abortLocked("La clave llegó incompleta o fuera de orden.", AbortCode.ABORT_CODE_FAILED)
        }
        suppliedId.fill(0)
        val actualDigest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val checksumMatches = MessageDigest.isEqual(actualDigest, digest)
        actualDigest.fill(0)
        if (!checksumMatches) return@synchronized abortLocked("La clave no coincide con la oferta.", AbortCode.ABORT_CODE_FAILED)

        try {
            val summary = engine.inspectPrivateKey(bytes)
            if (!summary.hasSecretKey || summary.fingerprint != fingerprint || !summary.canEncrypt) {
                return@synchronized abortLocked("La identidad recibida no coincide con la ofrecida.", AbortCode.ABORT_CODE_FAILED)
            }
            if (!summary.isPassphraseProtected) {
                return@synchronized abortLocked(
                    "La clave no tiene contraseña. Protégela con una en GnuPG antes de enviarla.",
                    AbortCode.ABORT_CODE_FAILED,
                )
            }
        } catch (failure: Exception) {
            val unprotected = failure is OpenPgpException && failure.code == OpenPgpErrorCode.KEY_NOT_PROTECTED
            return@synchronized abortLocked(
                if (unprotected) "La clave no tiene contraseña. Protégela con una en GnuPG antes de enviarla."
                else "El bloque recibido no es una clave OpenPGP compatible.",
                AbortCode.ABORT_CODE_FAILED,
            )
        }
        state = snapshot(SyntheticKeyTransferPhase.IMPORT_READY)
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
            failLocked("Desktop canceló la transferencia.", persisted, queueAbort = false)
            true
    }

    /** Called by the actor between receive polls so heartbeats keep running during human approval. */
    fun pollOutbound(nowNanos: Long = this.nowNanos()): DebugSyntheticActorFrame? {
        synchronized(lock) {
            if (closed) return outbound.poll()
            val activePhase = state?.phase in setOf(
                SyntheticKeyTransferPhase.OFFERED,
                SyntheticKeyTransferPhase.RECEIVING,
                SyntheticKeyTransferPhase.IMPORT_READY,
                SyntheticKeyTransferPhase.IMPORTING,
            )
            if (activePhase && deadlineNanos != 0L && nowNanos - deadlineNanos >= 0L) {
                failLocked("La oferta de transferencia expiró.", persisted, AbortCode.ABORT_CODE_EXPIRED)
                return outbound.poll()
            }
            val answer = decision
            if (state?.phase == SyntheticKeyTransferPhase.OFFERED && answer?.isDone == true) {
                val accepted = runCatching { answer.getNow(false) }.getOrDefault(false)
                decision = null
                val id = transferId ?: return null
                if (!accepted) {
                    val messageId = ByteString.of(*id)
                    state = snapshot(SyntheticKeyTransferPhase.REJECTED, "Transferencia rechazada.")
                    clearSecretMaterialLocked()
                    publish(generation, state)
                    return DebugSyntheticActorFrame(
                        MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                        SyntheticKeyDecision(transfer_id = messageId, accepted = false),
                        decisionId = transferIdHex,
                        decisionAccepted = false,
                    )
                }
                assembly = ByteArray(totalSize)
                state = snapshot(SyntheticKeyTransferPhase.RECEIVING)
                publish(generation, state)
                return DebugSyntheticActorFrame(
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                    SyntheticKeyDecision(transfer_id = ByteString.of(*id), accepted = true),
                    decisionId = transferIdHex,
                    decisionAccepted = true,
                )
            }
            while (true) {
                val next = outbound.poll() ?: return null
                if (next.receiptId == null) return next
                if (state?.phase == SyntheticKeyTransferPhase.IMPORTING && persisted &&
                    transferIdHex == next.receiptId && isCurrent() && nowNanos - deadlineNanos < 0L
                ) return next
            }
        }
    }

    fun decide(idHex: String, accept: Boolean): Boolean = synchronized(lock) {
        if (closed || state?.phase != SyntheticKeyTransferPhase.OFFERED ||
            !matchesCurrentId(idHex) || !isCurrent()
        ) return@synchronized false
        if (isExpiredLocked()) {
            failLocked("La oferta de transferencia expiró.", persisted, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized false
        }
        decision?.complete(accept) == true
    }

    fun import(
        idHex: String,
        passphrase: CharArray,
        authenticate: AuthenticateVault,
    ) {
        if (passphrase.isEmpty() || passphrase.size > MAX_PASSPHRASE_CHARS) {
            passphrase.fill('\u0000')
            updateMessage(idHex, "Escribe la contraseña de la clave.")
            return
        }
        val job = synchronized(lock) {
            if (closed || state?.phase != SyntheticKeyTransferPhase.IMPORT_READY ||
                !matchesCurrentId(idHex) || !isCurrent() || importJob?.isActive == true
            ) {
                passphrase.fill('\u0000')
                return
            }
            val currentEpoch = ++importEpoch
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
            state = snapshot(SyntheticKeyTransferPhase.IMPORTING, "Preparando el almacén protegido…")
            publish(generation, state)
            scope.launch(Dispatchers.Main.immediate, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                performImport(currentEpoch, keyBytes, challenge, expectedFingerprint, passphrase, authenticate)
            }.also { importJob = it }
        }
        job?.start()
    }

    fun cancel(idHex: String) {
        synchronized(lock) {
            if (!matchesCurrentId(idHex)) return
            cancelLocked("Transferencia cancelada.", AbortCode.ABORT_CODE_USER_CANCELLED)
        }
    }

    fun cancelForBackground() {
        synchronized(lock) {
            if (state?.phase in setOf(
                    SyntheticKeyTransferPhase.OFFERED,
                    SyntheticKeyTransferPhase.RECEIVING,
                    SyntheticKeyTransferPhase.IMPORT_READY,
                    SyntheticKeyTransferPhase.IMPORTING,
                )
            ) cancelLocked("La transferencia se canceló al salir de la app.", AbortCode.ABORT_CODE_USER_CANCELLED)
        }
    }

    /** Serializes an authenticated Decision with cancellation/background invalidation. */
    fun sendDecision(idHex: String, accepted: Boolean, send: () -> Unit): Boolean = synchronized(lock) {
        if (closed || !isCurrent() || !matchesCurrentId(idHex) ||
            (accepted && state?.phase != SyntheticKeyTransferPhase.RECEIVING) ||
            (!accepted && state?.phase != SyntheticKeyTransferPhase.REJECTED)
        ) return@synchronized false
        if (accepted && isExpiredLocked()) {
            failLocked("La oferta de transferencia expiró.", persisted, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized false
        }
        try {
            send()
            true
        } catch (failure: Exception) {
            failLocked("No se pudo enviar la decisión de transferencia.", persisted, queueAbort = false)
            throw failure
        }
    }

    fun cancelForSessionStop() {
        synchronized(lock) {
            if (state?.phase in setOf(
                    SyntheticKeyTransferPhase.OFFERED,
                    SyntheticKeyTransferPhase.RECEIVING,
                    SyntheticKeyTransferPhase.IMPORT_READY,
                    SyntheticKeyTransferPhase.IMPORTING,
                )
            ) cancelLocked("La sesión de Desktop terminó.", AbortCode.ABORT_CODE_USER_CANCELLED)
        }
    }

    /** Serializes the receipt write with cancellation, expiry and session invalidation. */
    fun sendReceipt(idHex: String, send: () -> Unit): Boolean = synchronized(lock) {
        if (closed || state?.phase != SyntheticKeyTransferPhase.IMPORTING || !persisted ||
            !matchesCurrentId(idHex) || !isCurrent()
        ) return@synchronized false
        if (nowNanos() - deadlineNanos >= 0L) {
            failLocked("La clave quedó guardada, pero el canal expiró antes de completar el envío.", true, AbortCode.ABORT_CODE_EXPIRED)
            return@synchronized false
        }
        try {
            send()
        } catch (failure: Exception) {
            failLocked("La clave se guardó; no se sabe si Desktop recibió el comprobante.", true, queueAbort = false)
            throw failure
        }
        state = snapshot(SyntheticKeyTransferPhase.COMPLETE, "La clave quedó protegida y se envió el comprobante a Desktop.")
        clearSecretMaterialLocked()
        publish(generation, state)
        true
    }

    fun currentSnapshot(): SyntheticKeyTransferSnapshot? = synchronized(lock) { state }

    /** True from the offer until the receipt or a terminal outcome; the session must stay open. */
    val inProgress: Boolean get() = synchronized(lock) {
        state?.phase in setOf(
            SyntheticKeyTransferPhase.OFFERED,
            SyntheticKeyTransferPhase.RECEIVING,
            SyntheticKeyTransferPhase.IMPORT_READY,
            SyntheticKeyTransferPhase.IMPORTING,
        )
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            if (state?.phase in setOf(
                    SyntheticKeyTransferPhase.OFFERED,
                    SyntheticKeyTransferPhase.RECEIVING,
                    SyntheticKeyTransferPhase.IMPORT_READY,
                    SyntheticKeyTransferPhase.IMPORTING,
                )
            ) {
                state = if (persisted || persistenceAttempted) {
                    snapshot(SyntheticKeyTransferPhase.UNCERTAIN, uncertainMessageLocked())
                } else {
                    snapshot(SyntheticKeyTransferPhase.FAILED, "La sesión terminó; la transferencia se canceló.")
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
        authenticate: AuthenticateVault,
    ) {
        var pendingRead: PendingOpenPgpKeysRead? = null
        var publicCertificate: ByteArray? = null
        var unlocked: UnlockedOpenPgpKey? = null
        var savedKeyBytes: ByteArray? = null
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
                val summary = engine.inspectPrivateKey(protectedKey)
                if (summary.fingerprint != expectedFingerprint || !summary.isPassphraseProtected || !summary.canEncrypt) {
                    throw TransferFailure("La clave no coincide con la oferta.")
                }
                unlocked = engine.unlockPrivateKey(protectedKey, passphrase, expectedFingerprint)
                publicCertificate = engine.derivePublicCertificate(protectedKey)
            }
            step("authenticate_write")
            ensureImportCurrent(operationEpoch)
            // Create-only: adds this identity after the held ones; never replaces any of them.
            val outcome = store.addIdentity(
                protectedKey = protectedKey,
                publicCertificate = checkNotNull(publicCertificate),
                fingerprint = expectedFingerprint,
                authenticate = { crypto -> authenticate(crypto) },
                beforeCommit = {
                    step("persist")
                    ensureImportCurrent(operationEpoch)
                    synchronized(lock) {
                        ensureImportCurrentLocked(operationEpoch)
                        persistenceAttempted = true
                    }
                },
            )
            when (outcome) {
                AddIdentityOutcome.Added -> synchronized(lock) {
                    persisted = true
                    persistenceAttempted = false
                }
                AddIdentityOutcome.Cancelled -> throw UserCancelledImport()
                is AddIdentityOutcome.Refused -> throw TransferFailure(outcome.reason.message)
                is AddIdentityOutcome.Failed -> {
                    val mayHavePersisted = withContext(Dispatchers.IO) {
                        when (val held = store.holds(expectedFingerprint)) {
                            is SecurityResult.Failure -> true
                            is SecurityResult.Success -> held.value
                        }
                    }
                    synchronized(lock) {
                        persisted = persisted || mayHavePersisted
                        persistenceAttempted = false
                    }
                    SecurityResult.Failure(outcome.code).requiredUnit()
                }
            }
            step("persisted")
            synchronized(lock) {
                persisted = true
                if (importEpoch != operationEpoch || closed || !isCurrent()) {
                    android.util.Log.w("KryptoPassKeyTransfer", "Import invalidated after persist" +
                        " epochChanged=${importEpoch != operationEpoch} closed=$closed current=${isCurrent()}")
                    state = snapshot(SyntheticKeyTransferPhase.UNCERTAIN, uncertainMessageLocked())
                    clearSecretMaterialLocked()
                    publish(generation, state)
                    throw CancellationException("synthetic_transfer_invalidated")
                }
            }
            step("reread")
            withContext(Dispatchers.IO) {
                if (!store.holds(expectedFingerprint).required()) {
                    throw TransferFailure("No se encontró la clave recién guardada.")
                }
                pendingRead = store.prepareUnlockAll().required()
            }
            step("authenticate_read")
            ensureImportCurrent(operationEpoch)
            val secondCipher = authenticate(checkNotNull(pendingRead).cryptoObject)
                ?: throw UserCancelledImport()
            ensureImportCurrent(operationEpoch)
            savedKeyBytes = withContext(Dispatchers.IO) {
                ensureImportCurrent(operationEpoch)
                val blocks = checkNotNull(pendingRead).finish(secondCipher).required()
                try {
                    blocks.firstOrNull { it.fingerprint == expectedFingerprint }?.bytes?.copyOf()
                        ?: throw TransferFailure("La clave guardada no coincide con la oferta.")
                } finally {
                    blocks.wipeAll()
                }
            }
            step("challenge")
            withContext(Dispatchers.Default) {
                ensureImportCurrent(operationEpoch)
                unlocked?.close()
                unlocked = engine.unlockPrivateKey(checkNotNull(savedKeyBytes), passphrase, expectedFingerprint)
                challengePlaintext = engine.decrypt(challengeCiphertext, checkNotNull(unlocked))
                if (challengePlaintext?.size != CHALLENGE_BYTES) throw TransferFailure("El desafío cifrado no se pudo verificar.")
            }
            val challengeDigest = MessageDigest.getInstance("SHA-256").digest(checkNotNull(challengePlaintext))
            try {
                synchronized(lock) {
                    ensureImportCurrentLocked(operationEpoch)
                    val id = transferId ?: throw CancellationException("synthetic_transfer_ended")
                    val idCopy = id.copyOf()
                    val fingerprintBytes = decodeHex(expectedFingerprint)
                    try {
                        outbound += DebugSyntheticActorFrame(
                            MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_RECEIPT,
                            SyntheticKeyReceipt(
                                transfer_id = ByteString.of(*idCopy),
                                openpgp_fingerprint = ByteString.of(*fingerprintBytes),
                                challenge_sha256 = ByteString.of(*challengeDigest),
                            ),
                            receiptId = transferIdHex,
                        )
                        state = snapshot(SyntheticKeyTransferPhase.IMPORTING, "Clave guardada; enviando comprobante a Desktop…")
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
                    cancelLocked("La autenticación se canceló.", AbortCode.ABORT_CODE_USER_CANCELLED)
                }
            }
        } catch (cancelled: CancellationException) {
            android.util.Log.w("KryptoPassKeyTransfer", "Import cancelled stage=$stage reason=${cancelled.message}")
            throw cancelled
        } catch (failure: Exception) {
            android.util.Log.w("KryptoPassKeyTransfer", "Import failed stage=$stage persisted=$persisted" +
                " error=${failure.javaClass.simpleName} code=${(failure as? OpenPgpException)?.code}", failure)
            val wrongPassphrase = failure is OpenPgpException && failure.code == OpenPgpErrorCode.WRONG_PASSPHRASE
            synchronized(lock) {
                if (importEpoch == operationEpoch && !closed && state?.phase == SyntheticKeyTransferPhase.IMPORTING) {
                    if (persisted) {
                        failLocked("La clave se guardó, pero no se pudo completar la comprobación. Resultado incierto.", true)
                    } else if (wrongPassphrase) {
                        state = snapshot(SyntheticKeyTransferPhase.IMPORT_READY, "La contraseña no es correcta.")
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
            publicCertificate?.fill(0)
            savedKeyBytes?.fill(0)
            challengePlaintext?.fill(0)
            unlocked?.close()
            pendingRead?.close()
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
            failLocked("La oferta de transferencia expiró.", persisted, AbortCode.ABORT_CODE_EXPIRED)
            throw CancellationException("synthetic_transfer_expired")
        }
        if (closed || importEpoch != operationEpoch || state?.phase != SyntheticKeyTransferPhase.IMPORTING || !isCurrent()) {
            throw CancellationException("synthetic_transfer_invalidated")
        }
    }

    private fun isExpiredLocked(): Boolean = deadlineNanos != 0L && nowNanos() - deadlineNanos >= 0L

    private fun updateMessage(idHex: String, message: String) {
        synchronized(lock) {
            if (!matchesCurrentId(idHex)) return
            state = snapshot(state?.phase ?: return, message)
            publish(generation, state)
        }
    }

    private fun cancelLocked(message: String, abortCode: AbortCode) {
        val previousPhase = state?.phase
        android.util.Log.w("KryptoPassKeyTransfer", "Transfer cancelled phase=$previousPhase code=$abortCode" +
            " persisted=$persisted attempted=$persistenceAttempted: $message")
        if (previousPhase !in setOf(
                SyntheticKeyTransferPhase.OFFERED,
                SyntheticKeyTransferPhase.RECEIVING,
                SyntheticKeyTransferPhase.IMPORT_READY,
                SyntheticKeyTransferPhase.IMPORTING,
            )
        ) return
        val job = importJob
        importJob = null
        importEpoch++
        if (previousPhase == SyntheticKeyTransferPhase.OFFERED) {
            val id = transferId
            val idHex = transferIdHex
            if (id != null && idHex != null) {
                outbound.removeIf { it.decisionId != null }
                outbound += DebugSyntheticActorFrame(
                    MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_DECISION,
                    SyntheticKeyDecision(transfer_id = ByteString.of(*id), accepted = false),
                    decisionId = idHex,
                    decisionAccepted = false,
                )
            }
            decision = null
            state = snapshot(SyntheticKeyTransferPhase.REJECTED, message)
            clearSecretMaterialLocked()
        } else {
            val id = transferId
            if (id != null) outbound += DebugSyntheticActorFrame(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                SyntheticKeyAbort(transfer_id = ByteString.of(*id), code = abortCode),
            )
            state = if (persisted || persistenceAttempted) snapshot(SyntheticKeyTransferPhase.UNCERTAIN, uncertainMessageLocked())
            else snapshot(SyntheticKeyTransferPhase.FAILED, message)
        }
        if (previousPhase != SyntheticKeyTransferPhase.OFFERED) {
            outbound.removeIf { it.receiptId != null }
            decision = null
            clearSecretMaterialLocked()
        }
        publish(generation, state)
        job?.cancel()
    }

    private fun failLocked(
        message: String,
        persisted: Boolean,
        abortCode: AbortCode = AbortCode.ABORT_CODE_FAILED,
        queueAbort: Boolean = true,
    ) {
        android.util.Log.w("KryptoPassKeyTransfer", "Transfer failed phase=${state?.phase} code=$abortCode" +
            " persisted=${this.persisted || persisted} attempted=$persistenceAttempted: $message")
        val id = transferId
        outbound.removeIf { it.receiptId != null }
        if (queueAbort && id != null && state?.phase !in setOf(SyntheticKeyTransferPhase.COMPLETE, SyntheticKeyTransferPhase.REJECTED)) {
            outbound += DebugSyntheticActorFrame(
                MessageType.MESSAGE_TYPE_SYNTHETIC_KEY_ABORT,
                SyntheticKeyAbort(transfer_id = ByteString.of(*id), code = abortCode),
            )
        }
        val job = importJob
        importJob = null
        importEpoch++
        this.persisted = this.persisted || persisted
        state = if (this.persisted || persistenceAttempted) snapshot(SyntheticKeyTransferPhase.UNCERTAIN, uncertainMessageLocked())
        else snapshot(SyntheticKeyTransferPhase.FAILED, message)
        decision?.complete(false)
        decision = null
        clearSecretMaterialLocked()
        publish(generation, state)
        job?.cancel()
    }

    private fun abortLocked(message: String, code: AbortCode): DebugSyntheticActorFrame {
        val id = transferId?.copyOf() ?: ByteArray(TRANSFER_ID_BYTES)
        failLocked(message, persisted, code, queueAbort = false)
        return DebugSyntheticActorFrame(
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

    private fun uncertainMessageLocked(): String = if (persisted) {
        "La clave está guardada; no se sabe si Desktop recibió el comprobante."
    } else {
        "El resultado del guardado es incierto; no se sabe si Desktop recibió el comprobante."
    }

    private fun snapshot(phase: SyntheticKeyTransferPhase, message: String? = null) =
        SyntheticKeyTransferSnapshot(
            transferId = transferIdHex.orEmpty(),
            phase = phase,
            fingerprint = fingerprint.orEmpty(),
            totalSize = totalSize,
            senderLabel = peerLabel,
            message = message,
            vaultIdentity = vaultIdentity,
        )

    private fun storeFor(vaultIdentity: Boolean) = OpenPgpKeyRing(
        appContext,
        profile = if (vaultIdentity) OpenPgpKeyStoreProfile.NORMAL else OpenPgpKeyStoreProfile.SYNTHETIC_DEBUG,
    )

    /**
     * Refuses before any secret byte arrives when the target store cannot take this key: it is
     * already held, the limit is reached, or the isolated test store already holds its one identity.
     * Any other fingerprint is added after the held ones.
     */
    private fun storeRefusalLocked(): String? = when (val stored = store.readIdentities()) {
        is SecurityResult.Success -> {
            val held = stored.value
            when {
                held.isEmpty() -> null
                held.any { it.fingerprint == fingerprint } ->
                    "Este teléfono ya tiene esa clave. No hace falta volver a enviarla."
                !vaultIdentity -> existingIdentityMessage()
                held.size >= OpenPgpKeyRing.MAX_IDENTITIES -> "Límite de claves alcanzado."
                else -> null
            }
        }
        is SecurityResult.Failure -> if (vaultIdentity) {
            "El almacén de claves no está disponible o contiene datos incoherentes."
        } else {
            "El almacén aislado de pruebas no está disponible o contiene datos incoherentes."
        }
    }

    private fun existingIdentityMessage(): String = if (vaultIdentity) {
        "Este teléfono ya tiene esa clave."
    } else {
        "Ya existe una identidad en el almacén de pruebas. No se reemplazará."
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

    private fun isTerminalPhase(phase: SyntheticKeyTransferPhase?): Boolean = phase in setOf(
        SyntheticKeyTransferPhase.COMPLETE,
        SyntheticKeyTransferPhase.REJECTED,
        SyntheticKeyTransferPhase.FAILED,
        SyntheticKeyTransferPhase.UNCERTAIN,
    )

    private fun safeTransferError(failure: Exception): String = when (failure) {
        is TransferFailure -> failure.safeMessage
        is OpenPgpException -> when (failure.code) {
            OpenPgpErrorCode.WRONG_PASSPHRASE -> "La contraseña no es correcta."
            OpenPgpErrorCode.KEY_NOT_PROTECTED -> "La clave no tiene la protección esperada."
            else -> "No se pudo validar o guardar la clave."
        }
        else -> "No se pudo completar la importación protegida."
    }

    private fun SecurityResult<*>.requiredUnit() {
        when (this) {
            is SecurityResult.Success -> Unit
            is SecurityResult.Failure -> throw TransferFailure(when (code.also {
                android.util.Log.w("KryptoPassKeyTransfer", "Secure store failure code=$it")
            }) {
                SecurityError.ALREADY_EXISTS -> existingIdentityMessage()
                SecurityError.BACKEND_UNAVAILABLE -> "Este dispositivo no ofrece almacenamiento biométrico compatible."
                SecurityError.PROFILE_MISMATCH, SecurityError.KEY_PROFILE_MISMATCH, SecurityError.CORRUPT_RECORD ->
                    if (vaultIdentity) "El almacén de claves está dañado o no coincide. No se reemplazará."
                    else "El almacén de pruebas está dañado o no coincide. No se reemplazará."
                else -> "No se pudo guardar la clave en el almacén biométrico."
            })
        }
    }

    private fun <T> SecurityResult<T>.required(): T = when (this) {
        is SecurityResult.Success -> value
        is SecurityResult.Failure -> {
            requiredUnit()
            error("unreachable")
        }
    }

    private fun decodeHex(value: String): ByteArray = ByteArray(value.length / 2) { index ->
        value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }

    private fun idHex(value: ByteArray): String = value.toHex()

    private class TransferFailure(val safeMessage: String) : Exception("synthetic_transfer_failed")
    private class UserCancelledImport : Exception("synthetic_import_cancelled")

    companion object {
        /** 1 receives the synthetic fixture; 2 also receives the sender's vault identity. */
        const val CAPABILITY_VERSION = 2
        private const val PURPOSE_SYNTHETIC_FIXTURE = 0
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
