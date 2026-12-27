package org.kryptopass.peers

import java.io.IOException

/** A bidirectional text channel to a signaling peer. Everything it carries is untrusted. */
interface SignalingSocket : AutoCloseable {
    /** The next message, or null at a timeout or when the peer closed. */
    fun receiveText(timeoutMillis: Long): String?

    fun sendText(text: String)

    override fun close()
}

/**
 * The host's half of the signaling exchange, Desktop's `negotiate_offer_answer` and
 * `RelayHost::accept`. The result is only a route: Noise authenticates whoever comes through it.
 */
class HostNegotiation(private val socket: SignalingSocket) : AutoCloseable {
    /**
     * On a relay: waits for the relay to pair us, then for the guest to name itself. [authorize]
     * runs before any WebRTC state exists, so an unknown device costs nothing.
     */
    fun awaitRelayGuest(timeoutMillis: Long, authorize: (ByteArray) -> Boolean): ByteArray {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        awaitReady(timeoutMillis)
        return receiveRequest((deadline - System.nanoTime()) / 1_000_000L, authorize)
    }

    /** On a relay: waits for the relay to pair us. It may take hours; nothing exists yet. */
    fun awaitReady(timeoutMillis: Long) {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val ready = FlatJson.parse(next(deadline)) ?: throw IOException("signal_malformed")
        if (ready != READY) throw IOException("signal_not_ready")
    }

    /** Once paired: the guest names itself, and [authorize] decides whether to go on. */
    fun receiveRequest(timeoutMillis: Long, authorize: (ByteArray) -> Boolean): ByteArray {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val request = FlatJson.parse(next(deadline)) ?: throw IOException("signal_malformed")
        if (request.keys != REQUEST_FIELDS || request["v"] != 1 || request["type"] != "request") {
            throw IOException("signal_not_request")
        }
        val device = (request["device"] as? String)?.let { decodeHex(it, DEVICE_ID_BYTES) }
            ?: throw IOException("signal_device")
        if (device.all { it == 0.toByte() } || !authorize(device)) throw IOException("signal_unauthorized")
        return device
    }

    /** Tells a resuming guest which session this attempt uses. */
    fun announceSession(sessionId: ByteArray) {
        require(sessionId.size == SESSION_ID_BYTES && sessionId.any { it != 0.toByte() }) { "session_id" }
        socket.sendText("""{"v":1,"type":"resume","session":"${encodeHex(sessionId)}"}""")
    }

    fun receiveOffer(timeoutMillis: Long): String {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val offer = FlatJson.parse(next(deadline)) ?: throw IOException("signal_malformed")
        if (offer.keys != SDP_FIELDS || offer["v"] != 1 || offer["type"] != "offer") {
            throw IOException("signal_not_offer")
        }
        return offer["sdp"] as? String ?: throw IOException("signal_not_offer")
    }

    fun sendAnswer(sdp: String) {
        socket.sendText("""{"v":1,"type":"answer","sdp":${FlatJson.quote(sdp)}}""")
    }

    private fun next(deadline: Long): String {
        val left = (deadline - System.nanoTime()) / 1_000_000L
        if (left <= 0) throw IOException("signal_timeout")
        return socket.receiveText(left) ?: throw IOException("signal_closed")
    }

    override fun close() = socket.close()

    companion object {
        private const val DEVICE_ID_BYTES = 32
        private const val SESSION_ID_BYTES = 16
        private val READY = mapOf("v" to 1, "type" to "ready")
        private val REQUEST_FIELDS = setOf("v", "type", "device")
        private val SDP_FIELDS = setOf("v", "type", "sdp")

        private fun encodeHex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }

        private fun decodeHex(text: String, size: Int): ByteArray? {
            if (text.length != size * 2 || text.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
            return ByteArray(size) { index -> text.substring(index * 2, index * 2 + 2).toInt(16).toByte() }
        }

        /** The device a resume path `/kp/lan/v1/resume/<hex>` names, or null for any other path. */
        fun resumePathDevice(path: String): ByteArray? {
            if (!path.startsWith(RESUME_PATH_PREFIX)) return null
            return decodeHex(path.removePrefix(RESUME_PATH_PREFIX), DEVICE_ID_BYTES)
                ?.takeIf { device -> device.any { it != 0.toByte() } }
        }

        const val RESUME_PATH_PREFIX = "/kp/lan/v1/resume/"
        fun pairingPath(sessionId: ByteArray) = "/kp/lan/v1/" + encodeHex(sessionId)
    }
}

/**
 * A strict reader of the flat JSON objects signaling uses: string or small-integer values, no
 * nesting, no duplicate names. Anything else is refused rather than interpreted. Values come back
 * as a String or an Int, so a number can never pass for a string or the other way round.
 */
internal object FlatJson {
    private const val MAX_FIELDS = 8

    fun parse(text: String): Map<String, Any>? = try {
        Reader(text).readObject()
    } catch (_: IllegalArgumentException) {
        null
    }

    fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        for (char in value) {
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char.code < 0x20 -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
        }
        append('"')
    }

    private class Reader(private val text: String) {
        private var index = 0

        fun readObject(): Map<String, Any> {
            val fields = LinkedHashMap<String, Any>()
            skip()
            expect('{')
            skip()
            if (peek() == '}') {
                index++
            } else {
                while (true) {
                    skip()
                    val name = readString()
                    skip()
                    expect(':')
                    skip()
                    val value: Any = if (peek() == '"') readString() else readInteger()
                    require(fields.put(name, value) == null && fields.size <= MAX_FIELDS)
                    skip()
                    val next = take()
                    if (next == '}') break
                    require(next == ',')
                }
            }
            skip()
            require(index == text.length)
            return fields
        }

        private fun readInteger(): Int {
            val start = index
            while (index < text.length && text[index] in '0'..'9') index++
            val digits = text.substring(start, index)
            require(digits.length in 1..9 && (digits == "0" || digits[0] != '0'))
            return digits.toInt()
        }

        private fun readString(): String {
            expect('"')
            val out = StringBuilder()
            while (true) {
                val char = take()
                when {
                    char == '"' -> return out.toString()
                    char.code < 0x20 -> throw IllegalArgumentException()
                    char == '\\' -> when (val escaped = take()) {
                        '"', '\\', '/' -> out.append(escaped)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000c')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            require(index + 4 <= text.length)
                            val hex = text.substring(index, index + 4)
                            require(hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
                            out.append(hex.toInt(16).toChar())
                            index += 4
                        }
                        else -> throw IllegalArgumentException()
                    }
                    else -> out.append(char)
                }
            }
        }

        private fun skip() {
            while (index < text.length && text[index] in " \t\r\n") index++
        }

        private fun peek(): Char {
            require(index < text.length)
            return text[index]
        }

        private fun take(): Char = peek().also { index++ }

        private fun expect(char: Char) = require(take() == char)
    }
}
