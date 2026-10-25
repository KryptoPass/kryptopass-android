package org.kryptopass.sync

import com.squareup.wire.Message
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.protocol.v1.AckStatus
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.RevisionHead
import org.kryptopass.protocol.v1.SyncAck
import org.kryptopass.protocol.v1.SyncChunk
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest
import org.kryptopass.protocol.v1.SyncRequest

private val SESSION_VAULT = ByteArray(16) { 0x39 }.toByteString()
private val SESSION_FINGERPRINT = ByteArray(20) { 0x42 }.toByteString()
private val OTHER_FINGERPRINT = ByteArray(32) { 0x24 }.toByteString()

class SyncSessionTest {
    @Test
    fun emptyLedgersCompleteThroughEmptyRequestsWithoutTransfers() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)

        val trace = runToCompletion(pair)

        assertEquals(SyncSession.State.COMPLETE, pair.small.state)
        assertEquals(SyncSession.State.COMPLETE, pair.large.state)
        assertEquals(0, pair.smallLedger.revisionCount())
        assertEquals(0, pair.largeLedger.revisionCount())
        assertTrue(trace.none { it.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK })
        assertTrue(trace.none { it.type == MessageType.MESSAGE_TYPE_SYNC_COMMIT })
        assertTrue(trace.none { it.type == MessageType.MESSAGE_TYPE_SYNC_ACK })
        val emptyRequests = trace.filter { frame ->
            frame.type == MessageType.MESSAGE_TYPE_SYNC_REQUEST &&
                (frame.payload as SyncRequest).revisions.isEmpty()
        }
        assertEquals(2, emptyRequests.size)
    }

    @Test
    fun continuousRoundsCoalesceBusyEditsAndDoNotEchoReceivedRevisions() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        assertTrue(pair.small.enableContinuousRounds())
        assertTrue(pair.large.enableContinuousRounds())
        pair.small.start(1, 1)
        pair.large.start(1, 1)

        val smallHello = pair.small.poll() ?: throw AssertionError("small hello")
        val largeHello = pair.large.poll() ?: throw AssertionError("large hello")
        pair.small.onMessage(largeHello.type, largeHello.payload)
        pair.large.onMessage(smallHello.type, smallHello.payload)
        val smallManifest = pair.small.poll() ?: throw AssertionError("small first manifest")
        val largeManifest = pair.large.poll() ?: throw AssertionError("large first manifest")
        val firstSmallSnapshot = (smallManifest.payload as SyncManifest).snapshot_id
        val firstLargeSnapshot = (largeManifest.payload as SyncManifest).snapshot_id
        pair.large.onMessage(smallManifest.type, smallManifest.payload)
        pair.small.onMessage(largeManifest.type, largeManifest.payload)

        pair.smallLedger.appendLocal(
            smallSigner.identity,
            id(93),
            emptyList(),
            Operation.WRITE,
            "synthetic write after both first-round snapshots froze".encodeUtf8(),
        )
        assertTrue(pair.small.requestRound())
        pumpToCompletion(pair)
        assertEquals(SyncSession.State.COMPLETE, pair.small.state)
        assertEquals(SyncSession.State.COMPLETE, pair.large.state)
        assertEquals(1, pair.smallLedger.revisionCount())
        assertEquals(0, pair.largeLedger.revisionCount())

        clock.now += 1_000_000_000L
        assertEquals(SyncSession.State.RUNNING, pair.small.tick())
        val nextHello = pair.small.poll() ?: throw AssertionError("small second-round hello")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_HELLO, nextHello.type)
        pair.large.onMessage(nextHello.type, nextHello.payload)
        val secondTrace = pumpToCompletion(pair)

        assertEquals(SyncSession.State.COMPLETE, pair.small.state)
        assertEquals(SyncSession.State.COMPLETE, pair.large.state)
        assertEquals(1, pair.smallLedger.revisionCount())
        assertEquals(1, pair.largeLedger.revisionCount())
        val secondSmallSnapshot = secondTrace
            .single { it.sender === pair.small && it.type == MessageType.MESSAGE_TYPE_SYNC_MANIFEST }
            .let { (it.payload as SyncManifest).snapshot_id }
        val secondLargeSnapshot = secondTrace
            .single { it.sender === pair.large && it.type == MessageType.MESSAGE_TYPE_SYNC_MANIFEST }
            .let { (it.payload as SyncManifest).snapshot_id }
        assertTrue(firstSmallSnapshot != secondSmallSnapshot)
        assertTrue(firstLargeSnapshot != secondLargeSnapshot)

        clock.now += 500_000_000L
        assertEquals(SyncSession.State.COMPLETE, pair.large.tick())
        assertEquals(SyncSession.State.COMPLETE, pair.small.tick())
    }

    @Test
    fun legacySingleRoundRejectsHelloAfterCompletion() {
        val (smallSigner, largeSigner) = orderedSigners()
        val pair = makePair(smallSigner, largeSigner, MutableClock())
        runToCompletion(pair)

        pair.large.onMessage(
            MessageType.MESSAGE_TYPE_SYNC_HELLO,
            SyncHello(
                vault_id = SESSION_VAULT,
                device_id = smallSigner.identity.publicIdentity.deviceId,
                known_revision_count = 0,
                openpgp_fingerprint = SESSION_FINGERPRINT,
            ),
        )

        assertEquals(SyncSession.State.FAILED, pair.large.state)
        assertEquals(SyncSessionFailure.INVALID_STATE, pair.large.failureCode)
    }

    @Test
    fun continuousRoundsAllowAnImmediatePeerHelloButRejectBusyReplay() {
        val (smallSigner, largeSigner) = orderedSigners()
        val pair = makePair(smallSigner, largeSigner, MutableClock())
        assertTrue(pair.small.enableContinuousRounds())
        runToCompletion(pair)
        val peerHello = SyncHello(
            vault_id = SESSION_VAULT,
            device_id = largeSigner.identity.publicIdentity.deviceId,
            known_revision_count = 0,
            openpgp_fingerprint = SESSION_FINGERPRINT,
        )

        assertEquals(
            SyncSession.State.RUNNING,
            pair.small.onMessage(MessageType.MESSAGE_TYPE_SYNC_HELLO, peerHello),
        )
        pair.small.onMessage(MessageType.MESSAGE_TYPE_SYNC_HELLO, peerHello)

        assertEquals(SyncSession.State.FAILED, pair.small.state)
        assertEquals(SyncSessionFailure.INVALID_HELLO, pair.small.failureCode)
    }

    @Test
    fun continuousRoundsRecheckTrustBeforeStartingAnotherRound() {
        val (smallSigner, largeSigner) = orderedSigners()
        val identities = mutableMapOf(
            smallSigner.identity.publicIdentity.deviceId to smallSigner.identity.publicIdentity,
            largeSigner.identity.publicIdentity.deviceId to largeSigner.identity.publicIdentity,
        )
        val trust = TrustSource { deviceId -> identities[deviceId] }
        val pair = makePair(
            smallSigner,
            largeSigner,
            MutableClock(),
            smallTrustOverride = trust,
            largeTrustOverride = trust,
        )
        assertTrue(pair.small.enableContinuousRounds())
        runToCompletion(pair)
        identities.remove(largeSigner.identity.publicIdentity.deviceId)

        pair.small.onMessage(
            MessageType.MESSAGE_TYPE_SYNC_HELLO,
            SyncHello(
                vault_id = SESSION_VAULT,
                device_id = largeSigner.identity.publicIdentity.deviceId,
                known_revision_count = 0,
                openpgp_fingerprint = SESSION_FINGERPRINT,
            ),
        )

        assertEquals(SyncSession.State.FAILED, pair.small.state)
        assertEquals(SyncSessionFailure.UNTRUSTED_PEER, pair.small.failureCode)
    }

    @Test
    fun continuousRoundBudgetLimitsPeerStartedRoundsTo128PerWindow() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val trust = trustFor(
            smallSigner.identity.publicIdentity,
            largeSigner.identity.publicIdentity,
        )
        val smallLedger = SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust)
        val small = newSession(smallSigner, largeSigner, smallLedger, trust, clock)
        assertTrue(small.enableContinuousRounds())
        val initialPeer = newSession(
            largeSigner,
            smallSigner,
            SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust),
            trust,
            clock,
        )
        small.start(1, 1)
        initialPeer.start(1, 1)
        pumpSessionsToCompletion(small, initialPeer)

        repeat(127) {
            val peer = newSession(
                largeSigner,
                smallSigner,
                SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust),
                trust,
                clock,
            )
            peer.start(1, 1)
            val hello = peer.poll() ?: throw AssertionError("synthetic peer hello")
            assertEquals(
                SyncSession.State.RUNNING,
                small.onMessage(hello.type, hello.payload),
            )
            pumpSessionsToCompletion(small, peer)
            assertEquals(SyncSession.State.COMPLETE, small.state)
        }

        val overBudgetPeer = newSession(
            largeSigner,
            smallSigner,
            SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust),
            trust,
            clock,
        )
        overBudgetPeer.start(1, 1)
        val hello = overBudgetPeer.poll() ?: throw AssertionError("over-budget peer hello")
        assertEquals(
            SyncSession.State.FAILED,
            small.onMessage(hello.type, hello.payload),
        )
        assertEquals(SyncSessionFailure.LIMIT_EXCEEDED, small.failureCode)
    }

    @Test
    fun syncRemainsDisabledUnlessBothSessionHellosAdvertiseVersionOne() {
        val (smallSigner, largeSigner) = orderedSigners()
        val pair = makePair(smallSigner, largeSigner, MutableClock())

        pair.small.start(localSyncVersion = 0, remoteSyncVersion = 1)

        assertEquals(SyncSession.State.DISABLED, pair.small.state)
        assertNull(pair.small.poll())
        assertEquals(0, pair.smallLedger.revisionCount())
    }

    @Test
    fun remoteManifestCanArriveBeforeLocalManifestIsPolledAndControlFramesStayFifo() {
        val (smallSigner, largeSigner) = orderedSigners()
        val pair = makePair(smallSigner, largeSigner, MutableClock())
        pair.small.start(1, 1)
        pair.large.start(1, 1)

        val smallHello = pair.small.poll() ?: throw AssertionError("small hello")
        val largeHello = pair.large.poll() ?: throw AssertionError("large hello")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_HELLO, smallHello.type)
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_HELLO, largeHello.type)
        pair.small.onMessage(largeHello.type, largeHello.payload)
        pair.large.onMessage(smallHello.type, smallHello.payload)

        val remoteManifest = pair.large.poll() ?: throw AssertionError("large manifest")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_MANIFEST, remoteManifest.type)
        assertEquals(SyncSession.State.RUNNING, pair.small.onMessage(remoteManifest.type, remoteManifest.payload))

        val smallManifest = pair.small.poll() ?: throw AssertionError("small queued manifest")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_MANIFEST, smallManifest.type)
        pair.large.onMessage(smallManifest.type, smallManifest.payload)

        val largeEmptyRequest = pair.large.poll() ?: throw AssertionError("large empty request")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_REQUEST, largeEmptyRequest.type)
        assertTrue((largeEmptyRequest.payload as SyncRequest).revisions.isEmpty())
        pair.small.onMessage(largeEmptyRequest.type, largeEmptyRequest.payload)

        val smallEmptyRequest = pair.small.poll() ?: throw AssertionError("small empty request")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_REQUEST, smallEmptyRequest.type)
        assertTrue((smallEmptyRequest.payload as SyncRequest).revisions.isEmpty())
        pair.large.onMessage(smallEmptyRequest.type, smallEmptyRequest.payload)
        assertEquals(SyncSession.State.COMPLETE, pair.small.state)
        assertEquals(SyncSession.State.COMPLETE, pair.large.state)
    }

    @Test
    fun oneRoundCopiesMissingAncestorClosureAndSmallerDeviceServesFirst() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        var parent: ByteString? = null
        repeat(5) { index ->
            val revision = pair.smallLedger.appendLocal(
                smallSigner.identity,
                id(7),
                parent?.let(::listOf) ?: emptyList(),
                Operation.WRITE,
                "opaque-$index".encodeUtf8(),
            )
            parent = revision.revisionId
        }

        val trace = runToCompletion(pair)

        assertEquals(5, pair.smallLedger.revisionCount())
        assertEquals(5, pair.largeLedger.revisionCount())
        assertEquals(pair.smallLedger.manifest(), pair.largeLedger.manifest())
        val firstChunk = trace.first { it.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK }
        assertSame(pair.small, firstChunk.sender)
        val firstRequest = trace.first { it.type == MessageType.MESSAGE_TYPE_SYNC_REQUEST }
        assertSame(pair.large, firstRequest.sender)
        assertEquals(2, trace.count { frame ->
            frame.type == MessageType.MESSAGE_TYPE_SYNC_REQUEST &&
                (frame.payload as SyncRequest).revisions.isEmpty()
        })
    }

    @Test
    fun transferFragmentsUseSequentialIndicesAndAcceptedAckSeparatesBatches() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        var parent: ByteString? = null
        repeat(SYNC_MAX_REVISIONS_PER_BATCH + 8) { index ->
            val content = if (index == 0) ByteArray(110_000) { (it and 0xff).toByte() }.toByteString()
            else "revision-$index".encodeUtf8()
            val revision = pair.smallLedger.appendLocal(
                smallSigner.identity,
                id(8),
                parent?.let(::listOf) ?: emptyList(),
                Operation.WRITE,
                content,
            )
            parent = revision.revisionId
        }

        val trace = runToCompletion(pair)

        assertEquals(SYNC_MAX_REVISIONS_PER_BATCH + 8, pair.largeLedger.revisionCount())
        val chunks = trace.filter { it.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK }
            .map { it.payload as SyncChunk }
        assertTrue(chunks.size > 3)
        val transferGroups = chunks.groupBy { it.transfer_id }
        assertEquals(2, transferGroups.size)
        transferGroups.values.forEach { fragments ->
            assertEquals(fragments.first().chunk_count, fragments.size)
            assertEquals((0 until fragments.size).toList(), fragments.map { it.chunk_index })
            assertTrue(fragments.all { it.transfer_id == fragments.first().transfer_id })
            assertTrue(fragments.all { it.sha256_digest == fragments.first().sha256_digest })
            assertTrue(fragments.dropLast(1).all { it.data_.size == 48 * 1024 })
            assertTrue(fragments.last().data_.size in 1..(48 * 1024))
        }
        val commits = trace.indices.filter { trace[it].type == MessageType.MESSAGE_TYPE_SYNC_COMMIT }
        val acks = trace.indices.filter { trace[it].type == MessageType.MESSAGE_TYPE_SYNC_ACK }
        assertEquals(2, commits.size)
        assertEquals(2, acks.size)
        assertTrue(commits[0] < acks[0] && acks[0] < commits[1])
        assertTrue(trace.filter { it.type == MessageType.MESSAGE_TYPE_SYNC_ACK }
            .all { (it.payload as org.kryptopass.protocol.v1.SyncAck).status == AckStatus.ACK_STATUS_ACCEPTED })
        val firstTransferId = chunks.first().transfer_id
        val nextBatchFirstChunk = trace.indexOfFirst { frame ->
            frame.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK &&
                (frame.payload as SyncChunk).transfer_id != firstTransferId
        }
        assertTrue(acks[0] < nextBatchFirstChunk && nextBatchFirstChunk < commits[1])
    }

    @Test
    fun parallelOfflineEditsRemainConflictedAfterBothDirectionsSync() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        val root = pair.smallLedger.appendLocal(
            smallSigner.identity,
            id(9),
            emptyList(),
            Operation.WRITE,
            "shared root".encodeUtf8(),
        )
        pair.largeLedger.insertBatch(listOf(root))
        val smallEdit = pair.smallLedger.appendLocal(
            smallSigner.identity,
            id(9),
            listOf(root.revisionId),
            Operation.WRITE,
            "small offline edit".encodeUtf8(),
        )
        val largeEdit = pair.largeLedger.appendLocal(
            largeSigner.identity,
            id(9),
            listOf(root.revisionId),
            Operation.WRITE,
            "large offline edit".encodeUtf8(),
        )
        pair.smallLedger.insertBatch(listOf(largeEdit))
        pair.largeLedger.insertBatch(listOf(smallEdit))

        runToCompletion(pair)

        val expected = setOf(smallEdit.revisionId, largeEdit.revisionId)
        assertEquals(expected, pair.smallLedger.heads(id(9)).map { it.revisionId }.toSet())
        assertEquals(expected, pair.largeLedger.heads(id(9)).map { it.revisionId }.toSet())
        assertEquals(3, pair.smallLedger.revisionCount())
        assertEquals(3, pair.largeLedger.revisionCount())
    }

    @Test
    fun wrongVaultFingerprintOrAuthenticatedDeviceFailsHelloBinding() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()

        val wrongVault = makePair(smallSigner, largeSigner, clock, largeVault = id(90))
        startAndSendHello(wrongVault)
        assertEquals(SyncSession.State.FAILED, wrongVault.large.state)
        assertEquals(SyncSessionFailure.INVALID_HELLO, wrongVault.large.failureCode)

        val wrongFingerprint = makePair(
            smallSigner,
            largeSigner,
            clock,
            largeExpectedFingerprint = OTHER_FINGERPRINT,
        )
        startAndSendHello(wrongFingerprint)
        assertEquals(SyncSession.State.FAILED, wrongFingerprint.large.state)
        assertEquals(SyncSessionFailure.INVALID_HELLO, wrongFingerprint.large.failureCode)

        val wrongDevicePair = makePair(smallSigner, largeSigner, clock)
        wrongDevicePair.large.start(1, 1)
        val generated = wrongDevicePair.large.poll()
        assertNotNull(generated)
        wrongDevicePair.large.onMessage(
            MessageType.MESSAGE_TYPE_SYNC_HELLO,
            SyncHello(
                vault_id = SESSION_VAULT,
                device_id = ByteArray(32) { 0x7f }.toByteString(),
                known_revision_count = 0,
                openpgp_fingerprint = SESSION_FINGERPRINT,
            ),
        )
        assertEquals(SyncSession.State.FAILED, wrongDevicePair.large.state)
        assertEquals(SyncSessionFailure.INVALID_HELLO, wrongDevicePair.large.failureCode)
    }

    @Test
    fun knownHeadHashMismatchRejectsRemoteManifest() {
        val (smallSigner, largeSigner) = orderedSigners()
        val trust = trustFor(smallSigner.identity.publicIdentity, largeSigner.identity.publicIdentity)
        val smallLedger = SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust)
        val largeLedger = SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust)
        val shared = smallLedger.appendLocal(
            smallSigner.identity,
            id(44),
            emptyList(),
            Operation.WRITE,
            "known revision".encodeUtf8(),
        )
        largeLedger.insertBatch(listOf(shared))
        val pair = makePair(
            smallSigner,
            largeSigner,
            MutableClock(),
            smallLedgerOverride = smallLedger,
            largeLedgerOverride = largeLedger,
            smallTrustOverride = trust,
            largeTrustOverride = trust,
        )
        pair.small.start(1, 1)
        pair.large.start(1, 1)
        val smallHello = pair.small.poll() ?: throw AssertionError("small hello")
        val largeHello = pair.large.poll() ?: throw AssertionError("large hello")
        pair.small.onMessage(largeHello.type, largeHello.payload)
        pair.large.onMessage(smallHello.type, smallHello.payload)
        val manifest = pair.small.poll() ?: throw AssertionError("small manifest")
        val advertised = manifest.payload as SyncManifest
        val original = advertised.heads.single()
        val tampered = SyncManifest(
            snapshot_id = advertised.snapshot_id,
            heads = listOf(
                RevisionHead(
                    record_id = original.record_id,
                    revision_id = original.revision_id,
                    revision_hash = ByteArray(32) { 0x7f }.toByteString(),
                ),
            ),
        )

        pair.large.onMessage(MessageType.MESSAGE_TYPE_SYNC_MANIFEST, tampered)

        assertEquals(SyncSession.State.FAILED, pair.large.state)
        assertEquals(SyncSessionFailure.INVALID_MANIFEST, pair.large.failureCode)
        assertEquals(1, pair.largeLedger.revisionCount())
    }

    @Test
    fun requestBoundToWrongSnapshotFailsClosed() {
        val (smallSigner, largeSigner) = orderedSigners()
        val pair = makePair(smallSigner, largeSigner, MutableClock())
        pair.small.start(1, 1)
        pair.large.start(1, 1)
        val smallHello = pair.small.poll() ?: throw AssertionError("small hello")
        val largeHello = pair.large.poll() ?: throw AssertionError("large hello")
        pair.small.onMessage(largeHello.type, largeHello.payload)
        pair.large.onMessage(smallHello.type, smallHello.payload)
        val smallManifest = pair.small.poll() ?: throw AssertionError("small manifest")
        val largeManifest = pair.large.poll() ?: throw AssertionError("large manifest")
        pair.large.onMessage(smallManifest.type, smallManifest.payload)
        pair.small.onMessage(largeManifest.type, largeManifest.payload)
        val request = pair.large.poll() ?: throw AssertionError("large request")
        assertEquals(MessageType.MESSAGE_TYPE_SYNC_REQUEST, request.type)
        val original = request.payload as SyncRequest
        pair.small.onMessage(
            request.type,
            SyncRequest(
                snapshot_id = ByteArray(16) { 0x7e }.toByteString(),
                revisions = original.revisions,
            ),
        )
        assertEquals(SyncSession.State.FAILED, pair.small.state)
        assertEquals(SyncSessionFailure.INVALID_REQUEST, pair.small.failureCode)
    }

    @Test
    fun repeatedHelloAndUnsolicitedChunkFailClosed() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        val remoteHello = SyncHello(
            vault_id = SESSION_VAULT,
            device_id = smallSigner.identity.publicIdentity.deviceId,
            known_revision_count = 0,
            openpgp_fingerprint = SESSION_FINGERPRINT,
        )
        pair.large.start(1, 1)
        pair.large.poll()
        pair.large.onMessage(MessageType.MESSAGE_TYPE_SYNC_HELLO, remoteHello)
        pair.large.onMessage(MessageType.MESSAGE_TYPE_SYNC_HELLO, remoteHello)
        assertEquals(SyncSession.State.FAILED, pair.large.state)
        assertEquals(SyncSessionFailure.INVALID_HELLO, pair.large.failureCode)

        val other = makePair(smallSigner, largeSigner, clock)
        other.large.start(1, 1)
        other.large.poll()
        other.large.onMessage(
            MessageType.MESSAGE_TYPE_SYNC_CHUNK,
            SyncChunk(
                transfer_id = id(92),
                chunk_index = 0,
                chunk_count = 1,
                total_size = 1,
                sha256_digest = ByteArray(32) { 0x12 }.toByteString(),
                data_ = ByteArray(1) { 0x31 }.toByteString(),
            ),
        )
        assertEquals(SyncSession.State.FAILED, other.large.state)
        assertEquals(SyncSessionFailure.INVALID_STATE, other.large.failureCode)
    }

    @Test
    fun transferTimeoutAndExplicitCloseDiscardPendingFrames() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        pair.small.start(1, 1)
        pair.small.poll()
        clock.now += 31_000_000_000L
        pair.small.tick()
        assertEquals(SyncSession.State.FAILED, pair.small.state)
        assertEquals(SyncSessionFailure.TIMEOUT, pair.small.failureCode)

        val closed = makePair(smallSigner, largeSigner, MutableClock())
        closed.small.start(1, 1)
        closed.small.close()
        assertEquals(SyncSession.State.CLOSED, closed.small.state)
        assertNull(closed.small.poll())
    }

    @Test
    fun corruptedChunkDigestIsRejectedWithoutCommitOrAck() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val pair = makePair(smallSigner, largeSigner, clock)
        pair.smallLedger.appendLocal(
            smallSigner.identity,
            id(45),
            emptyList(),
            Operation.WRITE,
            "digest fixture".encodeUtf8(),
        )
        pair.small.start(1, 1)
        pair.large.start(1, 1)
        var corrupted = false
        val trace = ArrayList<Frame>()
        var guard = 0
        while (pair.large.state != SyncSession.State.FAILED && guard++ < 2_000) {
            var progressed = false
            pair.small.poll()?.let { output ->
                var payload = output.payload
                if (output.type == MessageType.MESSAGE_TYPE_SYNC_CHUNK && !corrupted) {
                    val chunk = output.payload as SyncChunk
                    val data = chunk.data_.toByteArray()
                    data[0] = (data[0].toInt() xor 1).toByte()
                    payload = SyncChunk(
                        transfer_id = chunk.transfer_id,
                        chunk_index = chunk.chunk_index,
                        chunk_count = chunk.chunk_count,
                        total_size = chunk.total_size,
                        sha256_digest = chunk.sha256_digest,
                        data_ = data.toByteString(),
                    )
                    corrupted = true
                }
                trace += Frame(pair.small, output.type, payload)
                pair.large.onMessage(output.type, payload)
                progressed = true
            }
            pair.large.poll()?.let { output ->
                trace += Frame(pair.large, output.type, output.payload)
                pair.small.onMessage(output.type, output.payload)
                progressed = true
            }
            assertTrue("the receiver should reach the digest check", progressed)
        }
        assertTrue(corrupted)
        assertEquals(SyncSession.State.FAILED, pair.large.state)
        assertEquals(SyncSessionFailure.INVALID_TRANSFER, pair.large.failureCode)
        assertEquals(0, pair.largeLedger.revisionCount())
        assertTrue(trace.none { it.sender === pair.large && it.type == MessageType.MESSAGE_TYPE_SYNC_ACK })
    }

    @Test
    fun rejectedOrMismatchedAckFailsTheSendingPeer() {
        for (badAckKind in listOf("rejected", "wrong-transfer")) {
            val (smallSigner, largeSigner) = orderedSigners()
            val clock = MutableClock()
            val pair = makePair(smallSigner, largeSigner, clock)
            pair.smallLedger.appendLocal(
                smallSigner.identity,
                id(if (badAckKind == "rejected") 46 else 47),
                emptyList(),
                Operation.WRITE,
                "ack fixture".encodeUtf8(),
            )
            pair.small.start(1, 1)
            pair.large.start(1, 1)
            var injected = false
            var guard = 0
            while (pair.small.state != SyncSession.State.FAILED && guard++ < 2_000) {
                var progressed = false
                pair.small.poll()?.let { output ->
                    pair.large.onMessage(output.type, output.payload)
                    progressed = true
                }
                pair.large.poll()?.let { output ->
                    if (output.type == MessageType.MESSAGE_TYPE_SYNC_ACK) {
                        val accepted = output.payload as SyncAck
                        val malformed = if (badAckKind == "rejected") {
                            SyncAck(
                                transfer_id = accepted.transfer_id,
                                status = AckStatus.ACK_STATUS_REJECTED,
                            )
                        } else {
                            SyncAck(
                                transfer_id = ByteArray(16) { 0x66 }.toByteString(),
                                status = AckStatus.ACK_STATUS_ACCEPTED,
                            )
                        }
                        pair.small.onMessage(output.type, malformed)
                        injected = true
                    } else {
                        pair.small.onMessage(output.type, output.payload)
                    }
                    progressed = true
                }
                assertTrue("the sender should reach its matching ack", progressed)
            }
            assertTrue(injected)
            assertEquals(SyncSession.State.FAILED, pair.small.state)
            assertEquals(SyncSessionFailure.INVALID_ACK, pair.small.failureCode)
            assertEquals(1, pair.largeLedger.revisionCount())
        }
    }

    @Test
    fun failedStorageCommitNeverProducesAcceptedAck() {
        val (smallSigner, largeSigner) = orderedSigners()
        val clock = MutableClock()
        val trust = trustFor(smallSigner.identity.publicIdentity, largeSigner.identity.publicIdentity)
        val failingStore = FailingInsertStore(MemoryLedgerStore(SESSION_VAULT)).apply {
            failNextInsert = true
        }
        val smallLedger = SyncLedger(MemoryLedgerStore(SESSION_VAULT), trust)
        val largeLedger = SyncLedger(failingStore, trust)
        val root = smallLedger.appendLocal(
            smallSigner.identity,
            id(10),
            emptyList(),
            Operation.WRITE,
            "synthetic storage failure".encodeUtf8(),
        )
        val pair = makePair(
            smallSigner,
            largeSigner,
            clock,
            smallLedgerOverride = smallLedger,
            largeLedgerOverride = largeLedger,
            smallTrustOverride = trust,
            largeTrustOverride = trust,
        )
        pair.small.start(1, 1)
        pair.large.start(1, 1)
        val trace = ArrayList<Frame>()
        var guard = 0
        while (pair.large.state != SyncSession.State.FAILED && guard++ < 2_000) {
            var progress = false
            pair.small.poll()?.let { output ->
                trace += Frame(pair.small, output.type, output.payload)
                pair.large.onMessage(output.type, output.payload)
                progress = true
            }
            pair.large.poll()?.let { output ->
                trace += Frame(pair.large, output.type, output.payload)
                pair.small.onMessage(output.type, output.payload)
                progress = true
            }
            if (!progress) break
        }
        assertEquals(SyncSession.State.FAILED, pair.large.state)
        assertEquals(SyncSessionFailure.STORAGE, pair.large.failureCode)
        assertEquals(0, pair.largeLedger.revisionCount())
        assertTrue(trace.none { it.sender === pair.large && it.type == MessageType.MESSAGE_TYPE_SYNC_ACK })
        assertEquals(1, smallLedger.revisionCount())
        assertEquals(root.revisionId, smallLedger.manifest().single().revisionId)
    }
}

