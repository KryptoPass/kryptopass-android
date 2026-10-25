package org.kryptopass.sync

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.core.protocol.SessionCodec
import org.kryptopass.protocol.v1.MessageType
import org.kryptopass.protocol.v1.SyncHello
import org.kryptopass.protocol.v1.SyncManifest

class SyncSessionRustInteropTest {
    @Test
    fun kotlinAndRustEnginesCompleteOneCodecRoutedRound() {
        val host = requiredInteropHost()
        val activeProcess = AtomicReference<Process?>()
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sync-session-rust-interop").apply { isDaemon = true }
        }
        val future = executor.submit(Callable { runRound(host, activeProcess) })
        val result = try {
            future.get(SESSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            activeProcess.get()?.destroyForcibly()
            future.cancel(true)
            throw AssertionError("cross-engine Sync round exceeded its deadline")
        } catch (failure: ExecutionException) {
            throw AssertionError("cross-engine Sync round failed", failure.cause ?: failure)
        } finally {
            activeProcess.get()?.destroyForcibly()
            executor.shutdownNow()
            assertTrue(
                "cross-engine Sync worker did not stop",
                executor.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS),
            )
        }

        assertEquals(0, result.hostExitCode)
        assertTrue(result.hostComplete)
        assertEquals(SyncSession.State.COMPLETE, result.progress.state)
        assertEquals(3, result.ledgerRevisionCount)
        assertEquals(1, result.progress.localRevisionCount)
        assertEquals(2, result.progress.remoteRevisionCount)
        assertEquals(2, result.progress.receivedRevisionCount)
        assertEquals(1, result.progress.sentRevisionCount)
        assertEquals(1, result.progress.receivedBatchCount)
        assertEquals(1, result.progress.sentBatchCount)
        assertEquals(1, result.progress.acknowledgedRevisionCount)
        assertEquals(1, result.localHeadCount)
        assertEquals(WRITE_OPERATION, result.localHeadOperation)
        assertEquals(DELETE_OPERATION, result.remoteHeadOperation)
        assertEquals(RUST_DELETE_ID, result.remoteHeadId)
        assertEquals(listOf(RUST_ROOT_ID), result.remoteHeadParents)
        assertTrue(result.exchangeFrameCount in 1..MAX_SESSION_FRAMES)
    }

    @Test
    fun continuousRustSessionFreezesEmptySnapshotBeforeQueuedHelloAndSyncsLaterEdits() {
        val host = requiredInteropHost()
        val activeProcess = AtomicReference<Process?>()
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sync-session-continuous-rust-interop").apply { isDaemon = true }
        }
        val future = executor.submit(Callable { runContinuousSequence(host, activeProcess) })
        val result = try {
            future.get(SESSION_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: TimeoutException) {
            activeProcess.get()?.destroyForcibly()
            future.cancel(true)
            throw AssertionError("continuous cross-engine Sync sequence exceeded its deadline")
        } catch (failure: ExecutionException) {
            throw AssertionError("continuous cross-engine Sync sequence failed", failure.cause ?: failure)
        } finally {
            activeProcess.get()?.destroyForcibly()
            executor.shutdownNow()
            assertTrue(
                "continuous cross-engine Sync worker did not stop",
                executor.awaitTermination(SHUTDOWN_SECONDS, TimeUnit.SECONDS),
            )
        }

        assertEquals(EXPECTED_CONTINUOUS_ROUNDS, result.rounds.size)
        assertEquals(listOf(0L), result.rounds[0].rustHelloKnownRevisionCounts)
        assertEquals(listOf(0), result.rounds[0].rustManifestPages.map { it.headCount })
        assertEquals(0, result.rounds[0].progress.localRevisionCount)
        assertEquals(0, result.rounds[0].progress.remoteRevisionCount)
        assertEquals(0, result.rounds[0].progress.receivedRevisionCount)
        assertEquals(0, result.rounds[0].ledgerRevisionCount)

        assertEquals(listOf(1L), result.rounds[1].rustHelloKnownRevisionCounts)
        assertEquals(listOf(1), result.rounds[1].rustManifestPages.map { it.headCount })
        assertEquals(1, result.rounds[1].progress.receivedRevisionCount)
        assertEquals(1, result.rounds[1].ledgerRevisionCount)

        assertEquals(1, result.rounds[2].progress.sentRevisionCount)
        assertEquals(2, result.rounds[2].ledgerRevisionCount)
        assertEquals(1, result.rounds[3].progress.receivedRevisionCount)
        assertEquals(3, result.rounds[3].ledgerRevisionCount)

        assertManifestPages(result.rounds[4].kotlinManifestPages, listOf(256, 47))
        assertManifestPages(result.rounds[4].rustManifestPages, listOf(3))
        assertEquals(PAGED_HEAD_COUNT, result.rounds[4].progress.sentRevisionCount)
        assertEquals(303, result.rounds[4].ledgerRevisionCount)

        assertManifestPages(result.rounds[5].kotlinManifestPages, listOf(256, 47))
        assertManifestPages(result.rounds[5].rustManifestPages, listOf(256, 256, 91))
        assertEquals(300, result.rounds[5].progress.receivedRevisionCount)
        assertEquals(EXPECTED_FINAL_REVISION_COUNT, result.rounds[5].ledgerRevisionCount)
        assertEquals(EXPECTED_FINAL_REVISION_COUNT, result.finalKotlinRevisionCount)
        assertEquals(0, result.hostExitCode)
        assertTrue(result.totalFrameCount in 1..MAX_SESSION_FRAMES)
    }

    private fun runContinuousSequence(host: File, activeProcess: AtomicReference<Process?>): ContinuousSequenceResult {
        val kotlinSigner = signerFromFixture(loadSyncFixture(KOTLIN_IDENTITY_FIXTURE))
        val rustSigner = signerFromFixture(loadSyncFixture(RUST_IDENTITY_FIXTURE))
        val kotlinIdentity = kotlinSigner.identity
        val rustPublicIdentity = rustSigner.identity.publicIdentity
        val trustById = listOf(kotlinIdentity.publicIdentity, rustPublicIdentity)
            .associateBy { it.deviceId }
        val trust = TrustSource { deviceId -> trustById[deviceId] }
        val ledger = SyncLedger(MemoryLedgerStore(VAULT_ID), trust)
        val logicalNow = AtomicLong(1L)
        val engine = SyncSession(
            SyncSession.Binding(
                ledger = ledger,
                trust = trust,
                localDeviceId = kotlinIdentity.publicIdentity.deviceId,
                authenticatedPeerDeviceId = rustPublicIdentity.deviceId,
                expectedPeerIdentity = rustPublicIdentity,
                expectedOpenPgpFingerprint = FINGERPRINT,
            ),
            monotonicNanos = { logicalNow.get() },
        )
        assertTrue("Kotlin enables negotiated continuous rounds", engine.enableContinuousRounds())
        assertEquals(SyncSession.State.RUNNING, engine.start(SYNC_VERSION, SYNC_VERSION))
        val codec = SessionCodec(SESSION_ID)
        val process = try {
            ProcessBuilder(host.absolutePath, "session-continuous-empty-synthetic")
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Exception) {
            throw AssertionError("Rust continuous Sync interop host could not be started")
        }
        activeProcess.set(process)

        try {
            val input = DataInputStream(BufferedInputStream(process.inputStream))
            val output = DataOutputStream(BufferedOutputStream(process.outputStream))

            // This command appends on Rust's second SQLite handle after its constructor
            // queued SyncHello(known_revision_count=0), but before that Hello is sent.
            writeHostCommand(output, APPEND_BEFORE_INITIAL_HELLO_COMMAND)
            val firstRound = exchangeContinuousRound(
                engine,
                codec,
                input,
                output,
                readHostTurn(input),
                logicalNow,
            )
            assertEquals("Rust's constructor Hello predates the injected write", listOf(0L), firstRound.rustHelloKnownRevisionCounts)

            writeHostCommand(output, REQUEST_NEXT_ROUND_COMMAND)
            val secondRound = exchangeContinuousRound(engine, codec, input, output, readHostTurn(input), logicalNow)

            appendKotlinHeads(ledger, kotlinIdentity, group = 1, count = 1)
            startKotlinRound(engine, logicalNow)
            val thirdRound = exchangeContinuousRound(engine, codec, input, output, null, logicalNow)

            writeHostCommand(output, APPEND_ONE_COMMAND)
            val fourthRound = exchangeContinuousRound(engine, codec, input, output, readHostTurn(input), logicalNow)

            appendKotlinHeads(ledger, kotlinIdentity, group = 2, count = PAGED_HEAD_COUNT)
            startKotlinRound(engine, logicalNow)
            val fifthRound = exchangeContinuousRound(engine, codec, input, output, null, logicalNow)

            writeHostCommand(output, APPEND_PAGED_HEADS_COMMAND)
            val sixthRound = exchangeContinuousRound(engine, codec, input, output, readHostTurn(input), logicalNow)

            val rounds = listOf(firstRound, secondRound, thirdRound, fourthRound, fifthRound, sixthRound)
            rounds.forEachIndexed { index, round ->
                assertEquals("Kotlin completes round $index", SyncSession.State.COMPLETE, round.progress.state)
            }
            assertEquals(EXPECTED_FINAL_REVISION_COUNT, ledger.revisionCount())

            writeHostCommand(output, HOST_SHUTDOWN_COMMAND)
            output.close()
            input.close()
            if (!process.waitFor(PROCESS_EXIT_SECONDS, TimeUnit.SECONDS)) {
                throw AssertionError("Rust continuous Sync host did not stop after completion")
            }
            return ContinuousSequenceResult(
                hostExitCode = process.exitValue(),
                rounds = rounds,
                finalKotlinRevisionCount = ledger.revisionCount(),
                totalFrameCount = rounds.sumOf { it.frameCount },
            )
        } finally {
            engine.close()
            try {
                process.outputStream.close()
            } catch (_: Exception) {
                // The fixed test failure path intentionally does not expose stream contents.
            }
            try {
                process.inputStream.close()
            } catch (_: Exception) {
                // The fixed test failure path intentionally does not expose stream contents.
            }
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(PROCESS_EXIT_SECONDS, TimeUnit.SECONDS)
            }
            activeProcess.compareAndSet(process, null)
        }
    }

    private fun exchangeContinuousRound(
        engine: SyncSession,
        codec: SessionCodec,
        input: DataInputStream,
        output: DataOutputStream,
        firstHostTurn: HostTurn?,
        logicalNow: AtomicLong,
    ): ContinuousRoundResult {
        var incomingTurn = firstHostTurn
        var roundFrameCount = 0
        var iterations = 0
        val rustHelloKnownCounts = mutableListOf<Long>()
        val rustManifestPages = mutableListOf<ManifestPage>()
        val kotlinManifestPages = mutableListOf<ManifestPage>()

        while (iterations++ < MAX_SESSION_FRAMES) {
            if (incomingTurn != null) {
                roundFrameCount += incomingTurn.frames.size
                if (roundFrameCount > MAX_SESSION_FRAMES) {
                    throw AssertionError("continuous cross-engine Sync exceeded its frame bound")
                }
                incomingTurn.frames.forEach { frame ->
                    try {
                        val decoded = codec.decode(frame)
                        if (decoded.channel != SessionCodec.channelForType(decoded.messageType) ||
                            !isSyncType(decoded.messageType)
                        ) {
                            throw AssertionError("Rust emitted an invalid continuous Sync frame")
                        }
                        when (decoded.messageType) {
                            MessageType.MESSAGE_TYPE_SYNC_HELLO -> {
                                rustHelloKnownCounts += (decoded.payload as SyncHello).known_revision_count
                            }
                            MessageType.MESSAGE_TYPE_SYNC_MANIFEST -> {
                                rustManifestPages += manifestPage(decoded.payload)
                            }
                            else -> Unit
                        }
                        val state = engine.onMessage(decoded.messageType, decoded.payload)
                        if (state == SyncSession.State.FAILED) {
                            throw AssertionError(
                                "Kotlin rejected ${decoded.messageType} with ${engine.failureCode}; " +
                                    "progress=${engine.progress()}",
                            )
                        }
                    } finally {
                        frame.fill(0)
                    }
                }
                if (incomingTurn.complete || engine.state == SyncSession.State.COMPLETE) {
                    if (incomingTurn.complete && engine.state == SyncSession.State.COMPLETE) {
                        return ContinuousRoundResult(
                            progress = engine.progress(),
                            rustHelloKnownRevisionCounts = rustHelloKnownCounts,
                            rustManifestPages = rustManifestPages,
                            kotlinManifestPages = kotlinManifestPages,
                            ledgerRevisionCount = engine.progress().localRevisionCount +
                                engine.progress().receivedRevisionCount,
                            frameCount = roundFrameCount,
                        )
                    }
                    if (engine.state == SyncSession.State.COMPLETE) {
                        throw AssertionError("Kotlin completed while Rust still waits for the round")
                    }
                }
            }

            val outbound = engine.poll()
                ?: throw AssertionError("Rust and Kotlin are both waiting during continuous Sync: ${engine.progress()}")
            if (!isSyncType(outbound.type)) {
                throw AssertionError("Kotlin emitted a non-Sync continuous frame")
            }
            if (outbound.type == MessageType.MESSAGE_TYPE_SYNC_MANIFEST) {
                kotlinManifestPages += manifestPage(outbound.payload)
            }
            val frame = codec.encode(outbound.type, outbound.payload)
            try {
                if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
                    throw AssertionError("Kotlin emitted a continuous frame outside the protocol bound")
                }
                output.writeInt(frame.size)
                output.write(frame)
                output.flush()
            } finally {
                frame.fill(0)
            }
            roundFrameCount++
            incomingTurn = readHostTurn(input)
        }
        throw AssertionError("continuous cross-engine Sync round exceeded its iteration bound at ${logicalNow.get()}")
    }

    private fun startKotlinRound(engine: SyncSession, logicalNow: AtomicLong) {
        assertTrue("Kotlin queues a local continuous round", engine.requestRound())
        logicalNow.addAndGet(2_000_000_000L)
        assertEquals(SyncSession.State.RUNNING, engine.tick())
    }

    private fun appendKotlinHeads(ledger: SyncLedger, identity: SyncIdentity, group: Int, count: Int) {
        repeat(count) { index ->
            val recordId = ByteArray(16)
            recordId[0] = 0x61
            recordId[1] = group.toByte()
            recordId[12] = (index ushr 24).toByte()
            recordId[13] = (index ushr 16).toByte()
            recordId[14] = (index ushr 8).toByte()
            recordId[15] = index.toByte()
            val ciphertext = ByteArray(32) { ((group * 17 + index + it) and 0xff).toByte() }
            ledger.appendLocal(
                identity,
                recordId.toByteString(),
                emptyList(),
                Operation.WRITE,
                ciphertext.toByteString(),
            )
            ciphertext.fill(0)
            recordId.fill(0)
        }
    }

    private fun writeHostCommand(output: DataOutputStream, command: Int) {
        output.writeInt(command)
        output.flush()
    }

    private fun manifestPage(payload: com.squareup.wire.Message<*, *>): ManifestPage {
        val manifest = payload as? SyncManifest
            ?: throw AssertionError("continuous Sync manifest payload has the wrong type")
        return ManifestPage(manifest.page_index, manifest.last_page, manifest.heads.size)
    }

    private fun assertManifestPages(actual: List<ManifestPage>, expectedHeadCounts: List<Int>) {
        assertEquals(expectedHeadCounts, actual.map { it.headCount })
        assertEquals(expectedHeadCounts.indices.toList(), actual.map { it.pageIndex })
        assertEquals(expectedHeadCounts.indices.map { it == expectedHeadCounts.lastIndex }, actual.map { it.lastPage })
    }

    private fun runRound(host: File, activeProcess: AtomicReference<Process?>): RoundResult {
        val kotlinSigner = signerFromFixture(loadSyncFixture(KOTLIN_IDENTITY_FIXTURE))
        val rustSigner = signerFromFixture(loadSyncFixture(RUST_IDENTITY_FIXTURE))
        val kotlinIdentity = kotlinSigner.identity
        val rustPublicIdentity = rustSigner.identity.publicIdentity
        val trustById = listOf(kotlinIdentity.publicIdentity, rustPublicIdentity)
            .associateBy { it.deviceId }
        val trust = TrustSource { deviceId -> trustById[deviceId] }
        val ledger = SyncLedger(MemoryLedgerStore(VAULT_ID), trust)

        val syntheticCiphertext = ByteArray(128 * 1024) { index ->
            ((index * 29 + 7) and 0xff).toByte()
        }
        try {
            ledger.appendLocal(
                kotlinIdentity,
                KOTLIN_RECORD_ID,
                emptyList(),
                Operation.WRITE,
                syntheticCiphertext.toByteString(),
            )
        } finally {
            syntheticCiphertext.fill(0)
        }

        val engine = SyncSession(
            SyncSession.Binding(
                ledger = ledger,
                trust = trust,
                localDeviceId = kotlinIdentity.publicIdentity.deviceId,
                authenticatedPeerDeviceId = rustPublicIdentity.deviceId,
                expectedPeerIdentity = rustPublicIdentity,
                expectedOpenPgpFingerprint = FINGERPRINT,
            ),
        )
        assertEquals(SyncSession.State.RUNNING, engine.start(SYNC_VERSION, SYNC_VERSION))
        val codec = SessionCodec(SESSION_ID)
        val process = try {
            ProcessBuilder(host.absolutePath, "session-synthetic")
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Exception) {
            throw AssertionError("Rust Sync interop host could not be started")
        }
        activeProcess.set(process)

        try {
            val input = DataInputStream(BufferedInputStream(process.inputStream))
            val output = DataOutputStream(BufferedOutputStream(process.outputStream))
            var incomingTurn = readHostTurn(input)
            var frameCount = 0
            var rounds = 0
            var hostComplete = false

            while (rounds < MAX_SESSION_FRAMES) {
                frameCount += incomingTurn.frames.size
                if (frameCount > MAX_SESSION_FRAMES) {
                    throw AssertionError("cross-engine Sync exchange exceeded its frame bound")
                }
                incomingTurn.frames.forEach { frame ->
                    try {
                        val decoded = codec.decode(frame)
                        if (decoded.channel != SessionCodec.channelForType(decoded.messageType) ||
                            !isSyncType(decoded.messageType)
                        ) {
                            throw AssertionError("Rust emitted an invalid Sync frame")
                        }
                        val state = engine.onMessage(decoded.messageType, decoded.payload)
                        if (state == SyncSession.State.FAILED) {
                            throw AssertionError("Kotlin Sync engine rejected a Rust frame")
                        }
                    } finally {
                        frame.fill(0)
                    }
                }
                hostComplete = incomingTurn.complete
                if (hostComplete && engine.state != SyncSession.State.COMPLETE) {
                    throw AssertionError("Rust completed before Kotlin reached the matching terminal state")
                }
                if (hostComplete && engine.state == SyncSession.State.COMPLETE) break

                val outbound = engine.poll()
                    ?: throw AssertionError("both Sync engines stopped before the round completed")
                if (!isSyncType(outbound.type)) {
                    throw AssertionError("Kotlin emitted a non-Sync frame")
                }
                val frame = codec.encode(outbound.type, outbound.payload)
                try {
                    if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
                        throw AssertionError("Kotlin emitted a frame outside the protocol bound")
                    }
                    output.writeInt(frame.size)
                    output.write(frame)
                    output.flush()
                } finally {
                    frame.fill(0)
                }
                frameCount++
                if (frameCount > MAX_SESSION_FRAMES) {
                    throw AssertionError("cross-engine Sync exchange exceeded its frame bound")
                }
                incomingTurn = readHostTurn(input)
                rounds++
            }

            if (engine.state != SyncSession.State.COMPLETE || !hostComplete) {
                throw AssertionError("cross-engine Sync round did not converge")
            }
            output.writeInt(0)
            output.flush()
            output.close()
            if (!process.waitFor(PROCESS_EXIT_SECONDS, TimeUnit.SECONDS)) {
                throw AssertionError("Rust Sync interop host did not exit after completion")
            }
            val progress = engine.progress()
            val rustHead = ledger.heads(RUST_RECORD_ID).singleOrNull()
                ?: throw AssertionError("Rust revision history has no final head")
            val rustTombstone = ledger.get(rustHead.revisionId)
                ?: throw AssertionError("Rust tombstone is absent from the Kotlin ledger")
            val localHead = ledger.heads(KOTLIN_RECORD_ID).singleOrNull()
                ?: throw AssertionError("Kotlin revision history has no final head")
            val localRevision = ledger.get(localHead.revisionId)
                ?: throw AssertionError("Kotlin revision is absent from its ledger")
            val result = RoundResult(
                hostExitCode = process.exitValue(),
                hostComplete = hostComplete,
                progress = progress,
                ledgerRevisionCount = ledger.revisionCount(),
                exchangeFrameCount = frameCount,
                localHeadCount = ledger.heads(KOTLIN_RECORD_ID).size,
                localHeadOperation = localRevision.operation,
                remoteHeadOperation = rustTombstone.operation,
                remoteHeadId = rustTombstone.revisionId,
                remoteHeadParents = rustTombstone.parentRevisionIds,
            )
            engine.close()
            return result
        } finally {
            try {
                process.outputStream.close()
            } catch (_: Exception) {
                // The fixed test failure path below intentionally does not expose stream contents.
            }
            try {
                process.inputStream.close()
            } catch (_: Exception) {
                // The fixed test failure path below intentionally does not expose stream contents.
            }
            if (process.isAlive) {
                process.destroyForcibly()
                process.waitFor(PROCESS_EXIT_SECONDS, TimeUnit.SECONDS)
            }
            activeProcess.compareAndSet(process, null)
        }
    }

    private fun readHostTurn(input: DataInputStream): HostTurn {
        val frames = ArrayList<ByteArray>()
        var turnBytes = 0
        while (true) {
            val length = try {
                input.readInt()
            } catch (_: EOFException) {
                throw AssertionError("Rust Sync interop host closed the frame stream")
            }
            if (length == 0) {
                val completeByte = input.read()
                if (completeByte !in 0..1) {
                    throw AssertionError("Rust Sync interop host returned an invalid turn marker")
                }
                return HostTurn(frames, completeByte == 1)
            }
            if (length !in 1..ProtocolLimits.MAX_FRAME_SIZE) {
                throw AssertionError("Rust Sync interop host exceeded the frame size bound")
            }
            turnBytes += Int.SIZE_BYTES + length
            if (turnBytes > MAX_TURN_BYTES || frames.size >= MAX_TURN_FRAMES) {
                throw AssertionError("Rust Sync interop host exceeded the turn bound")
            }
            val frame = ByteArray(length)
            try {
                input.readFully(frame)
            } catch (_: EOFException) {
                frame.fill(0)
                throw AssertionError("Rust Sync interop host ended a frame early")
            }
            frames += frame
        }
    }

    private fun requiredInteropHost(): File {
        val path = System.getenv(INTEROP_HOST_ENV)
        if (path.isNullOrBlank()) {
            throw AssertionError("$INTEROP_HOST_ENV is required for the Rust session interoperability test")
        }
        val host = File(path)
        assertTrue("Rust session interoperability host must be executable", host.isFile && host.canExecute())
        return host
    }

    private fun isSyncType(type: MessageType): Boolean = when (type) {
        MessageType.MESSAGE_TYPE_SYNC_HELLO,
        MessageType.MESSAGE_TYPE_SYNC_MANIFEST,
        MessageType.MESSAGE_TYPE_SYNC_REQUEST,
        MessageType.MESSAGE_TYPE_SYNC_CHUNK,
        MessageType.MESSAGE_TYPE_SYNC_COMMIT,
        MessageType.MESSAGE_TYPE_SYNC_ACK,
        -> true
        else -> false
    }

    private data class HostTurn(val frames: List<ByteArray>, val complete: Boolean)

    private data class ManifestPage(val pageIndex: Int, val lastPage: Boolean, val headCount: Int)

    private data class ContinuousRoundResult(
        val progress: SyncSession.Progress,
        val rustHelloKnownRevisionCounts: List<Long>,
        val rustManifestPages: List<ManifestPage>,
        val kotlinManifestPages: List<ManifestPage>,
        val ledgerRevisionCount: Int,
        val frameCount: Int,
    )

    private data class ContinuousSequenceResult(
        val hostExitCode: Int,
        val rounds: List<ContinuousRoundResult>,
        val finalKotlinRevisionCount: Int,
        val totalFrameCount: Int,
    )

    private data class RoundResult(
        val hostExitCode: Int,
        val hostComplete: Boolean,
        val progress: SyncSession.Progress,
        val ledgerRevisionCount: Int,
        val exchangeFrameCount: Int,
        val localHeadCount: Int,
        val localHeadOperation: Operation,
        val remoteHeadOperation: Operation,
        val remoteHeadId: ByteString,
        val remoteHeadParents: List<ByteString>,
    )

    private companion object {
        const val INTEROP_HOST_ENV = "KP_RUST_SYNC_INTEROP_HOST"
        const val RUST_IDENTITY_FIXTURE = "sync_revision_v1.json"
        const val KOTLIN_IDENTITY_FIXTURE = "sync_revision_unsigned_parent_order_v1.json"
        const val SYNC_VERSION = 1
        const val SESSION_TIMEOUT_SECONDS = 90L
        const val PROCESS_EXIT_SECONDS = 5L
        const val SHUTDOWN_SECONDS = 5L
        const val MAX_SESSION_FRAMES = 4096
        const val MAX_TURN_FRAMES = 260
        const val MAX_TURN_BYTES = 8 * 1024 * 1024
        const val APPEND_BEFORE_INITIAL_HELLO_COMMAND = -1
        const val REQUEST_NEXT_ROUND_COMMAND = -2
        const val APPEND_ONE_COMMAND = -3
        const val APPEND_PAGED_HEADS_COMMAND = -4
        const val HOST_SHUTDOWN_COMMAND = 0
        const val PAGED_HEAD_COUNT = 300
        const val EXPECTED_CONTINUOUS_ROUNDS = 6
        const val EXPECTED_FINAL_REVISION_COUNT = PAGED_HEAD_COUNT * 2 + 3
        val VAULT_ID = ByteArray(16) { 0x39 }.toByteString()
        val KOTLIN_RECORD_ID = ByteArray(16) { 0x55 }.toByteString()
        val RUST_RECORD_ID = ByteArray(16) { 0x61 }.toByteString()
        val RUST_ROOT_ID = ByteArray(16) { 0x33 }.toByteString()
        val RUST_DELETE_ID = ByteArray(16) { 0x44 }.toByteString()
        val SESSION_ID = ByteArray(16) { 0x52 }
        val FINGERPRINT = ByteArray(20) { 0x42 }.toByteString()
        val WRITE_OPERATION = Operation.WRITE
        val DELETE_OPERATION = Operation.DELETE
    }
}
