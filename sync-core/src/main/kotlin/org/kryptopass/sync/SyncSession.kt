package org.kryptopass.sync

import com.squareup.wire.Message
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.PriorityQueue
import okio.ByteString
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.protocol.v1.AckStatus
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.RequestedRevision
import org.kryptopass.protocol.v1.RevisionHead as WireRevisionHead
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncCommit
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest

/** Fixed, redacted terminal reason for one authenticated sync round. */
enum class SyncSessionFailure {
    INVALID_STATE,
    INVALID_BINDING,
    UNTRUSTED_PEER,
    INVALID_HELLO,
    INVALID_MANIFEST,
    INVALID_REQUEST,
    INVALID_TRANSFER,
    INVALID_ACK,
    TIMEOUT,
    STORAGE,
    LIMIT_EXCEEDED,
    UNTRUSTED_AUTHOR,
    INTERNAL,
    ;

    override fun toString(): String = "SyncSessionFailure([redacted])"
}

/** One connection-scoped, bounded, single-round exchange over an existing authenticated session. */
class SyncSession(
    private val binding: Binding,
    private val monotonicNanos: () -> Long = System::nanoTime,
) : AutoCloseable {
    /** All trust and ledger inputs are borrowed; closing this engine never closes either one. */
    class Binding(
        val ledger: SyncLedger,
        val trust: TrustSource,
        localDeviceId: ByteString,
        authenticatedPeerDeviceId: ByteString,
        val expectedPeerIdentity: SyncPublicIdentity,
        expectedOpenPgpFingerprint: ByteString,
        /**
         * True for a legacy binding: the peer's hello must carry exactly [expectedOpenPgpFingerprint].
         * False for an adopted one, where it is only "a held key" and any valid value is accepted.
         */
        val requirePeerFingerprintMatch: Boolean = true,
    ) {
        val localDeviceId: ByteString = localDeviceId
        val authenticatedPeerDeviceId: ByteString = authenticatedPeerDeviceId
        val expectedOpenPgpFingerprint: ByteString = expectedOpenPgpFingerprint

        override fun toString(): String = "SyncSession.Binding([redacted])"
    }

    enum class State { NEW, RUNNING, DISABLED, COMPLETE, FAILED, CLOSED }

    /** Wire payload to pass once through the current EstablishedSession owner. */
    class Outbound internal constructor(
        val type: MessageType,
        val payload: Message<*, *>,
    ) {
        override fun toString(): String = "SyncSession.Outbound(type=$type, payload=[redacted])"
    }

    /** Count-only progress suitable for display or logs. */
    data class Progress(
        val state: State,
        /** Frozen local snapshot size, before any revisions received in this round. */
        val localRevisionCount: Int,
        val remoteRevisionCount: Int,
        val localHeadCount: Int,
        val remoteHeadCount: Int,
        val receivedRevisionCount: Int,
        val sentRevisionCount: Int,
        val receivedBatchCount: Int,
        val sentBatchCount: Int,
        val acknowledgedRevisionCount: Int,
        /** Revisions newly committed in this round, excluding objects already stored. */
        val receivedUniqueRevisionCount: Int,
    )

    private enum class Phase {
        WAIT_SYNC_HELLO,
        WAIT_MANIFESTS,
        WAIT_REQUEST,
        RECEIVING_BATCH,
        SENDING_BATCH,
        COMPLETE,
        TERMINAL,
    }

    private enum class AfterPoll { NONE, REQUEST_SENT, FINAL_REQUEST_SENT }

    private data class Queued(
        val type: MessageType,
        val payload: Message<*, *>,
        val afterPoll: AfterPoll = AfterPoll.NONE,
    )

    private data class FrozenSnapshot(
        val id: ByteString,
        val index: List<RevisionMetadata>,
        val byId: Map<ByteString, RevisionMetadata>,
        val topologicalIds: List<ByteString>,
        val heads: List<WireRevisionHead>,
    )

    private data class AwaitingAck(
        val transferId: ByteString,
        val revisionIds: List<ByteString>,
    )

    private class OutboundTransfer(
        val transferId: ByteString,
        val digest: ByteArray,
        val encoded: ByteArray,
        val revisionIds: List<ByteString>,
        val chunkCount: Int,
    ) {
        var nextChunk = 0

        fun clear() {
            digest.fill(0)
            encoded.fill(0)
            nextChunk = chunkCount
        }
    }

    private class InboundTransfer(
        val transferId: ByteString,
        val totalSize: Int,
        val chunkCount: Int,
        digest: ByteString,
    ) {
        val digest: ByteString = digest
        val chunks = ArrayList<ByteArray>()
        var nextChunk = 0
        var receivedBytes = 0

        fun clear() {
            chunks.forEach { it.fill(0) }
            chunks.clear()
            nextChunk = 0
            receivedBytes = 0
        }
    }

    private val outbound = ArrayDeque<Queued>()
    @Volatile
    private var stateValue = State.NEW
    private var phase = Phase.TERMINAL
    @Volatile
    private var failureValue: SyncSessionFailure? = null
    private var startedAtNanos = 0L
    private var lastProgressAtNanos = 0L
    private var snapshot: FrozenSnapshot? = null
    private var remoteSnapshotId: ByteString? = null
    private var remoteHeads = emptyList<WireRevisionHead>()
    private var remoteKnownRevisionCount = 0
    private var remoteSyncHelloSeen = false
    private var remoteManifestSeen = false
    // Streamed manifest pages accumulate here until the final page arrives.
    private var remoteManifestNextPage = 0
    private val remoteHeadIds = HashSet<ByteString>()
    private var localServesFirst = false
    private var requestedWindow = emptyList<WireRevisionHead>()
    private var requestSent = false
    private var receiveFinished = false
    private var activeInbound: InboundTransfer? = null
    private var activeOutbound: OutboundTransfer? = null
    private var awaitingAck: AwaitingAck? = null
    private var sendPlan = emptyList<ByteString>()
    private var nextPlanIndex = 0
    private val acknowledgedRevisionIds = HashSet<ByteString>()
    private val inboundTransferIds = HashSet<ByteString>()
    private val outboundTransferIds = HashSet<ByteString>()
    private var receivedRevisionCount = 0
    private var sentRevisionCount = 0
    private var receivedBatchCount = 0
    private var sentBatchCount = 0
    private var acknowledgedRevisionCount = 0
    private var localRevisionCount = 0
    private var localHeadCount = 0
    private var remoteHeadCount = 0
    private var continuousRoundsEnabled = false
    private var pendingRoundRequest = false
    private var pendingRoundWaitingSinceNanos = 0L
    private var nextLedgerCheckNanos = 0L
    private var roundBaselineRevisionCount = 0
    private var receivedUniqueRevisionCount = 0
    private var lastLocalRoundStartedAtNanos: Long? = null
    private val roundStartTimes = ArrayDeque<Long>()
    private var roundNumber = 0L
    private var failureDiagnostics: String? = null

    /** Payload-free phase and counters for the connection owner's diagnostics. */
    @Synchronized
    fun diagnostics(): String = failureDiagnostics ?: diagnosticState()

    @get:Synchronized
    val phaseName: String get() = phase.name

    private fun diagnosticState(): String =
        "round=$roundNumber state=${stateValue.name} phase=${phase.name} " +
            "local=$localRevisionCount remote=$remoteKnownRevisionCount " +
            "local_heads=$localHeadCount remote_heads=$remoteHeadCount " +
            "manifest_pages=$remoteManifestNextPage queued=${outbound.size} " +
            "receive_done=$receiveFinished awaiting_ack=${awaitingAck != null} " +
            "received=$receivedRevisionCount sent=$sentRevisionCount " +
            "inbound_chunks=${activeInbound?.nextChunk ?: 0} " +
            "outbound_chunks=${activeOutbound?.nextChunk ?: 0} " +
            "pending_round=$pendingRoundRequest " +
            "idle_ms=${elapsed(monotonicNanos(), lastProgressAtNanos) / 1_000_000} " +
            "age_ms=${elapsed(monotonicNanos(), startedAtNanos) / 1_000_000}"

    val state: State
        get() = stateValue

    val failureCode: SyncSessionFailure?
        get() = failureValue

    /** Negotiation must be called only after both authenticated SessionHello messages. */
    @Synchronized
    fun start(localSyncVersion: Int, remoteSyncVersion: Int): State {
        if (stateValue != State.NEW) return fail(SyncSessionFailure.INVALID_STATE)
        if (localSyncVersion != SYNC_VERSION || remoteSyncVersion != SYNC_VERSION) {
            stateValue = State.DISABLED
            phase = Phase.TERMINAL
            return stateValue
        }
        try {
            beginRound(monotonicNanos())
            return stateValue
        } catch (error: SyncException) {
            return fail(mapFailure(error))
        } catch (_: Exception) {
            return fail(SyncSessionFailure.INTERNAL)
        }
    }

    /** Enables repeated exchanges only after the owner validated bilateral SessionHello support. */
    @Synchronized
    fun enableContinuousRounds(): Boolean {
        if (stateValue != State.NEW || continuousRoundsEnabled) return false
        continuousRoundsEnabled = true
        return true
    }

    /** Coalesces a user request until this round finishes; false means a fresh Noise session is needed. */
    @Synchronized
    fun requestRound(): Boolean {
        if (!continuousRoundsEnabled || (stateValue != State.RUNNING && stateValue != State.COMPLETE)) return false
        if (!pendingRoundRequest) {
            pendingRoundRequest = true
            pendingRoundWaitingSinceNanos = 0L
        }
        return true
    }

    /** Consumes a decoded Sync payload from the existing Noise/session owner. */
    @Synchronized
    fun onMessage(type: MessageType, payload: Message<*, *>): State {
        if (stateValue == State.COMPLETE && type == MessageType.MESSAGE_TYPE_SYNC_HELLO && continuousRoundsEnabled) {
            val hello = payload as? SyncHello ?: return fail(SyncSessionFailure.INVALID_HELLO)
            if (!isValidRemoteSyncHello(hello)) return fail(SyncSessionFailure.INVALID_HELLO)
            if (!beginRemoteRound(monotonicNanos())) return stateValue
        }
        if (stateValue != State.RUNNING) return fail(SyncSessionFailure.INVALID_STATE)
        try {
            tickInternal()
            if (stateValue != State.RUNNING) return stateValue
            if (!remoteSyncHelloSeen && type != MessageType.MESSAGE_TYPE_SYNC_HELLO) {
                return fail(SyncSessionFailure.INVALID_STATE)
            }
            when (type) {
                MessageType.MESSAGE_TYPE_SYNC_HELLO -> onSyncHello(payload as? SyncHello
                    ?: return fail(SyncSessionFailure.INVALID_HELLO))
                MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> onManifest(payload as? SyncManifest
                    ?: return fail(SyncSessionFailure.INVALID_MANIFEST))
                MessageType.MESSAGE_TYPE_SYNC_REQUEST -> onRequest(payload as? SyncRequest
                    ?: return fail(SyncSessionFailure.INVALID_REQUEST))
                MessageType.MESSAGE_TYPE_SYNC_CHUNK -> onChunk(payload as? SyncChunk
                    ?: return fail(SyncSessionFailure.INVALID_TRANSFER))
                MessageType.MESSAGE_TYPE_SYNC_COMMIT -> onCommit(payload as? SyncCommit
                    ?: return fail(SyncSessionFailure.INVALID_TRANSFER))
                MessageType.MESSAGE_TYPE_SYNC_ACK -> onAck(payload as? SyncAck
                    ?: return fail(SyncSessionFailure.INVALID_ACK))
                else -> return fail(SyncSessionFailure.INVALID_STATE)
            }
            if (stateValue == State.RUNNING) markProgress()
        } catch (error: SyncException) {
            fail(mapFailure(error))
        } catch (_: Exception) {
            fail(SyncSessionFailure.INTERNAL)
        }
        return stateValue
    }

    /** Emits at most one payload. The caller sends it through the same established session. */
    @Synchronized
    fun poll(): Outbound? {
        if (stateValue != State.RUNNING) return null
        tickInternal()
        if (stateValue != State.RUNNING) return null
        try {
            if (outbound.isNotEmpty()) {
                val item = outbound.removeFirst()
                applyAfterPoll(item.afterPoll)
                markProgress()
                return Outbound(item.type, item.payload)
            }
            val current = activeOutbound
            if (current != null) {
                if (current.nextChunk < current.chunkCount) {
                    val index = current.nextChunk
                    val offset = index * ProtocolLimits.MAX_FRAGMENT_SIZE
                    val length = minOf(ProtocolLimits.MAX_FRAGMENT_SIZE, current.encoded.size - offset)
                    val fragment = current.encoded.copyOfRange(offset, offset + length)
                    val data = try {
                        ByteString.of(*fragment)
                    } finally {
                        fragment.fill(0)
                    }
                    current.nextChunk++
                    markProgress()
                    return Outbound(
                        MessageType.MESSAGE_TYPE_SYNC_CHUNK,
                        SyncChunk(
                            transfer_id = current.transferId,
                            chunk_index = index,
                            chunk_count = current.chunkCount,
                            total_size = current.encoded.size.toLong(),
                            sha256_digest = ByteString.of(*current.digest),
                            data_ = data,
                        ),
                    )
                }
                val commit = SyncCommit(
                    transfer_id = current.transferId,
                    sha256_digest = ByteString.of(*current.digest),
                )
                awaitingAck = AwaitingAck(current.transferId, current.revisionIds)
                activeOutbound = null
                current.clear()
                markProgress()
                return Outbound(MessageType.MESSAGE_TYPE_SYNC_COMMIT, commit)
            }
            if (phase == Phase.SENDING_BATCH && awaitingAck == null) {
                if (nextPlanIndex < sendPlan.size) {
                    activeOutbound = buildNextTransfer()
                    return poll()
                }
                sendPlan = emptyList()
                nextPlanIndex = 0
                phase = Phase.WAIT_REQUEST
            }
        } catch (error: SyncException) {
            fail(mapFailure(error))
        } catch (_: Exception) {
            fail(SyncSessionFailure.INTERNAL)
        }
        return null
    }

    /** Checks monotonic idle/round deadlines and the existing trust source. */
    @Synchronized
    fun tick(): State {
        if (stateValue == State.RUNNING) tickInternal()
        else if (stateValue == State.COMPLETE && continuousRoundsEnabled) tickCompletedRound()
        return stateValue
    }

    /** True while the owner should use a short receive poll to avoid fragment pacing stalls. */
    @Synchronized
    fun hasPendingOutput(): Boolean = stateValue == State.RUNNING &&
        (outbound.isNotEmpty() || activeOutbound != null ||
            (phase == Phase.SENDING_BATCH && awaitingAck == null && nextPlanIndex < sendPlan.size))

    @Synchronized
    fun progress(): Progress = Progress(
        state = stateValue,
        localRevisionCount = localRevisionCount,
        remoteRevisionCount = remoteKnownRevisionCount,
        localHeadCount = localHeadCount,
        remoteHeadCount = remoteHeadCount,
        receivedRevisionCount = receivedRevisionCount,
        sentRevisionCount = sentRevisionCount,
        receivedBatchCount = receivedBatchCount,
        sentBatchCount = sentBatchCount,
        acknowledgedRevisionCount = acknowledgedRevisionCount,
        receivedUniqueRevisionCount = receivedUniqueRevisionCount,
    )

    /** Drops volatile metadata and transfer buffers; the borrowed ledger remains open. */
    @Synchronized
    override fun close() {
        clearRoundBuffers()
        pendingRoundRequest = false
        pendingRoundWaitingSinceNanos = 0L
        roundStartTimes.clear()
        lastLocalRoundStartedAtNanos = null
        if (stateValue != State.FAILED && stateValue != State.COMPLETE) stateValue = State.CLOSED
        phase = Phase.TERMINAL
    }

    private fun validateBinding() {
        val localId = binding.localDeviceId
        val peerId = binding.authenticatedPeerDeviceId
        if (!validBytes(localId, DEVICE_ID_BYTES) || !validBytes(peerId, DEVICE_ID_BYTES) ||
            localId == peerId || binding.expectedPeerIdentity.deviceId != peerId ||
            binding.expectedOpenPgpFingerprint.size !in setOf(20, 32) ||
            isAllZero(binding.expectedOpenPgpFingerprint) || binding.ledger.vaultId.size != ID_BYTES ||
            isAllZero(binding.ledger.vaultId)
        ) {
            throw SyncException(SyncError.INVALID_LEDGER)
        }
        val localTrusted = binding.trust.lookup(localId)
        if (localTrusted?.deviceId != localId) {
            throw SyncException(SyncError.UNKNOWN_AUTHOR)
        }
    }

    private fun freezeLocalSnapshot(): FrozenSnapshot {
        val metadata = binding.ledger.metadataIndex()
        if (metadata.size > SYNC_MAX_LEDGER_REVISIONS) throw SyncException(SyncError.LIMIT_EXCEEDED)
        val byId = LinkedHashMap<ByteString, RevisionMetadata>(metadata.size)
        for (item in metadata) {
            if (byId.put(item.revisionId, item) != null) {
                throw SyncException(SyncError.REVISION_ID_COLLISION)
            }
        }
        val topological = topologicalMetadataOrder(metadata)
        val referenced = HashSet<ByteString>()
        metadata.forEach { referenced.addAll(it.parentRevisionIds) }
        val heads = ArrayList<WireRevisionHead>()
        for (item in metadata) {
            if (item.revisionId in referenced) continue
            heads += WireRevisionHead(
                record_id = item.recordId,
                revision_id = item.revisionId,
                revision_hash = item.revisionHash,
            )
        }
        heads.sortWith(WIRE_HEAD_COMPARATOR)
        return FrozenSnapshot(
            id = freshId(),
            index = metadata.toList(),
            byId = byId,
            topologicalIds = topological,
            heads = heads.toList(),
        )
    }

    private fun onSyncHello(hello: SyncHello) {
        if (phase != Phase.WAIT_SYNC_HELLO || remoteSyncHelloSeen) {
            fail(SyncSessionFailure.INVALID_HELLO)
            return
        }
        val frozen = snapshot
        if (frozen == null) {
            fail(SyncSessionFailure.INVALID_STATE)
            return
        }
        if (!isValidRemoteSyncHello(hello)) {
            fail(SyncSessionFailure.INVALID_HELLO)
            return
        }
        remoteKnownRevisionCount = hello.known_revision_count.toInt()
        remoteSyncHelloSeen = true
        phase = Phase.WAIT_MANIFESTS
        // Stream the manifest in fixed-size pages so no message grows with the
        // vault. An empty ledger still sends one empty final page.
        val pages = frozen.heads.chunked(SYNC_MANIFEST_PAGE_HEADS).ifEmpty { listOf(emptyList()) }
        pages.forEachIndexed { index, heads ->
            enqueue(
                Queued(
                    MessageType.MESSAGE_TYPE_SYNC_MANIFEST,
                    SyncManifest(
                        snapshot_id = frozen.id,
                        heads = heads,
                        page_index = index,
                        last_page = index == pages.lastIndex,
                    ),
                ),
            )
        }
        tryBeginTransfer()
    }

    private fun isValidRemoteSyncHello(hello: SyncHello): Boolean =
        hello.vault_id == binding.ledger.vaultId &&
            hello.device_id == binding.authenticatedPeerDeviceId &&
            (if (binding.requirePeerFingerprintMatch) {
                hello.openpgp_fingerprint == binding.expectedOpenPgpFingerprint
            } else {
                hello.openpgp_fingerprint.size in setOf(20, 32) && !isAllZero(hello.openpgp_fingerprint)
            }) &&
            hello.known_revision_count in 0L..SYNC_MAX_LEDGER_REVISIONS.toLong()

    private fun onManifest(manifest: SyncManifest) {
        if (!remoteSyncHelloSeen || remoteManifestSeen || phase != Phase.WAIT_MANIFESTS) {
            fail(SyncSessionFailure.INVALID_MANIFEST)
            return
        }
        if (!validBytes(manifest.snapshot_id, ID_BYTES) ||
            manifest.heads.size > SYNC_MANIFEST_PAGE_HEADS ||
            manifest.page_index != remoteManifestNextPage ||
            (manifest.heads.isEmpty() && !(manifest.page_index == 0 && manifest.last_page)) ||
            (remoteSnapshotId != null && remoteSnapshotId != manifest.snapshot_id)
        ) {
            fail(SyncSessionFailure.INVALID_MANIFEST)
            return
        }
        val frozen = snapshot
        if (frozen == null) {
            fail(SyncSessionFailure.INVALID_STATE)
            return
        }
        // Pages accumulate up to what the peer declared in its SyncHello.
        if (remoteHeads.size + manifest.heads.size > remoteKnownRevisionCount) {
            fail(SyncSessionFailure.INVALID_MANIFEST)
            return
        }
        val localById = frozen.byId
        val accumulated = ArrayList(remoteHeads)
        for (head in manifest.heads) {
            // Heads are strictly increasing across pages, which rejects duplicates
            // and reordering without rescanning earlier pages.
            val previous = accumulated.lastOrNull()
            if (!validBytes(head.record_id, ID_BYTES) || !validBytes(head.revision_id, ID_BYTES) ||
                !validBytes(head.revision_hash, DIGEST_BYTES) || !remoteHeadIds.add(head.revision_id) ||
                (previous != null && WIRE_HEAD_COMPARATOR.compare(previous, head) >= 0)
            ) {
                fail(SyncSessionFailure.INVALID_MANIFEST)
                return
            }
            val known = localById[head.revision_id]
            if (known != null && (known.recordId != head.record_id || known.revisionHash != head.revision_hash)) {
                fail(SyncSessionFailure.INVALID_MANIFEST)
                return
            }
            accumulated += head
        }
        remoteSnapshotId = manifest.snapshot_id
        remoteHeads = accumulated
        remoteHeadCount = remoteHeads.size
        remoteManifestNextPage++
        if (!manifest.last_page) return
        remoteManifestSeen = true
        tryBeginTransfer()
    }

    private fun tryBeginTransfer() {
        if (!remoteSyncHelloSeen || !remoteManifestSeen || stateValue != State.RUNNING) return
        val peerId = binding.authenticatedPeerDeviceId
        localServesFirst = compareUnsignedBytes(binding.localDeviceId, peerId) < 0
        if (localServesFirst) {
            phase = Phase.WAIT_REQUEST
        } else {
            queueNextRequest()
        }
    }

    private fun onRequest(request: SyncRequest) {
        if (phase != Phase.WAIT_REQUEST || activeOutbound != null || awaitingAck != null ||
            !validBytes(request.snapshot_id, ID_BYTES) || request.snapshot_id != snapshot?.id ||
            request.revisions.size > ProtocolLimits.MAX_REQUESTED_REVISIONS
        ) {
            fail(SyncSessionFailure.INVALID_REQUEST)
            return
        }
        if (request.revisions.isEmpty()) {
            if (!remoteManifestSeen || !remoteSyncHelloSeen) {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            if (localServesFirst) {
                // The smaller device has finished receiving our heads; now it may request ours.
                queueNextRequest()
            } else {
                phase = Phase.COMPLETE
                stateValue = State.COMPLETE
                clearTransferOnly()
            }
            return
        }

        val requested = ArrayList<WireRevisionHead>(request.revisions.size)
        val seenPairs = HashSet<Pair<ByteString, ByteString>>(request.revisions.size)
        val requestedRecords = HashSet<ByteString>()
        val frozen = snapshot
        if (frozen == null) {
            fail(SyncSessionFailure.INVALID_STATE)
            return
        }
        for (item in request.revisions) {
            if (!validBytes(item.record_id, ID_BYTES) || !validBytes(item.revision_id, ID_BYTES) ||
                !seenPairs.add(item.record_id to item.revision_id)
            ) {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            val head = frozen.heads.firstOrNull {
                it.record_id == item.record_id && it.revision_id == item.revision_id
            }
            if (head == null || item.revision_id in acknowledgedRevisionIds) {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            requested += head
            requestedRecords += head.record_id
        }
        val closure = HashSet<ByteString>()
        val stack = ArrayDeque<ByteString>()
        requested.forEach { stack.addLast(it.revision_id) }
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            if (id in acknowledgedRevisionIds || !closure.add(id)) continue
            if (closure.size > frozen.index.size) {
                fail(SyncSessionFailure.LIMIT_EXCEEDED)
                return
            }
            val metadata = frozen.byId[id] ?: run {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            if (metadata.recordId !in requestedRecords) {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            metadata.parentRevisionIds.forEach { stack.addLast(it) }
        }
        val ordered = frozen.topologicalIds.filter { it in closure }
        if (ordered.isEmpty()) {
            fail(SyncSessionFailure.INVALID_REQUEST)
            return
        }
        sendPlan = ordered
        nextPlanIndex = 0
        phase = Phase.SENDING_BATCH
    }

    private fun onChunk(chunk: SyncChunk) {
        if (phase != Phase.RECEIVING_BATCH || !requestSent || requestedWindow.isEmpty() ||
            activeOutbound != null || awaitingAck != null
        ) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }
        if (!validBytes(chunk.transfer_id, ID_BYTES) ||
            chunk.chunk_count !in 1..MAX_CHUNK_COUNT ||
            chunk.chunk_index !in 0 until chunk.chunk_count ||
            chunk.total_size !in 1L..SYNC_MAX_BATCH_BYTES.toLong() ||
            !validBytes(chunk.sha256_digest, DIGEST_BYTES) ||
            chunk.data_.size !in 1..ProtocolLimits.MAX_FRAGMENT_SIZE
        ) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }
        val total = chunk.total_size.toInt()
        val expectedCount = (total + ProtocolLimits.MAX_FRAGMENT_SIZE - 1) / ProtocolLimits.MAX_FRAGMENT_SIZE
        if (chunk.chunk_count != expectedCount) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }
        val expectedLength = if (chunk.chunk_index < expectedCount - 1) {
            ProtocolLimits.MAX_FRAGMENT_SIZE
        } else {
            total - chunk.chunk_index * ProtocolLimits.MAX_FRAGMENT_SIZE
        }
        if (chunk.data_.size != expectedLength) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }
        var current = activeInbound
        if (current == null) {
            if (chunk.chunk_index != 0 || chunk.transfer_id in inboundTransferIds ||
                inboundTransferIds.size >= SYNC_MAX_LEDGER_REVISIONS
            ) {
                fail(SyncSessionFailure.INVALID_TRANSFER)
                return
            }
            current = InboundTransfer(
                transferId = chunk.transfer_id,
                totalSize = total,
                chunkCount = expectedCount,
                digest = chunk.sha256_digest,
            )
            activeInbound = current
            inboundTransferIds += chunk.transfer_id
        }
        if (current.transferId != chunk.transfer_id || current.totalSize != total ||
            current.chunkCount != chunk.chunk_count || current.digest != chunk.sha256_digest ||
            chunk.chunk_index != current.nextChunk
        ) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }
        if (current.receivedBytes > current.totalSize - chunk.data_.size) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }
        val fragment = chunk.data_.toByteArray()
        current.chunks += fragment
        current.receivedBytes += fragment.size
        current.nextChunk++
    }

    private fun onCommit(commit: SyncCommit) {
        val transfer = activeInbound
        if (phase != Phase.RECEIVING_BATCH || !requestSent || requestedWindow.isEmpty() ||
            transfer == null || !validBytes(commit.transfer_id, ID_BYTES) ||
            !validBytes(commit.sha256_digest, DIGEST_BYTES) ||
            commit.transfer_id != transfer.transferId || commit.sha256_digest != transfer.digest ||
            transfer.nextChunk != transfer.chunkCount || transfer.receivedBytes != transfer.totalSize
        ) {
            fail(SyncSessionFailure.INVALID_TRANSFER)
            return
        }

        val encoded = ByteArray(transfer.totalSize)
        var offset = 0
        try {
            for (chunk in transfer.chunks) {
                chunk.copyInto(encoded, offset)
                offset += chunk.size
            }
            val actualDigest = MessageDigest.getInstance("SHA-256").digest(encoded)
            val expectedDigest = transfer.digest.toByteArray()
            val digestMatches = MessageDigest.isEqual(actualDigest, expectedDigest)
            actualDigest.fill(0)
            expectedDigest.fill(0)
            if (!digestMatches) {
                fail(SyncSessionFailure.INVALID_TRANSFER)
                return
            }
            val decoded = RevisionCodec.decodeBatch(encoded)
            if (decoded.vaultId != binding.ledger.vaultId || decoded.revisions.isEmpty()) {
                fail(SyncSessionFailure.INVALID_TRANSFER)
                return
            }
            if (receivedRevisionCount > SYNC_MAX_LEDGER_REVISIONS - decoded.revisions.size) {
                fail(SyncSessionFailure.LIMIT_EXCEEDED)
                return
            }
            val requestedRecords = requestedWindow.map { it.record_id }.toHashSet()
            val batchIds = HashSet<ByteString>(decoded.revisions.size)
            for (revision in decoded.revisions) {
                if (revision.recordId !in requestedRecords || !batchIds.add(revision.revisionId)) {
                    fail(SyncSessionFailure.INVALID_TRANSFER)
                    return
                }
                val advertisedHead = remoteHeads.firstOrNull { it.revision_id == revision.revisionId }
                if (advertisedHead != null &&
                    (revision.recordId != advertisedHead.record_id || revision.objectHash() != advertisedHead.revision_hash)
                ) {
                    fail(SyncSessionFailure.INVALID_TRANSFER)
                    return
                }
                verifyAuthorAgainstBindingTrust(revision)
            }

            // This is the atomic insert/verification boundary. No success ACK is queued before it returns.
            val inserted = binding.ledger.insertBatch(decoded.revisions).inserted
            receivedRevisionCount += decoded.revisions.size
            receivedUniqueRevisionCount += inserted
            receivedBatchCount++
            activeInbound = null
            transfer.clear()
            enqueue(
                Queued(
                    MessageType.MESSAGE_TYPE_SYNC_ACK,
                    SyncAck(
                        transfer_id = transfer.transferId,
                        status = AckStatus.ACK_STATUS_ACCEPTED,
                    ),
                ),
            )
            if (requestedWindowComplete()) queueNextRequest()
        } finally {
            encoded.fill(0)
            if (activeInbound === transfer) {
                activeInbound = null
                transfer.clear()
            }
        }
    }

    private fun onAck(ack: SyncAck) {
        val waiting = awaitingAck
        if (phase != Phase.SENDING_BATCH || waiting == null ||
            !validBytes(ack.transfer_id, ID_BYTES) || ack.transfer_id != waiting.transferId ||
            ack.status != AckStatus.ACK_STATUS_ACCEPTED
        ) {
            fail(SyncSessionFailure.INVALID_ACK)
            return
        }
        if (acknowledgedRevisionIds.size > SYNC_MAX_LEDGER_REVISIONS - waiting.revisionIds.size) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        waiting.revisionIds.forEach { acknowledgedRevisionIds += it }
        sentRevisionCount += waiting.revisionIds.size
        acknowledgedRevisionCount += waiting.revisionIds.size
        sentBatchCount++
        awaitingAck = null
        if (nextPlanIndex >= sendPlan.size) {
            sendPlan = emptyList()
            nextPlanIndex = 0
            phase = Phase.WAIT_REQUEST
        }
    }

    private fun queueNextRequest() {
        if (receiveFinished || phase == Phase.TERMINAL || stateValue != State.RUNNING) return
        val heads = remoteHeads
        val localNow = binding.ledger.metadataIndex().associateBy { it.revisionId }
        val missing = ArrayList<WireRevisionHead>()
        for (head in heads) {
            val local = localNow[head.revision_id]
            if (local == null) {
                missing += head
            } else if (local.recordId != head.record_id || local.revisionHash != head.revision_hash) {
                fail(SyncSessionFailure.INVALID_MANIFEST)
                return
            }
        }
        val window = missing.take(ProtocolLimits.MAX_REQUESTED_REVISIONS)
        requestedWindow = window
        requestSent = false
        phase = Phase.RECEIVING_BATCH
        val wireItems = window.map { RequestedRevision(record_id = it.record_id, revision_id = it.revision_id) }
        val finalRequest = window.isEmpty()
        enqueue(
            Queued(
                MessageType.MESSAGE_TYPE_SYNC_REQUEST,
                SyncRequest(snapshot_id = remoteSnapshotId ?: run {
                    fail(SyncSessionFailure.INVALID_STATE)
                    return
                }, revisions = wireItems),
                if (finalRequest) AfterPoll.FINAL_REQUEST_SENT else AfterPoll.REQUEST_SENT,
            ),
        )
    }

    private fun applyAfterPoll(action: AfterPoll) {
        when (action) {
            AfterPoll.NONE -> Unit
            AfterPoll.REQUEST_SENT -> {
                requestSent = true
                phase = Phase.RECEIVING_BATCH
            }
            AfterPoll.FINAL_REQUEST_SENT -> {
                requestSent = false
                requestedWindow = emptyList()
                receiveFinished = true
                if (localServesFirst) {
                    stateValue = State.COMPLETE
                    phase = Phase.COMPLETE
                } else {
                    phase = Phase.WAIT_REQUEST
                }
            }
        }
    }

    private fun requestedWindowComplete(): Boolean {
        if (requestedWindow.isEmpty()) return false
        val index = binding.ledger.metadataIndex().associateBy { it.revisionId }
        return requestedWindow.all { head ->
            val local = index[head.revision_id]
            if (local == null) false
            else if (local.recordId != head.record_id || local.revisionHash != head.revision_hash) {
                fail(SyncSessionFailure.INVALID_MANIFEST)
                false
            } else true
        }
    }

    private fun buildNextTransfer(): OutboundTransfer {
        val frozen = snapshot ?: throw SyncException(SyncError.INVALID_LEDGER)
        val selectedIds = ArrayList<ByteString>(SYNC_MAX_REVISIONS_PER_BATCH)
        var encodedSize = OUTER_VAULT_FIELD_SIZE
        var cursor = nextPlanIndex
        while (cursor < sendPlan.size && selectedIds.size < SYNC_MAX_REVISIONS_PER_BATCH) {
            val id = sendPlan[cursor]
            val metadata = frozen.byId[id] ?: throw SyncException(SyncError.INVALID_LEDGER)
            val fieldSize = encodedRevisionFieldSize(metadata)
            if (selectedIds.isNotEmpty() && encodedSize > SYNC_MAX_BATCH_BYTES - fieldSize) break
            if (encodedSize > SYNC_MAX_BATCH_BYTES - fieldSize) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            selectedIds += id
            encodedSize += fieldSize
            cursor++
        }
        if (selectedIds.isEmpty()) throw SyncException(SyncError.INVALID_LEDGER)

        val revisions = ArrayList<Revision>(selectedIds.size)
        for (id in selectedIds) {
            val metadata = frozen.byId[id] ?: throw SyncException(SyncError.INVALID_LEDGER)
            val revision = binding.ledger.get(id) ?: throw SyncException(SyncError.INVALID_LEDGER)
            if (revision.recordId != metadata.recordId || revision.parentRevisionIds != metadata.parentRevisionIds ||
                revision.ciphertext.size != metadata.ciphertextLength || revision.objectHash() != metadata.revisionHash
            ) {
                throw SyncException(SyncError.INVALID_LEDGER)
            }
            verifyAuthorAgainstBindingTrust(revision)
            revisions += revision
        }
        val encoded = RevisionCodec.encodeBatch(binding.ledger.vaultId, revisions)
        if (encoded.size > SYNC_MAX_BATCH_BYTES) {
            encoded.fill(0)
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        val transferId = freshUniqueTransferId(outboundTransferIds)
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded)
        val count = (encoded.size + ProtocolLimits.MAX_FRAGMENT_SIZE - 1) / ProtocolLimits.MAX_FRAGMENT_SIZE
        if (count !in 1..MAX_CHUNK_COUNT) {
            encoded.fill(0)
            digest.fill(0)
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        nextPlanIndex = cursor
        return OutboundTransfer(transferId, digest, encoded, selectedIds.toList(), count)
    }

    private fun tickInternal() {
        if (stateValue != State.RUNNING) return
        val now = monotonicNanos()
        if (!peerStillTrusted()) {
            fail(SyncSessionFailure.UNTRUSTED_PEER)
            return
        }
        if (elapsed(now, startedAtNanos) >= ROUND_TIMEOUT_NANOS ||
            elapsed(now, lastProgressAtNanos) >= IDLE_TIMEOUT_NANOS
        ) {
            fail(SyncSessionFailure.TIMEOUT)
        }
    }

    private fun tickCompletedRound() {
        val now = monotonicNanos()
        if (now - nextLedgerCheckNanos >= 0L) {
            nextLedgerCheckNanos = deadlineAfter(now, LEDGER_CHANGE_CHECK_NANOS)
            try {
                val currentCount = binding.ledger.changeCount()
                val coveredCount = roundBaselineRevisionCount + receivedUniqueRevisionCount
                if (currentCount < coveredCount) {
                    fail(SyncSessionFailure.STORAGE)
                    return
                }
                if (currentCount > coveredCount &&
                    !pendingRoundRequest
                ) {
                    pendingRoundRequest = true
                    pendingRoundWaitingSinceNanos = now
                }
            } catch (_: Exception) {
                fail(SyncSessionFailure.STORAGE)
                return
            }
        }
        if (!pendingRoundRequest) return
        if (pendingRoundWaitingSinceNanos == 0L) pendingRoundWaitingSinceNanos = now
        if (elapsed(now, pendingRoundWaitingSinceNanos) > LOCAL_ROUND_WAIT_TIMEOUT_NANOS) {
            fail(SyncSessionFailure.TIMEOUT)
            return
        }
        if (!canStartLocalRound(now)) return
        pendingRoundRequest = false
        pendingRoundWaitingSinceNanos = 0L
        try {
            beginRound(now)
        } catch (error: SyncException) {
            fail(mapFailure(error))
        } catch (_: Exception) {
            fail(SyncSessionFailure.INTERNAL)
        }
    }

    private fun beginRemoteRound(now: Long): Boolean {
        if (!withinRoundBudget(now)) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return false
        }
        pendingRoundRequest = false
        pendingRoundWaitingSinceNanos = 0L
        return try {
            beginRound(now, initiatedByPeer = true)
            stateValue == State.RUNNING
        } catch (error: SyncException) {
            fail(mapFailure(error))
            false
        } catch (_: Exception) {
            fail(SyncSessionFailure.INTERNAL)
            false
        }
    }

    private fun beginRound(now: Long, initiatedByPeer: Boolean = false) {
        validateBinding()
        if (!peerStillTrusted()) {
            fail(SyncSessionFailure.UNTRUSTED_PEER)
            return
        }
        if (continuousRoundsEnabled &&
            (!withinRoundBudget(now) || (!initiatedByPeer && !canStartLocalRound(now)))
        ) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        clearRoundBuffers()
        roundNumber++
        val frozen = freezeLocalSnapshot()
        snapshot = frozen
        localRevisionCount = frozen.index.size
        localHeadCount = frozen.heads.size
        remoteKnownRevisionCount = 0
        remoteHeadCount = 0
        remoteSyncHelloSeen = false
        remoteManifestSeen = false
        localServesFirst = false
        requestSent = false
        receiveFinished = false
        receivedRevisionCount = 0
        sentRevisionCount = 0
        receivedBatchCount = 0
        sentBatchCount = 0
        acknowledgedRevisionCount = 0
        receivedUniqueRevisionCount = 0
        roundBaselineRevisionCount = frozen.index.size
        startedAtNanos = now
        lastProgressAtNanos = now
        nextLedgerCheckNanos = deadlineAfter(now, LEDGER_CHANGE_CHECK_NANOS)
        if (continuousRoundsEnabled) {
            pruneRoundStarts(now)
            if (roundStartTimes.size >= MAX_ROUNDS_PER_WINDOW) {
                throw SyncException(SyncError.LIMIT_EXCEEDED)
            }
            roundStartTimes.addLast(now)
            if (!initiatedByPeer) lastLocalRoundStartedAtNanos = now
        }
        stateValue = State.RUNNING
        phase = Phase.WAIT_SYNC_HELLO
        enqueue(
            Queued(
                MessageType.MESSAGE_TYPE_SYNC_HELLO,
                SyncHello(
                    vault_id = binding.ledger.vaultId,
                    device_id = binding.localDeviceId,
                    known_revision_count = frozen.index.size.toLong(),
                    openpgp_fingerprint = binding.expectedOpenPgpFingerprint,
                ),
            ),
        )
    }

    private fun withinRoundBudget(now: Long): Boolean {
        pruneRoundStarts(now)
        return roundStartTimes.size < MAX_ROUNDS_PER_WINDOW
    }

    private fun canStartLocalRound(now: Long): Boolean {
        if (!withinRoundBudget(now)) return false
        val lastStarted = lastLocalRoundStartedAtNanos ?: return true
        return elapsed(now, lastStarted) >= ROUND_START_DEBOUNCE_NANOS
    }

    private fun pruneRoundStarts(now: Long) {
        while (roundStartTimes.isNotEmpty() && elapsed(now, roundStartTimes.first()) >= ROUND_START_WINDOW_NANOS) {
            roundStartTimes.removeFirst()
        }
    }

    private fun peerStillTrusted(): Boolean = try {
        binding.trust.lookup(binding.authenticatedPeerDeviceId) == binding.expectedPeerIdentity
    } catch (_: Exception) {
        false
    }

    private fun verifyAuthorAgainstBindingTrust(revision: Revision) {
        val author = try {
            binding.trust.lookup(revision.authorDeviceId)
        } catch (error: SyncException) {
            throw error
        } catch (_: Exception) {
            throw SyncException(SyncError.STORAGE)
        } ?: throw SyncException(SyncError.UNKNOWN_AUTHOR)
        revision.verify(author)
    }

    private fun markProgress() {
        lastProgressAtNanos = monotonicNanos()
    }

    private fun fail(code: SyncSessionFailure): State {
        if (stateValue == State.FAILED || stateValue == State.CLOSED) {
            return stateValue
        }
        failureDiagnostics = "failure=${code.name} ${diagnosticState()}"
        stateValue = State.FAILED
        failureValue = code
        phase = Phase.TERMINAL
        clearRoundBuffers()
        return stateValue
    }

    private fun clearRoundBuffers() {
        outbound.clear()
        activeInbound?.clear()
        activeInbound = null
        activeOutbound?.clear()
        activeOutbound = null
        awaitingAck = null
        sendPlan = emptyList()
        nextPlanIndex = 0
        acknowledgedRevisionIds.clear()
        inboundTransferIds.clear()
        outboundTransferIds.clear()
        requestedWindow = emptyList()
        remoteHeads = emptyList()
        remoteHeadIds.clear()
        remoteManifestNextPage = 0
        remoteSnapshotId = null
        snapshot = null
    }

    private fun clearTransferOnly() {
        activeInbound?.clear()
        activeInbound = null
        activeOutbound?.clear()
        activeOutbound = null
        awaitingAck = null
        sendPlan = emptyList()
        nextPlanIndex = 0
        requestedWindow = emptyList()
    }

    private fun enqueue(item: Queued) {
        val encoded = item.payload.encode()
        val fitsFrame = encoded.size <= ProtocolLimits.MAX_PAYLOAD_SIZE
        encoded.fill(0)
        if (!fitsFrame) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        // Manifest pages are queued all at once and do not count against the backlog.
        val pending = outbound.count { it.type != MessageType.MESSAGE_TYPE_SYNC_MANIFEST }
        if (item.type != MessageType.MESSAGE_TYPE_SYNC_MANIFEST && pending >= MAX_CONTROL_QUEUE) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        outbound.addLast(item)
    }

    private fun mapFailure(error: SyncException): SyncSessionFailure = when (error.code) {
        SyncError.STORAGE -> SyncSessionFailure.STORAGE
        SyncError.LIMIT_EXCEEDED, SyncError.ALLOCATION -> SyncSessionFailure.LIMIT_EXCEEDED
        SyncError.UNKNOWN_AUTHOR -> SyncSessionFailure.UNTRUSTED_AUTHOR
        SyncError.INVALID_LEDGER, SyncError.VAULT_MISMATCH -> SyncSessionFailure.INVALID_BINDING
        else -> SyncSessionFailure.INVALID_TRANSFER
    }

    private fun freshUniqueTransferId(used: MutableSet<ByteString>): ByteString {
        repeat(8) {
            val candidate = freshId()
            if (used.add(candidate)) return candidate
        }
        throw SyncException(SyncError.RANDOMNESS)
    }

    private fun elapsed(now: Long, start: Long): Long = now - start

    private fun deadlineAfter(now: Long, duration: Long): Long = now + duration

    private fun compareUnsignedBytes(left: ByteString, right: ByteString): Int =
        BYTE_STRING_COMPARATOR.compare(left, right)

    private fun validBytes(value: ByteString, size: Int): Boolean =
        value.size == size && !isAllZero(value)

    private fun isAllZero(value: ByteString): Boolean = value.toByteArray().all { it == 0.toByte() }

    private fun encodedRevisionFieldSize(metadata: RevisionMetadata): Int {
        var revisionSize = 0L
        revisionSize += 18L // vault_id
        revisionSize += 18L // record_id
        revisionSize += 18L // revision_id
        revisionSize += 18L * metadata.parentRevisionIds.size
        revisionSize += 34L // author_device_id
        revisionSize += 2L // operation enum
        if (metadata.ciphertextLength > 0) {
            revisionSize += 1L + varintLength(metadata.ciphertextLength) + metadata.ciphertextLength
        }
        revisionSize += 34L // content_hash
        revisionSize += 66L // signature
        val fieldSize = 1L + varintLength(revisionSize.toInt()) + revisionSize
        if (fieldSize > Int.MAX_VALUE) throw SyncException(SyncError.LIMIT_EXCEEDED)
        return fieldSize.toInt()
    }

    private fun varintLength(value: Int): Int {
        var remaining = value
        var result = 1
        while (remaining >= 0x80) {
            remaining = remaining ushr 7
            result++
        }
        return result
    }

    private fun varintLength(value: Long): Int {
        var remaining = value
        var result = 1
        while (remaining >= 0x80L) {
            remaining = remaining ushr 7
            result++
        }
        return result
    }

    private fun topologicalMetadataOrder(index: List<RevisionMetadata>): List<ByteString> {
        val byId = HashMap<ByteString, RevisionMetadata>(index.size)
        for (item in index) {
            if (byId.put(item.revisionId, item) != null) throw SyncException(SyncError.REVISION_ID_COLLISION)
        }
        val indegree = HashMap<ByteString, Int>(index.size)
        val children = HashMap<ByteString, MutableList<ByteString>>()
        for (item in index) {
            indegree[item.revisionId] = item.parentRevisionIds.size
            for (parent in item.parentRevisionIds) {
                if (parent !in byId) throw SyncException(SyncError.MISSING_PARENT)
                children.getOrPut(parent) { ArrayList() }.add(item.revisionId)
            }
        }
        val ready = PriorityQueue(BYTE_STRING_COMPARATOR)
        indegree.forEach { (id, count) -> if (count == 0) ready.add(id) }
        val result = ArrayList<ByteString>(index.size)
        while (ready.isNotEmpty()) {
            val id = ready.remove()
            result += id
            for (child in children[id].orEmpty()) {
                val next = (indegree[child] ?: throw SyncException(SyncError.INVALID_LEDGER)) - 1
                indegree[child] = next
                if (next == 0) ready.add(child)
            }
        }
        if (result.size != index.size) throw SyncException(SyncError.CYCLE)
        return result
    }

    companion object {
        const val SYNC_VERSION = 1
        private const val ID_BYTES = 16
        private const val DEVICE_ID_BYTES = 32
        private const val DIGEST_BYTES = 32
        private const val OUTER_VAULT_FIELD_SIZE = 18
        private const val MAX_CHUNK_COUNT = ProtocolLimits.MAX_FRAGMENT_COUNT
        private const val MAX_CONTROL_QUEUE = 4
        const val IDLE_TIMEOUT_NANOS = 30_000_000_000L
        const val ROUND_TIMEOUT_NANOS = 300_000_000_000L
        private const val LEDGER_CHANGE_CHECK_NANOS = 500_000_000L
        private const val ROUND_START_DEBOUNCE_NANOS = 1_000_000_000L
        private const val ROUND_START_WINDOW_NANOS = 60_000_000_000L
        private const val LOCAL_ROUND_WAIT_TIMEOUT_NANOS = 61_000_000_000L
        private const val MAX_ROUNDS_PER_WINDOW = 128

        val BYTE_STRING_COMPARATOR = Comparator<ByteString> { left, right ->
            val size = minOf(left.size, right.size)
            for (index in 0 until size) {
                val a = left[index].toInt() and 0xff
                val b = right[index].toInt() and 0xff
                if (a != b) return@Comparator a - b
            }
            left.size - right.size
        }

        val WIRE_HEAD_COMPARATOR = Comparator<WireRevisionHead> { left, right ->
            val record = BYTE_STRING_COMPARATOR.compare(left.record_id, right.record_id)
            if (record != 0) record else BYTE_STRING_COMPARATOR.compare(left.revision_id, right.revision_id)
        }
    }
}