private data class MutableClock(var now: Long = 1L)

private data class Frame(
    val sender: SyncSession,
    val type: MessageType,
    val payload: Message<*, *>,
)

private data class SessionPair(
    val small: SyncSession,
    val large: SyncSession,
    val smallLedger: SyncLedger,
    val largeLedger: SyncLedger,
    val clock: MutableClock,
)

private fun makePair(
    smallSigner: SyntheticSigner,
    largeSigner: SyntheticSigner,
    clock: MutableClock,
    smallVault: ByteString = SESSION_VAULT,
    largeVault: ByteString = SESSION_VAULT,
    largeExpectedFingerprint: ByteString = SESSION_FINGERPRINT,
    smallLedgerOverride: SyncLedger? = null,
    largeLedgerOverride: SyncLedger? = null,
    smallTrustOverride: TrustSource? = null,
    largeTrustOverride: TrustSource? = null,
): SessionPair {
    val smallTrust = smallTrustOverride ?: trustFor(
        smallSigner.identity.publicIdentity,
        largeSigner.identity.publicIdentity,
    )
    val largeTrust = largeTrustOverride ?: trustFor(
        smallSigner.identity.publicIdentity,
        largeSigner.identity.publicIdentity,
    )
    val smallLedger = smallLedgerOverride ?: SyncLedger(MemoryLedgerStore(smallVault), smallTrust)
    val largeLedger = largeLedgerOverride ?: SyncLedger(MemoryLedgerStore(largeVault), largeTrust)
    return SessionPair(
        small = SyncSession(
            SyncSession.Binding(
                ledger = smallLedger,
                trust = smallTrust,
                localDeviceId = smallSigner.identity.publicIdentity.deviceId,
                authenticatedPeerDeviceId = largeSigner.identity.publicIdentity.deviceId,
                expectedPeerIdentity = largeSigner.identity.publicIdentity,
                expectedOpenPgpFingerprint = SESSION_FINGERPRINT,
            ),
            monotonicNanos = { clock.now },
        ),
        large = SyncSession(
            SyncSession.Binding(
                ledger = largeLedger,
                trust = largeTrust,
                localDeviceId = largeSigner.identity.publicIdentity.deviceId,
                authenticatedPeerDeviceId = smallSigner.identity.publicIdentity.deviceId,
                expectedPeerIdentity = smallSigner.identity.publicIdentity,
                expectedOpenPgpFingerprint = largeExpectedFingerprint,
            ),
            monotonicNanos = { clock.now },
        ),
        smallLedger = smallLedger,
        largeLedger = largeLedger,
        clock = clock,
    )
}

