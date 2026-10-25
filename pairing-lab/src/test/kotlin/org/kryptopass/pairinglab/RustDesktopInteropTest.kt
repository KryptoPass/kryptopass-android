package org.kryptopass.pairinglab

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.PairingMode
import org.kryptopass.core.protocol.SasEmoji

private fun ByteArray.toHex(): String = buildString(size * 2) {
    val digits = "0123456789abcdef"
    for (byte in this@toHex) append(digits[(byte.toInt() ushr 4) and 0x0f]).append(digits[byte.toInt() and 0x0f])
}

/** Opt-in end-to-end contract test for the Kotlin JVM client and Rust desktop pairing host. */
class RustDesktopInteropTest {
    @Test(timeout = 90_000)
    fun kotlinPairsAndReconnectsWithRustDesktopHost() {
        val executableValue = System.getenv(RUST_HOST_ENV)
        assertTrue(
            "$RUST_HOST_ENV must point to the built pairing-interop-host executable",
            !executableValue.isNullOrBlank(),
        )
        val executable = Path.of(checkNotNull(executableValue))
        assertTrue("Rust interop host is missing or not executable", Files.isRegularFile(executable) && Files.isExecutable(executable))

        val profileDirectory = Files.createTempDirectory("kp-rust-pairing-interop-")
        var host: RustInteropHost? = null
        var identity: LabIdentity? = null
        var executor: java.util.concurrent.ExecutorService? = null
        var invitation: PairingInvitation? = null
        var pairingTransport: LoopbackFrameTransport? = null
        var reconnectTransport: LoopbackFrameTransport? = null
        var pairingSession: EstablishedSession? = null
        var reconnectSession: EstablishedSession? = null
        var strangerIdentity: LabIdentity? = null
        var pairingSessionId: ByteArray? = null
        var reconnectSessionId: ByteArray? = null
        val localApprovalDecision = java.util.concurrent.CompletableFuture<LocalDecision>()
        val localApprovalSas = LinkedBlockingQueue<List<SasEmoji>>()
        val cancellation = PairingLabCancellation()

        try {
            setPrivateDirectoryPermissions(profileDirectory)
            val activeHost = RustInteropHost.start(executable, profileDirectory)
            host = activeHost
            val activeIdentity = LabIdentity.generate()
            identity = activeIdentity
            val trust = InteropTrustRepository(activeIdentity)
            val activeExecutor = Executors.newSingleThreadExecutor { task ->
                Thread(task, "rust-desktop-pairing-client").apply { isDaemon = true }
            }
            executor = activeExecutor

            val pairingBootstrapEvent = activeHost.awaitEvent("bootstrap")
            val pairingBootstrap = parseBootstrap(pairingBootstrapEvent.string("code"))
            pairingSessionId = pairingBootstrap.sessionId
            assertEquals("kpdev1", pairingBootstrap.kind)

            val qrBytes = try {
                java.util.Base64.getUrlDecoder().decode(pairingBootstrap.data)
            } catch (_: IllegalArgumentException) {
                fail("Rust host returned an invalid pairing bootstrap")
                return
            }
            invitation = try {
                PairingInvitation.fromQrBytes(qrBytes)
            } finally {
                qrBytes.fill(0)
            }

            pairingTransport = LoopbackFrameTransport(pairingBootstrap.port)
            val pairStates = CopyOnWriteArrayList<PairingLabState>()
            val client = PairingLabClient(activeIdentity)
            val pairingFuture = activeExecutor.submit<EstablishedSession> {
                client.pair(
                    invitation = checkNotNull(invitation),
                    sessionId = pairingBootstrap.sessionId,
                    transport = checkNotNull(pairingTransport),
                    trust = trust,
                    approval = LocalApproval { sas ->
                        localApprovalSas.offer(sas.toList())
                        localApprovalDecision
                    },
                    cancellation = cancellation,
                    timeoutMillis = PAIRING_TIMEOUT_MILLIS,
                    listener = PairingLabListener { state -> pairStates += state },
                )
            }

            val rustSasEvent = activeHost.awaitEvent("sas", pairingFuture)
            val kotlinSas = awaitLocalApprovalSas(localApprovalSas, pairingFuture)
            assertNotNull("Kotlin did not request local SAS approval", kotlinSas)
            val sameSas = sasMatchesRust(checkNotNull(kotlinSas), rustSasEvent)
            if (!sameSas) {
                activeHost.sendCommand("reject")
                localApprovalDecision.complete(LocalDecision.REJECT)
                assertTrue("Rust and Kotlin derived different SAS displays", sameSas)
            }

            // Approval is independent on both endpoints. The values themselves stay in-process.
            activeHost.sendCommand("approve")
            localApprovalDecision.complete(LocalDecision.ACCEPT)
            pairingSession = pairingFuture.get(PAIRING_TIMEOUT_MILLIS + EVENT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)

            assertEquals(PairingMode.PAIRING, pairingSession?.mode)
            assertTrue("Kotlin returned a different SAS after approval", pairingSession?.sas == kotlinSas)
            assertTrue("Kotlin did not reach its trusted state", pairStates.contains(PairingLabState.TRUSTED))
            val pairingTrusted = activeHost.awaitEvent("trusted")
            assertEquals("pairing", pairingTrusted.string("mode"))
            val kotlinDeviceId = pairingTrusted.string("device_id")
            val rustDeviceId = pairingTrusted.string("local_device_id")
            assertEquals("Rust host trust state should name the Kotlin identity", identityDeviceId(activeIdentity), kotlinDeviceId)
            assertTrue("Rust host did not report its stable local identity", isDeviceId(rustDeviceId))
            assertTrue("Rust host did not observe the Kotlin identity", isDeviceId(kotlinDeviceId))
            assertTrue(
                "Kotlin did not pin the Rust identity after the readiness exchange",
                trust.hasTrustedDevice(rustDeviceId),
            )
            assertEquals("Pairing should commit trust once", 1, trust.commitCount)

            // A different, valid identity has no trust record and must be rejected before touching transport.
            val untrustedIdentity = LabIdentity.generate()
            strangerIdentity = untrustedIdentity
            val rejectTransport = SendCountingTransport()
            val rejectionSessionId = ByteArray(16) { (it + 1).toByte() }
            try {
                val error = try {
                    client.reconnect(
                        expectedPeer = untrustedIdentity.publicIdentity(),
                        sessionId = rejectionSessionId,
                        transport = rejectTransport,
                        trust = trust,
                        cancellation = PairingLabCancellation(),
                        timeoutMillis = 2_000,
                    )
                    null
                } catch (caught: PairingLabException) {
                    caught
                }
                assertNotNull("An unpinned peer was accepted for reconnect", error)
                assertEquals(PairingLabErrorCode.IDENTITY_MISMATCH, error?.code)
                assertEquals("Rejected reconnect sent data before pin validation", 0, rejectTransport.sendCount)
            } finally {
                rejectionSessionId.fill(0)
                rejectTransport.close()
            }

            activeHost.sendCommand("reconnect")
            val reconnectBootstrapEvent = activeHost.awaitEvent("bootstrap")
            val reconnectBootstrap = parseBootstrap(reconnectBootstrapEvent.string("code"))
            reconnectSessionId = reconnectBootstrap.sessionId
            assertEquals("kpdevr1", reconnectBootstrap.kind)
            assertEquals("Reconnect bootstrap named a different Rust identity", rustDeviceId, reconnectBootstrap.data)
            val pinnedRustIdentity = trust.trustedPeer(rustDeviceId)
            assertNotNull("Pairing did not retain the exact Rust identity", pinnedRustIdentity)
            assertEquals("Rust identity changed across reconnect", rustDeviceId, deviceId(checkNotNull(pinnedRustIdentity)))

            reconnectTransport = LoopbackFrameTransport(reconnectBootstrap.port)
            val reconnectStates = CopyOnWriteArrayList<PairingLabState>()
            val activeReconnectSession = client.reconnect(
                expectedPeer = checkNotNull(pinnedRustIdentity),
                sessionId = reconnectBootstrap.sessionId,
                transport = reconnectTransport,
                trust = trust,
                cancellation = PairingLabCancellation(),
                timeoutMillis = PAIRING_TIMEOUT_MILLIS,
                listener = PairingLabListener { state -> reconnectStates += state },
            )
            reconnectSession = activeReconnectSession

            assertEquals(PairingMode.RECONNECT, activeReconnectSession.mode)
            assertNull("Reconnect must not display or derive a SAS", activeReconnectSession.sas)
            assertTrue("Kotlin did not report authenticated reconnect", reconnectStates.contains(PairingLabState.RECONNECTED))
            val reconnectTrusted = activeHost.awaitEvent("trusted")
            assertEquals("reconnect", reconnectTrusted.string("mode"))
            assertEquals("Rust local identity changed during reconnect", rustDeviceId, reconnectTrusted.string("local_device_id"))
            assertEquals("Kotlin identity changed during reconnect", kotlinDeviceId, reconnectTrusted.string("device_id"))
            assertEquals("Kotlin trust should not be rewritten on reconnect", 1, trust.commitCount)
            assertEquals("Kotlin should keep exactly the pinned Rust identity", 1, trust.trustedPeerCount)

            activeHost.sendCommand("quit")
        } finally {
            localApprovalDecision.complete(LocalDecision.REJECT)
            cancellation.cancel()
            try {
                pairingSession?.close()
            } catch (_: Exception) {
                // Continue cleanup even if the carrier has already closed.
            }
            try {
                reconnectSession?.close()
            } catch (_: Exception) {
                // Continue cleanup even if the carrier has already closed.
            }
            pairingTransport?.close()
            reconnectTransport?.close()
            pairingSessionId?.fill(0)
            reconnectSessionId?.fill(0)
            invitation?.close()
            strangerIdentity?.close()
            identity?.close()
            executor?.shutdownNow()
            try {
                executor?.awaitTermination(EXECUTOR_SHUTDOWN_MILLIS, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            host?.close()
            Files.walk(profileDirectory).use { paths ->
                paths.sorted(java.util.Comparator.reverseOrder()).forEach { path -> Files.deleteIfExists(path) }
            }
        }
    }

    private data class Bootstrap(
        val kind: String,
        val port: Int,
        val sessionId: ByteArray,
        val data: String,
    )

    private fun parseBootstrap(value: String): Bootstrap {
        val parts = value.split(':', limit = 4)
        assertEquals("Rust host returned a malformed bootstrap", 4, parts.size)
        val kind = parts[0]
        assertTrue("Rust host returned an unsupported bootstrap kind", kind == "kpdev1" || kind == "kpdevr1")
        val port = parts[1].toIntOrNull()
        assertTrue("Rust host returned an invalid loopback port", port != null && port in 1..65535)
        val sessionId = decodeHex(parts[2], SESSION_ID_SIZE)
        val data = parts[3]
        assertTrue("Rust host returned an empty bootstrap payload", data.isNotEmpty())
        return Bootstrap(kind, checkNotNull(port), sessionId, data)
    }

    private fun sasMatchesRust(kotlin: List<SasEmoji>, rust: JsonObject): Boolean {
        if (kotlin.size != SAS_EMOJI_COUNT) return false
        val indices = rust.intArray("indices")
        val emojis = rust.stringArray("emojis")
        val names = rust.stringArray("names")
        return kotlin.map(SasEmoji::index) == indices &&
            kotlin.map(SasEmoji::emoji) == emojis &&
            kotlin.map(SasEmoji::name) == names
    }

    private fun JsonObject.string(name: String): String {
        val value = get(name)
        assertTrue("Rust host control event is missing a string field", value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString)
        return value.asString
    }

    private fun JsonObject.intArray(name: String): List<Int> {
        val value = get(name)
        assertTrue("Rust host control event is missing an array field", value != null && value.isJsonArray)
        return value.asJsonArray.map { item ->
            assertTrue("Rust host control event contains a non-integer field", item.isJsonPrimitive && item.asJsonPrimitive.isNumber)
            item.asInt
        }
    }

    private fun JsonObject.stringArray(name: String): List<String> {
        val value = get(name)
        assertTrue("Rust host control event is missing an array field", value != null && value.isJsonArray)
        return value.asJsonArray.map { item ->
            assertTrue("Rust host control event contains a non-string field", item.isJsonPrimitive && item.asJsonPrimitive.isString)
            item.asString
        }
    }

    private fun decodeHex(value: String, expectedBytes: Int): ByteArray {
        assertTrue("Rust host returned an invalid session identifier", value.length == expectedBytes * 2 && value.all { it.digitToIntOrNull(16) != null })
        return ByteArray(expectedBytes) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun isDeviceId(value: String): Boolean =
        value.length == DEVICE_ID_SIZE * 2 && value.all { it.digitToIntOrNull(16) != null }

    private fun identityDeviceId(identity: LabIdentity): String {
        val bytes = identity.publicIdentity().deviceId()
        return try {
            bytes.toHex()
        } finally {
            bytes.fill(0)
        }
    }

    private fun deviceId(identity: LabPublicIdentity): String {
        val bytes = identity.deviceId()
        return try {
            bytes.toHex()
        } finally {
            bytes.fill(0)
        }
    }

    private fun setPrivateDirectoryPermissions(directory: Path) {
        try {
            Files.setPosixFilePermissions(
                directory,
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
            )
        } catch (_: UnsupportedOperationException) {
            // POSIX permissions are not available on every JVM test platform.
        }
    }

    private fun awaitLocalApprovalSas(
        sasQueue: LinkedBlockingQueue<List<SasEmoji>>,
        pairingFuture: Future<*>,
    ): List<SasEmoji> {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EVENT_TIMEOUT_MILLIS)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0L) fail("Timed out waiting for Kotlin local SAS approval")
            val sas = sasQueue.poll(minOf(remaining, FUTURE_POLL_INTERVAL_NANOS), TimeUnit.NANOSECONDS)
            if (sas != null) return sas
            failIfFutureCompleted(pairingFuture, "Kotlin local SAS approval")
        }
    }

