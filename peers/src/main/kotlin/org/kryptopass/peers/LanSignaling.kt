package org.kryptopass.peers

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64

/**
 * The WebSocket a device on the same network signals through when this device hosts, the phone's
 * side of Desktop's `kp-lan` listener. It only carries the SDP exchange: nothing here is trusted,
 * since Noise authenticates the peer afterwards. Bounded: one text message at a time, 256 KiB.
 */
class LanSignalingServer(address: InetAddress, port: Int = 0) : AutoCloseable {
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(address, port), 4)
    }

    val port: Int get() = server.localPort

    /**
     * Waits for one peer whose request path [authorize] accepts. A refused request gets a 400 and
     * the wait goes on until [timeoutMillis] ends. Returns null on timeout.
     */
    fun accept(timeoutMillis: Long, authorize: (String) -> Boolean): LanSignalingConnection? {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        while (true) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return null
            server.soTimeout = left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val socket = try {
                server.accept()
            } catch (_: SocketTimeoutException) {
                return null
            }
            val connection = try {
                socket.soTimeout = HANDSHAKE_TIMEOUT_MILLIS
                upgrade(socket, authorize)
            } catch (_: IOException) {
                null
            }
            if (connection != null) return connection
            runCatching { socket.close() }
        }
    }

    override fun close() {
        runCatching { server.close() }
    }

    private fun upgrade(socket: Socket, authorize: (String) -> Boolean): LanSignalingConnection? {
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val lines = readHead(input, System.nanoTime() + HANDSHAKE_TIMEOUT_MILLIS * 1_000_000L)
        val request = lines.firstOrNull()?.split(' ').orEmpty()
        val headers = lines.drop(1).mapNotNull { line ->
            val split = line.indexOf(':')
            if (split <= 0) null else line.substring(0, split).trim().lowercase() to line.substring(split + 1).trim()
        }.toMap()
        val key = headers["sec-websocket-key"]
        val valid = request.size == 3 && request[0] == "GET" && request[2] == "HTTP/1.1" &&
            '?' !in request[1] && key != null &&
            headers["upgrade"]?.equals("websocket", ignoreCase = true) == true &&
            headers["sec-websocket-version"] == "13" && authorize(request[1])
        if (!valid) {
            output.write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            output.flush()
            return null
        }
        val accept = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest((key + WEBSOCKET_GUID).toByteArray(Charsets.US_ASCII)),
        )
        output.write(
            ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII),
        )
        output.flush()
        return LanSignalingConnection(socket, input, request[1])
    }

    /** The whole head has one deadline, so a peer trickling bytes cannot hold the listener. */
    private fun readHead(input: InputStream, deadline: Long): List<String> {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            if (System.nanoTime() >= deadline) throw SocketTimeoutException()
            val byte = input.read()
            if (byte < 0) throw EOFException()
            head.write(byte)
            if (head.size() > MAX_HEAD_BYTES) throw IOException("request head too large")
            matched = when {
                byte == HEAD_END[matched].toInt() -> matched + 1
                byte == HEAD_END[0].toInt() -> 1
                else -> 0
            }
        }
        return head.toString(Charsets.US_ASCII.name()).split("\r\n").filter { it.isNotEmpty() }
    }

    private companion object {
        const val HANDSHAKE_TIMEOUT_MILLIS = 5_000
        const val MAX_HEAD_BYTES = 8 * 1024
        const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        val HEAD_END = "\r\n\r\n".toByteArray(Charsets.US_ASCII)
    }
}