private fun runToCompletion(pair: SessionPair): List<Frame> {
    pair.small.start(1, 1)
    pair.large.start(1, 1)
    return pumpToCompletion(pair)
}

private fun pumpToCompletion(pair: SessionPair): List<Frame> =
    pumpSessionsToCompletion(pair.small, pair.large)

private fun pumpSessionsToCompletion(small: SyncSession, large: SyncSession): List<Frame> {
    val trace = ArrayList<Frame>()
    var guard = 0
    while (small.state != SyncSession.State.COMPLETE ||
        large.state != SyncSession.State.COMPLETE
    ) {
        check(guard++ < 20_000) { "Sync round did not reach completion" }
        var progress = false
        small.poll()?.let { output ->
            trace += Frame(small, output.type, output.payload)
            large.onMessage(output.type, output.payload)
            progress = true
        }
        large.poll()?.let { output ->
            trace += Frame(large, output.type, output.payload)
            small.onMessage(output.type, output.payload)
            progress = true
        }
        assertTrue(small.state == SyncSession.State.RUNNING || small.state == SyncSession.State.COMPLETE)
        assertTrue(large.state == SyncSession.State.RUNNING || large.state == SyncSession.State.COMPLETE)
        assertTrue("both peers must exchange a frame until completion", progress)
    }
    return trace
}

