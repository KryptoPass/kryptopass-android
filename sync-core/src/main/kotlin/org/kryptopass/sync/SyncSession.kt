package org.kryptopass.sync

import com.squareup.wire.Message
import java.security.MessageDigest
import java.util.ArrayDeque
import okio.ByteString
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.protocol.v1.AckStatus
import org.kryptopass.protocol.v1.DeviceCertificate
import org.kryptopass.protocol.v1.DeviceRevocation
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncCommit
import org.kryptopass.protocol.v1.SyncHead
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest
import org.kryptopass.protocol.v1.SyncTrust
import org.kryptopass.protocol.v1.SyncWanted

/** Fixed, redacted terminal reason for one authenticated sync round. */
enum class SyncSessionFailure {
    INVALID_STATE,
    INVALID_BINDING,
    UNTRUSTED_PEER,
    INVALID_HELLO,
    INVALID_TRUST,
    INVALID_MANIFEST,
    INVALID_REQUEST,
    INVALID_TRANSFER,
    INVALID_ACK,
    TIMEOUT,
    STORAGE,
    LIMIT_EXCEEDED,
    INTERNAL,
    ;

    override fun toString(): String = "SyncSessionFailure([redacted])"
}

/** One connection-scoped, bounded, single-round exchange over an existing authenticated session. */
class SyncSession(
    private val binding: Binding,
    private val monotonicNanos: () -> Long = System::nanoTime,
) : AutoCloseable {
    /** All store, trust and keyring inputs are borrowed; closing this engine never closes any. */
    class Binding(
        val store: SyncStore,
        val trust: TrustSource,
        val keyTrust: KeyTrust,
        localDeviceId: ByteString,
        authenticatedPeerDeviceId: ByteString,
        val expectedPeerIdentity: SyncPublicIdentity,
        /** The OpenPGP fingerprints this side syncs with the peer; they route what it is offered. */
        keys: List<ByteString>,
    ) {
        val localDeviceId: ByteString = localDeviceId
        val authenticatedPeerDeviceId: ByteString = authenticatedPeerDeviceId
        val keys: List<ByteString> = keys.distinct().sortedWith(UNSIGNED_BYTES)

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
        val localHeadCount: Int,
        val remoteHeadCount: Int,
        val receivedRevisionCount: Int,
        val sentRevisionCount: Int,
        val receivedBatchCount: Int,
        val sentBatchCount: Int,
        val acknowledgedRevisionCount: Int,
        /** Revisions newly committed in this round, excluding objects already stored. */
        val receivedUniqueRevisionCount: Int,
        /** Heads of the peer still to receive. */
        val missingHeadCount: Int,
        /** Received objects kept out of the vault for lack of proof or permission. */
        val setAsideCount: Int,
        /** Whether some key certifies both devices; nothing is offered otherwise. */
        val certified: Boolean,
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

    /**
     * How much the store holds. Deletion marks count apart: one can take out as many versions as
     * were written since, and the total would not move.
     */
    private data class Stored(val total: Int, val deletions: Int) {
        /** Adds what this session itself wrote. */
        fun plus(outcome: ApplyOutcome) =
            Stored(total + outcome.inserted - outcome.removed, deletions + outcome.deletions)
    }

    private class FrozenSnapshot(
        val id: ByteString,
        /** Who signed anything offered to this peer. */
        val authors: Set<ByteString>,
        /** Objects offered to this peer. */
        val objectCount: Int,
        val heads: List<Head>,
        val headKeys: Map<Pair<ByteString, ByteString?>, Head>,
        val versions: Map<ByteString, VersionMeta>,
        val order: List<ByteString>,
    )

    /** One object to send: a deletion mark by record (no version), or a version. */
    private data class PlanItem(val record: ByteString?, val version: ByteString?)

    private data class AwaitingAck(
        val transferId: ByteString,
        val items: List<PlanItem>,
        /** Records in the batch, shared with the peer once it acknowledges. */
        val records: List<ByteString>,
    )

    private class OutboundTransfer(
        val transferId: ByteString,
        val digest: ByteArray,
        val encoded: ByteArray,
        val items: List<PlanItem>,
        val records: List<ByteString>,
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
    private var remoteHeads = emptyList<Head>()
    private var remoteSyncHelloSeen = false
    private var remoteManifestSeen = false
    private var remoteTrustSeen = false
    private var remoteTrustNextPage = 0
    private val remoteCertificates = ArrayList<Certificate>()
    private val remoteRevocations = ArrayList<Revocation>()
    private var localIdentity: SyncPublicIdentity? = null
    /** The statements [authority] comes from; null before the first look. */
    private var known: Statements? = null
    /** Who may write, from the statements in the store. */
    private var authority = Authority()
    /** Keys both devices are certified for: the only ones that route anything. */
    private var certifiedKeys = emptyList<ByteString>()
    // Streamed manifest pages accumulate here until the final page arrives.
    private var remoteManifestNextPage = 0
    private val remoteHeadKeys = HashMap<Pair<ByteString, ByteString?>, Head>()
    private var localServesFirst = false
    private var requestedWindow = emptyList<Head>()
    private val requestedRecords = HashSet<ByteString>()
    private val inboundObjects = HashSet<Pair<ByteString, ByteString?>>()
    private var requestSent = false
    private var receiveFinished = false
    private var activeInbound: InboundTransfer? = null
    private var activeOutbound: OutboundTransfer? = null
    private var awaitingAck: AwaitingAck? = null
    private var sendPlan = emptyList<PlanItem>()
    private var nextPlanIndex = 0
    private val acknowledgedObjects = HashSet<PlanItem>()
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
    private var receivedUniqueRevisionCount = 0
    /** What the store held at this round's snapshot plus what the round wrote. */
    private var covered = Stored(0, 0)
    /** After a restart, what the peer sent before its new hello is stale. */
    private var skipUntilHello = false
    private var missingHeadCount = 0
    private var setAsideCount = 0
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
            "local=$localRevisionCount certified=${certifiedKeys.size} " +
            "local_heads=$localHeadCount remote_heads=$remoteHeadCount " +
            "manifest_pages=$remoteManifestNextPage queued=${outbound.size} " +
            "receive_done=$receiveFinished awaiting_ack=${awaitingAck != null} " +
            "received=$receivedRevisionCount set_aside=$setAsideCount sent=$sentRevisionCount " +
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

    /**
     * Starts a new round after a failure, on the same connection. What was received stays stored, so
     * it goes on from there.
     */
    @Synchronized
    fun restart(): State {
        if (!continuousRoundsEnabled || stateValue != State.FAILED) return stateValue
        failureValue = null
        failureDiagnostics = null
        pendingRoundRequest = false
        pendingRoundWaitingSinceNanos = 0L
        skipUntilHello = true
        stateValue = State.COMPLETE
        // The wait before a restart already spaces rounds, so it counts as one the peer asked for.
        beginRemoteRound(monotonicNanos())
        return stateValue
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
        val isHello = type == MessageType.MESSAGE_TYPE_SYNC_HELLO
        if (isHello) skipUntilHello = false else if (skipUntilHello) return stateValue
        // Halfway through a round, a hello means the peer started again.
        val peerStartsRound = stateValue == State.COMPLETE || (stateValue == State.RUNNING && remoteSyncHelloSeen)
        if (isHello && continuousRoundsEnabled && peerStartsRound) {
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
                MessageType.MESSAGE_TYPE_SYNC_TRUST -> onTrust(payload as? SyncTrust
                    ?: return fail(SyncSessionFailure.INVALID_TRUST))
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
                awaitingAck = AwaitingAck(current.transferId, current.items, current.records)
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
        localHeadCount = localHeadCount,
        remoteHeadCount = remoteHeadCount,
        receivedRevisionCount = receivedRevisionCount,
        sentRevisionCount = sentRevisionCount,
        receivedBatchCount = receivedBatchCount,
        sentBatchCount = sentBatchCount,
        acknowledgedRevisionCount = acknowledgedRevisionCount,
        receivedUniqueRevisionCount = receivedUniqueRevisionCount,
        missingHeadCount = missingHeadCount,
        setAsideCount = setAsideCount,
        certified = certifiedKeys.isNotEmpty(),
    )

    /** Drops volatile metadata and transfer buffers; the borrowed store remains open. */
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
            binding.keys.isEmpty() || binding.keys.size > SYNC_MAX_RECIPIENTS ||
            binding.keys.any { it.size !in setOf(20, 32) || isAllZero(it) }
        ) {
            throw SyncException(SyncError.INVALID_STORE)
        }
        val localTrusted = binding.trust.lookup(localId)
        if (localTrusted?.deviceId != localId) {
            throw SyncException(SyncError.INVALID_STORE)
        }
        localIdentity = localTrusted
    }

    /** Objects and statements stored: a new certificate also starts a round. */
    private fun stored() = Stored(
        total = binding.store.objectCount() + binding.store.statements().size,
        deletions = binding.store.deletionCount(),
    )

    /** Freezes what this side offers. A write committed meanwhile belongs to the next round. */
    private fun freezeLocalSnapshot(): FrozenSnapshot {
        // Counted before reading, so a write made meanwhile shows as a change.
        covered = stored()
        val stored = binding.store.index()
        if (stored.versions.size + stored.deletions.size > SYNC_MAX_OBJECTS) {
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        val shared = binding.store.sharedRecords(binding.authenticatedPeerDeviceId)
        val index = if (certifiedKeys.isEmpty()) {
            StoreIndex(emptyList(), emptyList())
        } else {
            vouched(stored, authority)
        }
        val routed = route(index, certifiedKeys, shared)
        val records = routed.heads.mapTo(HashSet()) { it.recordId }
        val authors = HashSet<ByteString>()
        index.versions.forEach { if (it.recordId in records) authors += it.author }
        index.deletions.forEach { if (it.recordId in records) authors += it.author }
        val deletions = routed.heads.count { it.versionId == null }
        val headKeys = HashMap<Pair<ByteString, ByteString?>, Head>(routed.heads.size)
        for (head in routed.heads) {
            if (headKeys.put(head.recordId to head.versionId, head) != null) {
                throw SyncException(SyncError.INVALID_STORE)
            }
        }
        return FrozenSnapshot(
            id = freshId(),
            authors = authors,
            objectCount = routed.versions.size + deletions,
            heads = routed.heads,
            headKeys = headKeys,
            versions = routed.versions,
            order = routed.order,
        )
    }

    private fun onSyncHello(hello: SyncHello) {
        if (phase != Phase.WAIT_SYNC_HELLO || remoteSyncHelloSeen) {
            fail(SyncSessionFailure.INVALID_HELLO)
            return
        }
        if (!isValidRemoteSyncHello(hello)) {
            fail(SyncSessionFailure.INVALID_HELLO)
            return
        }
        remoteSyncHelloSeen = true
        phase = Phase.WAIT_MANIFESTS
        val presented = StatementCodec.decode(hello.certificates, emptyList())
        if (presented.certificates.any { it.device != binding.expectedPeerIdentity }) {
            fail(SyncSessionFailure.INVALID_HELLO)
            return
        }
        learn(presented)
        certifiedKeys = binding.keys.filter {
            authority.isCertified(binding.localDeviceId, it) &&
                authority.isCertified(binding.authenticatedPeerDeviceId, it)
        }
        val frozen = freezeLocalSnapshot()
        snapshot = frozen
        localRevisionCount = frozen.objectCount
        localHeadCount = frozen.heads.size
        queueTrust(frozen)
        // Stream the manifest in fixed-size pages so no message grows with the
        // store. An empty manifest still sends one empty final page.
        val pages = frozen.heads.map(::wireHead).chunked(SYNC_MANIFEST_PAGE_HEADS).ifEmpty { listOf(emptyList()) }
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
    }

    /** Verifies and stores what a peer says about devices, and decides again what waited for it. */
    private fun learn(statements: Statements) {
        refreshAuthority()
        val news = statements.verifiedNews(known ?: Statements(), binding.keyTrust)
        if (news.isEmpty()) return
        binding.store.addStatements(news)
        covered = covered.copy(total = covered.total + news.size)
        refreshAuthority()
    }

    /**
     * Takes the statements stored since the last look, by this session or another handle, so a
     * revocation counts at once in every live session.
     */
    private fun refreshAuthority() {
        val stored = binding.store.statements()
        if (stored == known) return
        authority = Authority.of(stored, binding.keyTrust)
        known = stored
        covered = covered.plus(binding.store.reconsider(authority))
    }

    /**
     * Sends who wrote what the manifest will offer, and every statement of the keys synced with the
     * peer. A peer without a certificate gets none.
     */
    private fun queueTrust(frozen: FrozenSnapshot) {
        val stored = if (certifiedKeys.isEmpty()) Statements() else binding.store.statements()
        fun relevant(device: ByteString, key: ByteString) = key in certifiedKeys || device in frozen.authors
        // Revocations first: they must arrive even if the limit cuts the rest.
        val messages: List<Message<*, *>> =
            stored.revocations.filter { relevant(it.device, it.key) }.map(StatementCodec::encode) +
                stored.certificates.filter { relevant(it.device.deviceId, it.key) }.map(StatementCodec::encode)
        val pages = arrayListOf(ArrayList<Message<*, *>>())
        var bytes = 0
        for (message in messages.take(SYNC_MAX_STATEMENTS)) {
            val size = STATEMENT_OVERHEAD + message.encode().size
            if (pages.last().size >= ProtocolLimits.MAX_TRUST_PAGE_STATEMENTS ||
                bytes + size > ProtocolLimits.MAX_FRAGMENT_SIZE
            ) {
                pages += ArrayList<Message<*, *>>()
                bytes = 0
            }
            bytes += size
            pages.last() += message
        }
        pages.forEachIndexed { index, page ->
            enqueue(
                Queued(
                    MessageType.MESSAGE_TYPE_SYNC_TRUST,
                    SyncTrust(
                        certificates = page.filterIsInstance<DeviceCertificate>(),
                        revocations = page.filterIsInstance<DeviceRevocation>(),
                        page_index = index,
                        last_page = index == pages.lastIndex,
                    ),
                ),
            )
        }
    }

    private fun onTrust(trust: SyncTrust) {
        if (phase != Phase.WAIT_MANIFESTS || remoteTrustSeen || trust.page_index != remoteTrustNextPage) {
            fail(SyncSessionFailure.INVALID_TRUST)
            return
        }
        val page = StatementCodec.decode(trust.certificates, trust.revocations)
        if (page.isEmpty() && !trust.last_page) {
            fail(SyncSessionFailure.INVALID_TRUST)
            return
        }
        remoteTrustNextPage++
        remoteCertificates += page.certificates
        remoteRevocations += page.revocations
        if (remoteCertificates.size + remoteRevocations.size > SYNC_MAX_STATEMENTS) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        if (!trust.last_page) return
        remoteTrustSeen = true
        val statements = Statements(remoteCertificates.toList(), remoteRevocations.toList())
        remoteCertificates.clear()
        remoteRevocations.clear()
        learn(statements)
    }

    /** Each side routes with its own keys; a different set is not an error. */
    private fun isValidRemoteSyncHello(hello: SyncHello): Boolean =
        hello.device_id == binding.authenticatedPeerDeviceId &&
            hello.keys.size in 1..SYNC_MAX_RECIPIENTS &&
            hello.keys.all { it.size in setOf(20, 32) && !isAllZero(it) } &&
            hello.certificates.size <= SYNC_MAX_RECIPIENTS

    private fun onManifest(manifest: SyncManifest) {
        if (!remoteTrustSeen || remoteManifestSeen || phase != Phase.WAIT_MANIFESTS) {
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
        if (remoteHeads.size + manifest.heads.size > SYNC_MAX_OBJECTS) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        val accumulated = ArrayList(remoteHeads)
        for (wire in manifest.heads) {
            // Heads are strictly increasing across pages, which rejects duplicates
            // and reordering without rescanning earlier pages.
            val kind = RecordKind.fromWire(wire.record_kind)
            val hasVersion = wire.version_id.size != 0
            val previous = accumulated.lastOrNull()
            if (kind == null || !validBytes(wire.record_id, ID_BYTES) ||
                (hasVersion && !validBytes(wire.version_id, ID_BYTES)) ||
                !validBytes(wire.object_hash, DIGEST_BYTES)
            ) {
                fail(SyncSessionFailure.INVALID_MANIFEST)
                return
            }
            val head = Head(kind, wire.record_id, wire.version_id.takeIf { hasVersion }, wire.object_hash)
            if ((previous != null && HEAD_ORDER.compare(previous, head) >= 0) ||
                remoteHeadKeys.put(head.recordId to head.versionId, head) != null
            ) {
                fail(SyncSessionFailure.INVALID_MANIFEST)
                return
            }
            // A version id the peer advertises with other bytes than ours is a collision. Deletion
            // marks never collide: two devices may delete a record with different marks.
            val version = head.versionId
            if (version != null) {
                val local = binding.store.version(version)
                if (local != null && (local.recordId != head.recordId || local.hash() != head.objectHash)) {
                    fail(SyncSessionFailure.INVALID_MANIFEST)
                    return
                }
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
            request.wanted.size > ProtocolLimits.MAX_REQUESTED_REVISIONS
        ) {
            fail(SyncSessionFailure.INVALID_REQUEST)
            return
        }
        if (request.wanted.isEmpty()) {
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

        val frozen = snapshot
        if (frozen == null) {
            fail(SyncSessionFailure.INVALID_STATE)
            return
        }
        val plan = ArrayList<PlanItem>()
        val stack = ArrayDeque<ByteString>()
        val seen = HashSet<Pair<ByteString, ByteString?>>(request.wanted.size)
        for (item in request.wanted) {
            val version = item.version_id.takeIf { it.size != 0 }
            if (!validBytes(item.record_id, ID_BYTES) || (version != null && !validBytes(version, ID_BYTES)) ||
                !seen.add(item.record_id to version) ||
                // Only what this round's manifest offered may be requested.
                (item.record_id to version) !in frozen.headKeys
            ) {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            if (version == null) plan += PlanItem(item.record_id, null) else stack.addLast(version)
        }
        // Deletion marks first, then the requested versions with every ancestor in topological
        // order, without what the peer already acknowledged.
        val closure = HashSet<ByteString>()
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            if (!closure.add(id)) continue
            val meta = frozen.versions[id] ?: run {
                fail(SyncSessionFailure.INVALID_REQUEST)
                return
            }
            meta.parents.forEach { stack.addLast(it) }
        }
        frozen.order.filterTo(ArrayList()) { it in closure }.forEach { plan += PlanItem(null, it) }
        plan.removeAll { it in acknowledgedObjects }
        if (plan.isEmpty()) {
            fail(SyncSessionFailure.INVALID_REQUEST)
            return
        }
        sendPlan = plan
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
                inboundTransferIds.size >= SYNC_MAX_OBJECTS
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
            val decoded = BatchCodec.decode(encoded)
            if (receivedRevisionCount > SYNC_MAX_OBJECTS - decoded.objects) {
                fail(SyncSessionFailure.LIMIT_EXCEEDED)
                return
            }
            val keys = ArrayList<Pair<Pair<ByteString, ByteString?>, ByteString>>(decoded.objects)
            for (deletion in decoded.deletions) {
                val key = deletion.recordId to null as ByteString?
                val head = remoteHeadKeys[key]
                if (head != null && deletion.hash() != head.objectHash) {
                    fail(SyncSessionFailure.INVALID_TRANSFER)
                    return
                }
                keys += key to deletion.recordId
            }
            for (version in decoded.versions) {
                val key = version.recordId to version.versionId as ByteString?
                val head = remoteHeadKeys[key]
                if (head != null && version.hash() != head.objectHash) {
                    fail(SyncSessionFailure.INVALID_TRANSFER)
                    return
                }
                keys += key to version.recordId
            }
            for ((key, record) in keys) {
                // Only records of the requested window, and nothing twice per round.
                if (record !in requestedRecords || key in inboundObjects) {
                    fail(SyncSessionFailure.INVALID_TRANSFER)
                    return
                }
            }
            refreshAuthority()
            verifyBatch(decoded, authority)
            // The store applies the batch atomically; no accepted ACK is queued before it returns.
            val outcome = binding.store.apply(decoded, binding.authenticatedPeerDeviceId, authority)
            keys.forEach { inboundObjects += it.first }
            receivedRevisionCount += decoded.objects
            receivedUniqueRevisionCount += outcome.inserted
            covered = covered.plus(outcome)
            setAsideCount += outcome.setAside
            missingHeadCount = (missingHeadCount - keys.count { it.first in remoteHeadKeys }).coerceAtLeast(0)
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
        if (acknowledgedObjects.size > SYNC_MAX_OBJECTS - waiting.items.size) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        binding.store.markShared(binding.authenticatedPeerDeviceId, waiting.records)
        acknowledgedObjects += waiting.items
        sentRevisionCount += waiting.items.size
        acknowledgedRevisionCount += waiting.items.size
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
        val missing = ArrayList<Head>()
        for (head in remoteHeads) {
            if (!isPresent(head)) missing += head
            if (stateValue != State.RUNNING) return
        }
        missingHeadCount = missing.size
        val window = missing.take(ProtocolLimits.MAX_REQUESTED_REVISIONS)
        requestedWindow = window
        requestedRecords.clear()
        window.mapTo(requestedRecords) { it.recordId }
        requestSent = false
        phase = Phase.RECEIVING_BATCH
        val wireItems = window.map {
            SyncWanted(record_id = it.recordId, version_id = it.versionId ?: ByteString.EMPTY)
        }
        val finalRequest = window.isEmpty()
        enqueue(
            Queued(
                MessageType.MESSAGE_TYPE_SYNC_REQUEST,
                SyncRequest(snapshot_id = remoteSnapshotId ?: run {
                    fail(SyncSessionFailure.INVALID_STATE)
                    return
                }, wanted = wireItems),
                if (finalRequest) AfterPoll.FINAL_REQUEST_SENT else AfterPoll.REQUEST_SENT,
            ),
        )
    }

    /**
     * Whether nothing more is needed for [head]: the record is deleted here (a version of it would
     * be skipped anyway), the version is stored with the advertised bytes, or the object was set aside
     * and asking for it again would change nothing.
     */
    private fun isPresent(head: Head): Boolean {
        if (binding.store.deletion(head.recordId) != null) return true
        val version = head.versionId?.let(binding.store::version)
            ?: return binding.store.isSetAside(head.objectHash)
        if (version.recordId != head.recordId || version.hash() != head.objectHash) {
            fail(SyncSessionFailure.INVALID_MANIFEST)
        }
        return true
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

    private fun requestedWindowComplete(): Boolean =
        requestedWindow.isNotEmpty() && requestedWindow.all { isPresent(it) }

    private fun buildNextTransfer(): OutboundTransfer {
        val frozen = snapshot ?: throw SyncException(SyncError.INVALID_STORE)
        val deletions = ArrayList<Deletion>()
        val versions = ArrayList<Version>()
        val blobs = ArrayList<ByteString>()
        val included = HashSet<ByteString>()
        val items = ArrayList<PlanItem>()
        val records = HashSet<ByteString>()
        var estimated = 0L
        var cursor = nextPlanIndex
        selection@ while (cursor < sendPlan.size && items.size < SYNC_MAX_OBJECTS_PER_BATCH) {
            val item = sendPlan[cursor]
            val size: Long
            if (item.record != null) {
                val deletion = binding.store.deletion(item.record) ?: throw SyncException(SyncError.STORAGE)
                val advertised = frozen.headKeys[item.record to null] ?: throw SyncException(SyncError.INVALID_STORE)
                if (deletion.hash() != advertised.objectHash) throw SyncException(SyncError.STORAGE)
                verifyStored(deletion.author) { deletion.verify(it) }
                size = OBJECT_OVERHEAD
                if (!fits(estimated, size, items.isEmpty())) break@selection
                deletions += deletion
                records += item.record
            } else {
                val id = item.version ?: throw SyncException(SyncError.INVALID_STORE)
                val meta = frozen.versions[id] ?: throw SyncException(SyncError.INVALID_STORE)
                val version = binding.store.version(id) ?: throw SyncException(SyncError.STORAGE)
                if (version.recordId != meta.recordId || version.hash() != meta.hash) {
                    throw SyncException(SyncError.STORAGE)
                }
                verifyStored(version.author) { version.verify(it) }
                // A blob a parent already names is with the receiver, or travels with that parent
                // earlier in this round.
                val needed = ArrayList<Pair<ByteString, ByteString>>()
                for (hash in version.blobs()) {
                    val inParent = version.parents.any { parent -> frozen.versions[parent.versionId]?.blobs?.contains(hash) == true }
                    if (inParent || hash in included) continue
                    needed += hash to (binding.store.blob(hash) ?: throw SyncException(SyncError.STORAGE))
                }
                size = OBJECT_OVERHEAD + version.state.size + needed.sumOf { it.second.size.toLong() }
                if (!fits(estimated, size, items.isEmpty())) break@selection
                for ((hash, blob) in needed) {
                    included += hash
                    blobs += blob
                }
                versions += version
                records += version.recordId
            }
            estimated += size
            items += item
            cursor++
        }
        if (items.isEmpty()) throw SyncException(SyncError.INVALID_STORE)
        val encoded = BatchCodec.encode(Batch(deletions, versions, blobs))
        val transferId = freshUniqueTransferId(outboundTransferIds)
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded)
        val count = (encoded.size + ProtocolLimits.MAX_FRAGMENT_SIZE - 1) / ProtocolLimits.MAX_FRAGMENT_SIZE
        if (count !in 1..MAX_CHUNK_COUNT) {
            encoded.fill(0)
            digest.fill(0)
            throw SyncException(SyncError.LIMIT_EXCEEDED)
        }
        nextPlanIndex = cursor
        return OutboundTransfer(transferId, digest, encoded, items, records.toList(), count)
    }

    /** What is stored was verified when it came; a bad signature now means the store changed. */
    private inline fun verifyStored(author: ByteString, verify: (SyncPublicIdentity) -> Unit) {
        val identity = authority.identity(author) ?: return
        try {
            verify(identity)
        } catch (_: SyncException) {
            throw SyncException(SyncError.STORAGE)
        }
    }

    /** The first object of a batch must fit on its own. */
    private fun fits(estimated: Long, size: Long, first: Boolean): Boolean {
        if (estimated + size <= SYNC_MAX_BATCH_BYTES) return true
        if (first) throw SyncException(SyncError.LIMIT_EXCEEDED)
        return false
    }

    private fun wireHead(head: Head) = SyncHead(
        record_kind = head.recordKind.wire,
        record_id = head.recordId,
        version_id = head.versionId ?: ByteString.EMPTY,
        object_hash = head.objectHash,
    )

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
                if (stored() != covered && !pendingRoundRequest) {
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
        // A key may have been imported or accepted since the last session, so the first look also
        // decides again what was set aside.
        refreshAuthority()
        val certificates = known?.certificates.orEmpty()
            .filter { it.device == localIdentity && it.key in binding.keys }
        certifiedKeys = emptyList()
        localRevisionCount = 0
        localHeadCount = 0
        remoteHeadCount = 0
        remoteSyncHelloSeen = false
        remoteTrustSeen = false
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
        missingHeadCount = 0
        setAsideCount = 0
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
                    device_id = binding.localDeviceId,
                    keys = binding.keys,
                    certificates = certificates.map(StatementCodec::encode),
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
        acknowledgedObjects.clear()
        requestedRecords.clear()
        inboundObjects.clear()
        inboundTransferIds.clear()
        outboundTransferIds.clear()
        requestedWindow = emptyList()
        remoteHeads = emptyList()
        remoteHeadKeys.clear()
        remoteManifestNextPage = 0
        remoteTrustNextPage = 0
        remoteCertificates.clear()
        remoteRevocations.clear()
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
        // Trust and manifest pages are queued all at once and do not count against the backlog.
        val pending = outbound.count { it.type !in PAGED }
        if (item.type !in PAGED && pending >= MAX_CONTROL_QUEUE) {
            fail(SyncSessionFailure.LIMIT_EXCEEDED)
            return
        }
        outbound.addLast(item)
    }

    private fun mapFailure(error: SyncException): SyncSessionFailure = when (error.code) {
        SyncError.STORAGE -> SyncSessionFailure.STORAGE
        SyncError.LIMIT_EXCEEDED, SyncError.ALLOCATION -> SyncSessionFailure.LIMIT_EXCEEDED
        SyncError.INVALID_STORE -> SyncSessionFailure.INVALID_BINDING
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

    companion object {
        const val SYNC_VERSION = 1
        private const val ID_BYTES = 16
        private const val DEVICE_ID_BYTES = 32
        private const val DIGEST_BYTES = 32
        /** Room for one object's fixed fields when estimating a batch's size. */
        private const val OBJECT_OVERHEAD = 4096L
        /** Room for one statement's field header inside a page. */
        private const val STATEMENT_OVERHEAD = 8
        private val PAGED = setOf(MessageType.MESSAGE_TYPE_SYNC_TRUST, MessageType.MESSAGE_TYPE_SYNC_MANIFEST)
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
    }
}