    private class RustInteropHost private constructor(
        private val process: Process,
    ) : AutoCloseable {
        private val events = LinkedBlockingQueue<HostLine>()
        private val commandLock = Any()
        private val closed = AtomicBoolean(false)
        private val writer = BufferedWriter(OutputStreamWriter(process.outputStream, Charsets.UTF_8))
        private val readerThread = Thread({
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        events.put(HostLine.Line(line))
                    }
                }
            } catch (_: Exception) {
                // EOF and process shutdown are reported through the bounded event wait.
            } finally {
                events.offer(HostLine.End)
            }
        }, "rust-pairing-host-control-reader").apply { isDaemon = true }

        init {
            readerThread.start()
        }

        fun awaitEvent(expected: String, pairingFuture: Future<*>? = null): JsonObject {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EVENT_TIMEOUT_MILLIS)
            while (true) {
                failIfFutureCompleted(pairingFuture, "Rust host '$expected' event")
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) fail("Timed out waiting for Rust host control event '$expected'")
                when (val next = events.poll(minOf(remaining, FUTURE_POLL_INTERVAL_NANOS), TimeUnit.NANOSECONDS)) {
                    null -> continue
                    HostLine.End -> fail("Rust interop host closed its control output before '$expected'")
                    is HostLine.Line -> {
                        if (next.value.length > MAX_CONTROL_LINE_LENGTH) {
                            fail("Rust interop host emitted an oversized control event")
                        }
                        val event = try {
                            JsonParser.parseString(next.value).asJsonObject
                        } catch (_: Exception) {
                            fail("Rust interop host emitted invalid control JSON")
                            return JsonObject()
                        }
                        val name = try {
                            event.get("event")?.asString
                        } catch (_: Exception) {
                            null
                        }
                        if (name == "error") fail("Rust interop host rejected the pairing operation")
                        if (name != expected) fail("Expected Rust host '$expected' event but received '${name ?: "unknown"}'")
                        return event
                    }
                }
            }
        }

        fun sendCommand(command: String) {
            require(command in ALLOWED_COMMANDS) { "Unsupported test control command" }
            synchronized(commandLock) {
                if (closed.get()) fail("Rust interop host is already closed")
                try {
                    writer.write("{\"command\":\"$command\"}")
                    writer.newLine()
                    writer.flush()
                } catch (_: Exception) {
                    fail("Could not send a Rust host control command")
                }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                synchronized(commandLock) {
                    writer.write("{\"command\":\"quit\"}")
                    writer.newLine()
                    writer.flush()
                }
            } catch (_: Exception) {
                // The host may already have exited.
            }
            try {
                if (!process.waitFor(HOST_SHUTDOWN_MILLIS, TimeUnit.MILLISECONDS)) {
                    process.destroy()
                    if (!process.waitFor(HOST_SHUTDOWN_MILLIS, TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly()
                        process.waitFor(HOST_SHUTDOWN_MILLIS, TimeUnit.MILLISECONDS)
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                process.destroyForcibly()
            }
            try {
                writer.close()
            } catch (_: Exception) {
                // Process termination releases any pending writer/reader operation.
            }
            try {
                process.outputStream.close()
            } catch (_: Exception) {
                // Process termination releases any pending writer/reader operation.
            }
            try {
                process.inputStream.close()
            } catch (_: Exception) {
                // Process termination releases any pending writer/reader operation.
            }
            try {
                readerThread.join(HOST_SHUTDOWN_MILLIS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            readerThread.interrupt()
        }

        companion object {
            fun start(executable: Path, profileDirectory: Path): RustInteropHost {
                val process = try {
                    ProcessBuilder(executable.toString(), "--profile", profileDirectory.toString())
                        // The harness only emits machine-readable control events on stdout. Keep any
                        // runtime diagnostics out of test output; the host never logs bootstrap data.
                        .redirectError(ProcessBuilder.Redirect.DISCARD)
                        .start()
                } catch (_: Exception) {
                    fail("Could not start the Rust pairing interop host")
                    throw AssertionError("unreachable")
                }
                return RustInteropHost(process)
            }
        }
    }

    private sealed interface HostLine {
        data class Line(val value: String) : HostLine
        data object End : HostLine
    }

    /** Minimal implementation of the desktop loopback frame contract: lane, u32 BE length, bytes. */
    private class LoopbackFrameTransport(port: Int) : PairingLabTransport {
        private val socket = Socket()
        private val closed = AtomicBoolean(false)
        private val input: DataInputStream
        private val output: DataOutputStream
        private val sendLock = Any()
        private val writer = Executors.newSingleThreadExecutor { task ->
            Thread(task, "rust-pairing-loopback-writer").apply { isDaemon = true }
        }

        init {
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(InetAddress.getByName(LOOPBACK_ADDRESS), port), SOCKET_CONNECT_TIMEOUT_MILLIS)
                input = DataInputStream(socket.getInputStream())
                output = DataOutputStream(socket.getOutputStream())
            } catch (_: Exception) {
                close()
                throw PairingLabTransportException(PairingLabTransportError.IO)
            }
        }

        override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
            if (frame.isEmpty() || frame.size > MAX_FRAME_SIZE) {
                throw PairingLabTransportException(PairingLabTransportError.FRAME_TOO_LARGE)
            }
            if (timeoutMillis <= 0) throw PairingLabTransportException(PairingLabTransportError.TIMEOUT)
            synchronized(sendLock) {
                if (closed.get()) throw PairingLabTransportException(PairingLabTransportError.CLOSED)
                val payload = frame.copyOf()
                val write: Future<*> = try {
                    writer.submit {
                        try {
                            synchronized(output) {
                                output.writeByte(if (channel == Channel.CONTROL) 0 else 1)
                                output.writeInt(payload.size)
                                output.write(payload)
                                output.flush()
                            }
                        } finally {
                            payload.fill(0)
                        }
                    }
                } catch (_: Exception) {
                    payload.fill(0)
                    close()
                    throw PairingLabTransportException(PairingLabTransportError.CLOSED)
                }
                try {
                    write.get(timeoutMillis, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    write.cancel(true)
                    close()
                    throw PairingLabTransportException(PairingLabTransportError.TIMEOUT)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    write.cancel(true)
                    close()
                    throw PairingLabTransportException(PairingLabTransportError.CANCELLED)
                } catch (_: ExecutionException) {
                    close()
                    throw PairingLabTransportException(PairingLabTransportError.IO)
                }
            }
        }

        override fun receive(timeoutMillis: Long): LabTransportFrame? = synchronized(input) {
            if (timeoutMillis < 0) throw PairingLabTransportException(PairingLabTransportError.TIMEOUT)
            if (timeoutMillis == 0L) return null
            if (closed.get()) throw PairingLabTransportException(PairingLabTransportError.CLOSED)
            val previousTimeout = try {
                socket.soTimeout
            } catch (_: Exception) {
                close()
                throw PairingLabTransportException(PairingLabTransportError.CLOSED)
            }
            try {
                socket.soTimeout = timeoutMillis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
                val lane = try {
                    input.readUnsignedByte()
                } catch (_: SocketTimeoutException) {
                    return null
                }
                val channel = when (lane) {
                    0 -> Channel.CONTROL
                    1 -> Channel.DATA
                    else -> throw PairingLabTransportException(PairingLabTransportError.IO)
                }
                val length = input.readInt()
                if (length !in 1..MAX_FRAME_SIZE) {
                    throw PairingLabTransportException(PairingLabTransportError.FRAME_TOO_LARGE)
                }
                val bytes = ByteArray(length)
                try {
                    input.readFully(bytes)
                    LabTransportFrame(channel, bytes)
                } finally {
                    bytes.fill(0)
                }
            } catch (error: PairingLabTransportException) {
                close()
                throw error
            } catch (_: Exception) {
                close()
                throw PairingLabTransportException(PairingLabTransportError.IO)
            } finally {
                if (!closed.get()) {
                    try {
                        socket.soTimeout = previousTimeout
                    } catch (_: Exception) {
                        close()
                    }
                }
            }
        }

        override fun cancel() = close()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            writer.shutdownNow()
            try {
                socket.close()
            } catch (_: Exception) {
                // Socket teardown is best effort.
            }
        }

        override fun toString(): String = "LoopbackFrameTransport([redacted])"
    }

    private class SendCountingTransport : PairingLabTransport {
        var sendCount: Int = 0
            private set

        override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
            sendCount++
            throw PairingLabTransportException(PairingLabTransportError.IO)
        }

        override fun receive(timeoutMillis: Long): LabTransportFrame? =
            throw PairingLabTransportException(PairingLabTransportError.IO)

        override fun cancel() = Unit
        override fun close() = Unit
    }

    private class InteropTrustRepository(private val localIdentity: LabIdentity) : TrustRepository {
        private val peers = LinkedHashMap<String, LabPublicIdentity>()
        var commitCount: Int = 0
            private set
        val trustedPeerCount: Int
            @Synchronized get() = peers.size

        override fun localDeviceId(): ByteArray = localIdentity.publicIdentity().deviceId()

        @Synchronized
        override fun lookupTrustedPeer(deviceId: ByteArray): LabPublicIdentity? = peers[deviceId.toHex()]?.copy()

        @Synchronized
        override fun commitTrustedPeer(peer: LabPublicIdentity) {
            val deviceId = peer.deviceId()
            try {
                peers[deviceId.toHex()] = peer.copy()
                commitCount++
            } finally {
                deviceId.fill(0)
            }
        }

        @Synchronized
        fun trustedPeer(deviceId: String): LabPublicIdentity? = peers[deviceId]?.copy()

        @Synchronized
        fun hasTrustedDevice(deviceId: String): Boolean = deviceId in peers

        private fun LabPublicIdentity.copy(): LabPublicIdentity {
            val id = deviceId()
            val signing = signingPublicKey()
            val static = staticPublicKey()
            return try {
                LabPublicIdentity(id, signing, static)
            } finally {
                id.fill(0)
                signing.fill(0)
                static.fill(0)
            }
        }
    }

    companion object {
        private const val RUST_HOST_ENV = "KP_RUST_INTEROP_HOST"
        private const val LOOPBACK_ADDRESS = "127.0.0.1"
        private const val SESSION_ID_SIZE = 16
        private const val DEVICE_ID_SIZE = 32
        private const val SAS_EMOJI_COUNT = 7
        private const val MAX_FRAME_SIZE = 64 * 1024
        private const val MAX_CONTROL_LINE_LENGTH = 8 * 1024
        private const val SOCKET_CONNECT_TIMEOUT_MILLIS = 10_000
        private const val EXECUTOR_SHUTDOWN_MILLIS = 5_000L
        private const val EVENT_TIMEOUT_MILLIS = 20_000L
        private const val PAIRING_TIMEOUT_MILLIS = 25_000L
        private const val HOST_SHUTDOWN_MILLIS = 2_000L
        private const val FUTURE_POLL_INTERVAL_NANOS = 100_000_000L
        private val ALLOWED_COMMANDS = setOf("approve", "reject", "reconnect", "quit")
    }
}

private fun failIfFutureCompleted(future: Future<*>?, waitingFor: String) {
    if (future?.isDone != true) return
    val result = try {
        future.get()
        "completed successfully"
    } catch (_: CancellationException) {
        "was cancelled"
    } catch (error: ExecutionException) {
        when (val cause = error.cause) {
            is PairingLabException -> "failed with PairingLabException(${cause.code.name})"
            is PairingLabTransportException -> "failed with PairingLabTransportException(${cause.error.name})"
            else -> "failed with ${cause?.javaClass?.simpleName ?: "unknown failure"}"
        }
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        "was interrupted"
    }
    fail("Kotlin pairing future $result before $waitingFor")
}