private fun newSession(
    localSigner: SyntheticSigner,
    peerSigner: SyntheticSigner,
    ledger: SyncLedger,
    trust: TrustSource,
    clock: MutableClock,
): SyncSession = SyncSession(
    SyncSession.Binding(
        ledger = ledger,
        trust = trust,
        localDeviceId = localSigner.identity.publicIdentity.deviceId,
        authenticatedPeerDeviceId = peerSigner.identity.publicIdentity.deviceId,
        expectedPeerIdentity = peerSigner.identity.publicIdentity,
        expectedOpenPgpFingerprint = SESSION_FINGERPRINT,
    ),
    monotonicNanos = { clock.now },
)

private fun startAndSendHello(pair: SessionPair) {
    pair.small.start(1, 1)
    pair.large.start(1, 1)
    val hello = pair.small.poll() ?: throw AssertionError("small peer must queue SyncHello")
    assertEquals(MessageType.MESSAGE_TYPE_SYNC_HELLO, hello.type)
    pair.large.onMessage(hello.type, hello.payload)
}

private fun orderedSigners(): Pair<SyntheticSigner, SyntheticSigner> {
    val signers = listOf(
        signerFromFixture(loadSyncFixture("sync_revision_v1.json")),
        signerFromFixture(loadSyncFixture("sync_revision_unsigned_parent_order_v1.json")),
    )
    val ordered = signers.sortedBy { it.identity.publicIdentity.deviceId.toByteArray().toHex() }
    return ordered[0] to ordered[1]
}

private fun trustFor(vararg identities: SyncPublicIdentity): TrustSource {
    val byId = identities.associateBy { it.deviceId }
    return TrustSource { deviceId -> byId[deviceId] }
}

private fun id(value: Int): ByteString = ByteArray(16).also { result ->
    result[12] = (value ushr 24).toByte()
    result[13] = (value ushr 16).toByte()
    result[14] = (value ushr 8).toByte()
    result[15] = value.toByte()
}.toByteString()

private class FailingInsertStore(private val delegate: LedgerStore) : LedgerStore {
    override val vaultId: ByteString get() = delegate.vaultId
    var failNextInsert: Boolean = false

    override fun <T> transaction(block: (LedgerTransaction) -> T): T =
        delegate.transaction { transaction ->
            block(
                object : LedgerTransaction {
                    override fun index(): List<RevisionMetadata> = transaction.index()

                    override fun get(revisionId: ByteString): Revision? = transaction.get(revisionId)

                    override fun insert(revision: Revision) {
                        if (failNextInsert) {
                            failNextInsert = false
                            throw SyncException(SyncError.STORAGE)
                        }
                        transaction.insert(revision)
                    }
                },
            )
        }

    override fun close() = delegate.close()
}
