package org.kryptopass.android.pairing

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.pairinglab.PairingLabTransportError
import org.kryptopass.pairinglab.PairingLabTransportException

/**
 * Debug-only TCP transport for the emulator. Each message is one encrypted full-envelope frame:
 * one lane byte, a big-endian unsigned 32-bit length, then 1..64 KiB of opaque bytes.
 */
class DebugTcpFrameTransport(
    private val port: Int,
) : DebugConnectableTransport {
    private val socket = Socket()
    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val input = AtomicReference<DataInputStream?>()
    private val output = AtomicReference<DataOutputStream?>()
    private val sendLock = Any()
    private val receiveLock = Any()
    private val writer = Executors.newSingleThreadExecutor { command ->
        Thread(command, "pairing-debug-socket-writer").apply { isDaemon = true }
    }

    init {
        require(port in 1..65535)
    }

    /** Connects to the host-side desktop exposed by the Android emulator. */
    override fun connect() = connect(CONNECT_TIMEOUT_MS)

    fun connect(timeoutMs: Int) {
        if (timeoutMs <= 0) throw transportFailure(PairingLabTransportError.TIMEOUT)
        if (closed.get() || !connected.compareAndSet(false, true)) {
            throw transportFailure(PairingLabTransportError.CLOSED)
        }
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(EMULATOR_HOST, port), timeoutMs)
            if (closed.get()) throw transportFailure(PairingLabTransportError.CLOSED)
            socket.soTimeout = READ_TIMEOUT_MS
            input.set(DataInputStream(socket.getInputStream()))
            output.set(DataOutputStream(socket.getOutputStream()))
        } catch (error: PairingLabTransportException) {
            close()
            throw error
        } catch (_: SocketTimeoutException) {
            close()
            throw transportFailure(PairingLabTransportError.TIMEOUT)
        } catch (_: IOException) {
            close()
            throw transportFailure(PairingLabTransportError.IO)
        } catch (_: RuntimeException) {
            close()
            throw transportFailure(PairingLabTransportError.IO)
        }
    }

    /** Writes one complete encrypted envelope without logging or retaining a payload copy. */
    override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
        if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw transportFailure(PairingLabTransportError.FRAME_TOO_LARGE)
        }
        if (timeoutMillis <= 0L) throw transportFailure(PairingLabTransportError.TIMEOUT)
        synchronized(sendLock) {
            val stream = output.get() ?: throw transportFailure(PairingLabTransportError.CLOSED)
            if (closed.get()) throw transportFailure(PairingLabTransportError.CLOSED)
            val payload = frame.copyOf()
            val future: Future<*> = try {
                writer.submit {
                    try {
                        stream.writeByte(if (channel == Channel.CONTROL) 0 else 1)
                        stream.writeInt(payload.size)
                        stream.write(payload)
                        stream.flush()
                    } finally {
                        payload.fill(0)
                    }
                }
            } catch (_: RuntimeException) {
                payload.fill(0)
                throw transportFailure(PairingLabTransportError.CLOSED)
            }
            try {
                future.get(timeoutMillis, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                future.cancel(true)
                close()
                throw transportFailure(PairingLabTransportError.TIMEOUT)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                future.cancel(true)
                close()
                throw transportFailure(PairingLabTransportError.CANCELLED)
            } catch (_: ExecutionException) {
                close()
                throw transportFailure(PairingLabTransportError.IO)
            }
        }
    }

    /** Reads one bounded frame; a timeout before its first byte returns null. */
    override fun receive(timeoutMillis: Long): org.kryptopass.pairinglab.LabTransportFrame? =
        synchronized(receiveLock) {
            val stream = input.get() ?: throw transportFailure(PairingLabTransportError.CLOSED)
            if (closed.get()) throw transportFailure(PairingLabTransportError.CLOSED)
            if (timeoutMillis <= 0L) return null
            val previousTimeout = try {
                socket.soTimeout
            } catch (_: IOException) {
                throw transportFailure(PairingLabTransportError.CLOSED)
            }
            try {
                socket.soTimeout = timeoutMillis.coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
                val channel = try {
                    val wireLane = stream.readUnsignedByte()
                    when (wireLane) {
                        0 -> Channel.CONTROL
                        1 -> Channel.DATA
                        else -> throw transportFailure(PairingLabTransportError.IO)
                    }
                } catch (_: SocketTimeoutException) {
                    return null
                }
                val length = try {
                    stream.readInt()
                } catch (_: SocketTimeoutException) {
                    close()
                    throw transportFailure(PairingLabTransportError.IO)
                }
                if (length !in 1..ProtocolLimits.MAX_FRAME_SIZE) {
                    close()
                    throw transportFailure(PairingLabTransportError.FRAME_TOO_LARGE)
                }
                val payload = ByteArray(length)
                try {
                    stream.readFully(payload)
                    org.kryptopass.pairinglab.LabTransportFrame(channel, payload)
                } catch (_: IOException) {
                    payload.fill(0)
                    close()
                    throw transportFailure(PairingLabTransportError.IO)
                } finally {
                    payload.fill(0)
                }
            } catch (error: PairingLabTransportException) {
                if (error.error != PairingLabTransportError.TIMEOUT) close()
                throw error
            } catch (_: IOException) {
                close()
                throw transportFailure(PairingLabTransportError.IO)
            } finally {
                if (!closed.get()) {
                    try {
                        socket.soTimeout = previousTimeout
                    } catch (_: IOException) {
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
        } catch (_: IOException) {
            // Closing is best effort and never exposes socket details.
        }
        input.getAndSet(null)?.let { stream ->
            try {
                stream.close()
            } catch (_: IOException) {
                // The socket itself is already closed.
            }
        }
        output.getAndSet(null)?.let { stream ->
            try {
                stream.close()
            } catch (_: IOException) {
                // The socket itself is already closed.
            }
        }
    }

    override fun toString(): String = "DebugTcpFrameTransport([redacted])"

    private fun transportFailure(code: PairingLabTransportError) = PairingLabTransportException(code)

    companion object {
        const val EMULATOR_HOST: String = "10.0.2.2"
        const val CONNECT_TIMEOUT_MS: Int = 10_000
        const val READ_TIMEOUT_MS: Int = 120_000
    }
}
