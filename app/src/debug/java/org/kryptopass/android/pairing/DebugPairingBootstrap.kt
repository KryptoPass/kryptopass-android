package org.kryptopass.android.pairing

import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.core.protocol.ProtocolLimits

enum class DebugPairingCarrier {
    LOOPBACK_TCP,
    LAN_WEBRTC,
}

/** A parsed debug bootstrap. Its session id and invitation are wiped when closed. */
sealed class DebugPairingBootstrap protected constructor(
    val port: Int,
    private val sessionIdBytes: ByteArray,
    val host: String,
    val carrier: DebugPairingCarrier,
) : AutoCloseable {
    fun copySessionId(): ByteArray = synchronized(this) { sessionIdBytes.copyOf() }

    @Synchronized
    final override fun close() {
        sessionIdBytes.fill(0)
        closeContents()
    }

    protected open fun closeContents() = Unit

    override fun toString(): String = "DebugPairingBootstrap(port=$port, data=[redacted])"

    class Pairing internal constructor(
        port: Int,
        sessionId: ByteArray,
        val invitation: PairingInvitation,
        host: String = DebugPairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: DebugPairingCarrier = DebugPairingCarrier.LOOPBACK_TCP,
    ) : DebugPairingBootstrap(port, sessionId, host, carrier) {
        override fun closeContents() = invitation.close()

        override fun toString(): String = "DebugPairingBootstrap.Pairing(port=$port, data=[redacted])"
    }

    class Reconnect internal constructor(
        port: Int,
        sessionId: ByteArray,
        expectedDeviceId: ByteArray,
        host: String = DebugPairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: DebugPairingCarrier = DebugPairingCarrier.LOOPBACK_TCP,
    ) : DebugPairingBootstrap(port, sessionId, host, carrier) {
        private val expectedDeviceIdBytes = expectedDeviceId.copyOf()

        fun copyExpectedDeviceId(): ByteArray = synchronized(this) { expectedDeviceIdBytes.copyOf() }

        override fun closeContents() = synchronized(this) { expectedDeviceIdBytes.fill(0) }

        override fun toString(): String = "DebugPairingBootstrap.Reconnect(port=$port, data=[redacted])"
    }

    companion object {
        const val DEFAULT_LOOPBACK_HOST = "10.0.2.2"
    }
}

enum class BootstrapFailure {
    MALFORMED,
    EXPIRED,
}

sealed interface BootstrapParseResult {
    data class Success(val value: DebugPairingBootstrap) : BootstrapParseResult

    data class Failure(val reason: BootstrapFailure) : BootstrapParseResult
}

/** Strict parser for the debug-only out-of-band invitation and trusted-peer reconnect codes. */
object DebugPairingBootstrapParser {
    private const val MAX_BOOTSTRAP_CHARS = 4096
    private const val MAX_LEGACY_BOOTSTRAP_CHARS = 1024
    private const val MAX_LAN_JSON_BYTES = 2048
    private val portPattern = Regex("[1-9][0-9]{0,4}")
    private val sessionPattern = Regex("[0-9a-f]{32}")
    private val invitePattern = Regex("[A-Za-z0-9_-]+")
    private val deviceIdPattern = Regex("[0-9a-f]{64}")
    private val outerBase64Pattern = Regex("[A-Za-z0-9_-]+")
    private val jsonFieldNames = setOf("v", "host", "port", "session", "kind", "data")

    /** The caller should immediately clear the EditText after parsing this token-bearing input. */
    fun parse(
        input: String,
        nowUnixMs: Long = System.currentTimeMillis(),
    ): BootstrapParseResult {
        if (input.length !in 1..MAX_BOOTSTRAP_CHARS) return malformed()
        if (input.startsWith("kplan1:")) return parseLan(input, nowUnixMs)
        if (input.length > MAX_LEGACY_BOOTSTRAP_CHARS) return malformed()
        val fields = input.split(':')
        if (fields.size != 4) return malformed()
        val port = parsePort(fields[1]) ?: return malformed()
        val sessionId = decodeHex(fields[2], sessionPattern) ?: return malformed()
        if (sessionId.all { it == 0.toByte() }) {
            sessionId.fill(0)
            return malformed()
        }

        return when (fields[0]) {
            "kpdev1" -> parseInvitation(port, sessionId, fields[3], nowUnixMs)
            "kpdevr1" -> parseReconnect(port, sessionId, fields[3])
            else -> {
                sessionId.fill(0)
                malformed()
            }
        }
    }