/** One upgraded signaling socket. A client frame must be masked, as RFC 6455 requires. */
class LanSignalingConnection internal constructor(
    private val socket: Socket,
    private val input: InputStream,
    val path: String,
) : SignalingSocket {
    private val output: OutputStream = socket.getOutputStream()
    private var messageDeadline = 0L

    /** The next text message, or null at a timeout or when the peer closed. */
    override fun receiveText(timeoutMillis: Long): String? {
        socket.soTimeout = timeoutMillis.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        messageDeadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val message = ByteArrayOutputStream()
        try {
            while (true) {
                val first = readByte()
                val second = readByte()
                val fin = first and 0x80 != 0
                val opcode = first and 0x0f
                if (first and 0x70 != 0 || second and 0x80 == 0) throw IOException("invalid frame")
                val length = when (val short = second and 0x7f) {
                    126 -> (readByte() shl 8) or readByte()
                    127 -> {
                        var value = 0L
                        repeat(8) { value = (value shl 8) or readByte().toLong() }
                        if (value !in 0..MAX_MESSAGE_BYTES) throw IOException("frame too large")
                        value.toInt()
                    }
                    else -> short
                }
                if (message.size() + length > MAX_MESSAGE_BYTES) throw IOException("message too large")
                val mask = ByteArray(4) { readByte().toByte() }
                val payload = ByteArray(length) { index -> (readByte() xor mask[index % 4].toInt()).toByte() }
                when (opcode) {
                    0x8 -> return null
                    0x9 -> writeFrame(0xA, payload)
                    0xA -> Unit
                    0x1, 0x0 -> {
                        message.write(payload)
                        if (fin) return message.toString(Charsets.UTF_8.name())
                    }
                    else -> throw IOException("unsupported frame")
                }
            }
        } catch (_: SocketTimeoutException) {
            return null
        } catch (_: EOFException) {
            return null
        }
    }

    override fun sendText(text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_MESSAGE_BYTES) throw IOException("message too large")
        writeFrame(0x1, bytes)
    }

    private fun readByte(): Int {
        if (System.nanoTime() >= messageDeadline) throw SocketTimeoutException()
        val value = input.read()
        if (value < 0) throw EOFException()
        return value
    }

    @Synchronized
    private fun writeFrame(opcode: Int, payload: ByteArray) {
        val frame = ByteArrayOutputStream(payload.size + 10)
        frame.write(0x80 or opcode)
        when {
            payload.size < 126 -> frame.write(payload.size)
            payload.size <= 0xffff -> {
                frame.write(126)
                frame.write(payload.size ushr 8)
                frame.write(payload.size and 0xff)
            }
            else -> {
                frame.write(127)
                for (shift in 56 downTo 0 step 8) frame.write(((payload.size.toLong() ushr shift) and 0xff).toInt())
            }
        }
        frame.write(payload)
        output.write(frame.toByteArray())
        output.flush()
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private companion object {
        const val MAX_MESSAGE_BYTES = 256 * 1024
    }
}

/** The texts a guest scans or types to answer an invitation, as Desktop writes them. */
object PairingBootstrapText {
    private val encoder = Base64.getUrlEncoder().withoutPadding()

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun quote(text: String): String {
        require(text.none { it == '"' || it == '\\' || it.code < 0x20 }) { "bootstrap_text" }
        return "\"$text\""
    }

    /** `kpauto1` with a LAN address and the relay, `kpnet1` without one, `kplan1` without a relay. */
    fun encode(
        sessionId: ByteArray,
        invitationBytes: ByteArray,
        lanHost: String?,
        lanPort: Int,
        relayOrigin: String?,
        roomId: ByteArray?,
    ): String {
        require(lanHost != null || relayOrigin != null) { "bootstrap_route" }
        require((relayOrigin == null) == (roomId == null)) { "bootstrap_relay" }
        val fields = ArrayList<String>()
        fields += "\"v\":1"
        if (lanHost != null) {
            fields += "\"host\":${quote(lanHost)}"
            fields += "\"port\":$lanPort"
        }
        if (relayOrigin != null) {
            fields += "\"relay\":${quote(relayOrigin)}"
            fields += "\"room\":${quote(hex(checkNotNull(roomId)))}"
        }
        fields += "\"session\":${quote(hex(sessionId))}"
        fields += "\"kind\":\"pair\""
        fields += "\"data\":${quote(encoder.encodeToString(invitationBytes))}"
        val prefix = when {
            lanHost != null && relayOrigin != null -> "kpauto1"
            relayOrigin != null -> "kpnet1"
            else -> "kplan1"
        }
        return prefix + ":" + encoder.encodeToString(fields.joinToString(",", "{", "}").toByteArray(Charsets.UTF_8))
    }
}