    private fun parseLan(input: String, nowUnixMs: Long): BootstrapParseResult {
        val encodedJson = input.substring("kplan1:".length)
        if (!outerBase64Pattern.matches(encodedJson)) return malformed()
        val jsonBytes = try {
            Base64.decode(encodedJson, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return malformed()
        }
        var sessionToClear: ByteArray? = null
        try {
            if (jsonBytes.size > MAX_LAN_JSON_BYTES ||
                Base64.encodeToString(
                    jsonBytes,
                    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
                ) != encodedJson
            ) {
                return malformed()
            }
            val json = decodeUtf8Strict(jsonBytes) ?: return malformed()
            val fields = parseLanJson(json) ?: return malformed()
            val port = parsePort(fields.port) ?: return malformed()
            if (!DebugLanAddress.isAllowed(fields.host)) return malformed()
            val sessionId = decodeHex(fields.session, sessionPattern) ?: return malformed()
            if (sessionId.all { it == 0.toByte() }) {
                sessionId.fill(0)
                return malformed()
            }
            sessionToClear = sessionId
            val result = when (fields.kind) {
                "pair" -> parseInvitation(
                    port = port,
                    sessionId = sessionId,
                    encodedInvite = fields.data,
                    nowUnixMs = nowUnixMs,
                    host = fields.host,
                    carrier = DebugPairingCarrier.LAN_WEBRTC,
                )
                "reconnect" -> parseReconnect(
                    port = port,
                    sessionId = sessionId,
                    encodedDeviceId = fields.data,
                    host = fields.host,
                    carrier = DebugPairingCarrier.LAN_WEBRTC,
                )
                else -> {
                    sessionId.fill(0)
                    malformed()
                }
            }
            sessionToClear = null
            return result
        } catch (_: Exception) {
            return malformed()
        } finally {
            sessionToClear?.fill(0)
            jsonBytes.fill(0)
        }
    }

    private fun parseLanJson(json: String): LanJsonFields? {
        return try {
            val seen = HashSet<String>(jsonFieldNames.size)
            var version: String? = null
            var host: String? = null
            var port: String? = null
            var session: String? = null
            var kind: String? = null
            var data: String? = null
            JsonReader(StringReader(json)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (name !in jsonFieldNames || !seen.add(name)) return null
                    when (name) {
                        "v" -> {
                            if (reader.peek() != JsonToken.NUMBER) return null
                            version = reader.nextString()
                        }
                        "host" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            host = reader.nextString()
                        }
                        "port" -> {
                            if (reader.peek() != JsonToken.NUMBER) return null
                            port = reader.nextString()
                        }
                        "session" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            session = reader.nextString()
                        }
                        "kind" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            kind = reader.nextString()
                        }
                        "data" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            data = reader.nextString()
                        }
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return null
            }
            if (seen != jsonFieldNames || version != "1") return null
            LanJsonFields(
                host = host ?: return null,
                port = port ?: return null,
                session = session ?: return null,
                kind = kind ?: return null,
                data = data ?: return null,
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeUtf8Strict(bytes: ByteArray): String? {
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: Exception) {
            null
        }
    }

    private fun parseInvitation(
        port: Int,
        sessionId: ByteArray,
        encodedInvite: String,
        nowUnixMs: Long,
        host: String = DebugPairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: DebugPairingCarrier = DebugPairingCarrier.LOOPBACK_TCP,
    ): BootstrapParseResult {
        if (!invitePattern.matches(encodedInvite)) {
            sessionId.fill(0)
            return malformed()
        }
        val inviteBytes = try {
            Base64.decode(encodedInvite, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            sessionId.fill(0)
            return malformed()
        }
        try {
            if (inviteBytes.size > ProtocolLimits.MAX_PAIRING_INVITE_SIZE ||
                Base64.encodeToString(
                    inviteBytes,
                    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
                ) != encodedInvite
            ) {
                sessionId.fill(0)
                return malformed()
            }
            val invitation = try {
                PairingInvitation.fromQrBytes(inviteBytes)
            } catch (_: Exception) {
                sessionId.fill(0)
                return malformed()
            }
            if (nowUnixMs < 0 || invitation.expiresAtUnixMs <= nowUnixMs.toULong()) {
                invitation.close()
                sessionId.fill(0)
                return BootstrapParseResult.Failure(BootstrapFailure.EXPIRED)
            }
            return BootstrapParseResult.Success(
                DebugPairingBootstrap.Pairing(port, sessionId, invitation, host, carrier),
            )
        } finally {
            inviteBytes.fill(0)
        }
    }

    private fun parseReconnect(
        port: Int,
        sessionId: ByteArray,
        encodedDeviceId: String,
        host: String = DebugPairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: DebugPairingCarrier = DebugPairingCarrier.LOOPBACK_TCP,
    ): BootstrapParseResult {
        val deviceId = decodeHex(encodedDeviceId, deviceIdPattern)
        if (deviceId == null || deviceId.all { it == 0.toByte() }) {
            deviceId?.fill(0)
            sessionId.fill(0)
            return malformed()
        }
        return BootstrapParseResult.Success(
            DebugPairingBootstrap.Reconnect(port, sessionId, deviceId, host, carrier),
        )
            .also { deviceId.fill(0) }
    }

    private fun parsePort(value: String): Int? {
        if (!portPattern.matches(value)) return null
        return value.toIntOrNull()?.takeIf { it in 1..65535 }
    }

    private fun decodeHex(value: String, pattern: Regex): ByteArray? {
        if (!pattern.matches(value)) return null
        return ByteArray(value.length / 2) { index ->
            val high = value[index * 2].digitToInt(16)
            val low = value[index * 2 + 1].digitToInt(16)
            ((high shl 4) or low).toByte()
        }
    }

    private fun malformed() = BootstrapParseResult.Failure(BootstrapFailure.MALFORMED)

    private class LanJsonFields(
        val host: String,
        val port: String,
        val session: String,
        val kind: String,
        val data: String,
    )
}
