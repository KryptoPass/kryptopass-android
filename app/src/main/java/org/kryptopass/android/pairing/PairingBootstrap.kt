package org.kryptopass.android.pairing

import android.util.Base64
import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.net.InetAddress
import org.kryptopass.core.ffi.decodePairingOffer
import org.kryptopass.peers.PairingInvitation
import org.kryptopass.core.protocol.ProtocolLimits

enum class PairingCarrier {
    LOOPBACK_TCP,
    LAN_WEBRTC,
    INTERNET_WEBRTC,
}

/** One address the offering device listens on, already checked as a LAN literal. */
data class LanEndpoint(val host: String, val port: Int) {
    override fun toString(): String = "LanEndpoint(family=${if (':' in host) "ipv6" else "ipv4"}, port=$port)"
}

/**
 * A parsed bootstrap. Its session id and invitation are wiped when closed. [host] and [port]
 * are the first of [lanEndpoints]; a `kp2:` offer may list several, tried at once.
 */
sealed class PairingBootstrap protected constructor(
    val port: Int,
    private val sessionIdBytes: ByteArray,
    val host: String,
    val carrier: PairingCarrier,
    val relayOrigin: String? = null,
    roomId: ByteArray? = null,
    lanEndpoints: List<LanEndpoint>? = null,
) : AutoCloseable {
    val lanEndpoints: List<LanEndpoint> = lanEndpoints
        ?: if (carrier == PairingCarrier.LAN_WEBRTC) listOf(LanEndpoint(host, port)) else emptyList()

    private val roomIdBytes = roomId?.copyOf()

    fun copySessionId(): ByteArray = synchronized(this) { sessionIdBytes.copyOf() }

    fun copyRoomId(): ByteArray? = synchronized(this) { roomIdBytes?.copyOf() }

    @Synchronized
    final override fun close() {
        sessionIdBytes.fill(0)
        roomIdBytes?.fill(0)
        closeContents()
    }

    protected open fun closeContents() = Unit

    override fun toString(): String = "PairingBootstrap(port=$port, data=[redacted])"

    class Pairing internal constructor(
        port: Int,
        sessionId: ByteArray,
        val invitation: PairingInvitation,
        host: String = PairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: PairingCarrier = PairingCarrier.LOOPBACK_TCP,
        relayOrigin: String? = null,
        roomId: ByteArray? = null,
        lanEndpoints: List<LanEndpoint>? = null,
    ) : PairingBootstrap(port, sessionId, host, carrier, relayOrigin, roomId, lanEndpoints) {
        override fun closeContents() = invitation.close()

        override fun toString(): String = "PairingBootstrap.Pairing(port=$port, data=[redacted])"
    }

    class Reconnect internal constructor(
        port: Int,
        sessionId: ByteArray,
        expectedDeviceId: ByteArray,
        host: String = PairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: PairingCarrier = PairingCarrier.LOOPBACK_TCP,
        relayOrigin: String? = null,
        roomId: ByteArray? = null,
        lanEndpoints: List<LanEndpoint>? = null,
    ) : PairingBootstrap(port, sessionId, host, carrier, relayOrigin, roomId, lanEndpoints) {
        private val expectedDeviceIdBytes = expectedDeviceId.copyOf()

        fun copyExpectedDeviceId(): ByteArray = synchronized(this) { expectedDeviceIdBytes.copyOf() }

        override fun closeContents() = synchronized(this) { expectedDeviceIdBytes.fill(0) }

        override fun toString(): String = "PairingBootstrap.Reconnect(port=$port, data=[redacted])"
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
    data class Success(val value: PairingBootstrap) : BootstrapParseResult

    data class Failure(val reason: BootstrapFailure) : BootstrapParseResult
}

/** Strict parser for the debug-only out-of-band invitation and trusted-peer reconnect codes. */
object PairingBootstrapParser {
    private const val MAX_BOOTSTRAP_CHARS = 4096
    private const val OFFER_PREFIX = "kp2:"
    private const val LOG_TAG = "KryptoPassPairing"
    private const val MAX_LEGACY_BOOTSTRAP_CHARS = 1024
    private const val MAX_LAN_JSON_BYTES = 2048
    private val portPattern = Regex("[1-9][0-9]{0,4}")
    private val sessionPattern = Regex("[0-9a-f]{32}")
    private val invitePattern = Regex("[A-Za-z0-9_-]+")
    private val deviceIdPattern = Regex("[0-9a-f]{64}")
    private val roomPattern = Regex("[0-9a-f]{64}")
    private val outerBase64Pattern = Regex("[A-Za-z0-9_-]+")
    private val jsonFieldNames = setOf("v", "host", "port", "session", "kind", "data")
    private val internetJsonFieldNames = setOf("v", "relay", "room", "session", "kind", "data")
    private val autoJsonFieldNames = setOf("v", "host", "port", "relay", "room", "session", "kind", "data")

    /** The caller should immediately clear the EditText after parsing this token-bearing input. */
    fun parse(
        input: String,
        nowUnixMs: Long = System.currentTimeMillis(),
        allowLocalWsForTests: Boolean = false,
    ): BootstrapParseResult {
        if (input.length !in 1..MAX_BOOTSTRAP_CHARS) return malformed()
        if (input.startsWith(OFFER_PREFIX)) return parseOffer(input, nowUnixMs, allowLocalWsForTests)
        if (input.startsWith("kplan1:")) return parseLan(input, nowUnixMs)
        if (input.startsWith("kpnet1:")) return parseInternet(input, nowUnixMs, allowLocalWsForTests)
        if (input.startsWith("kpauto1:")) return parseAuto(input, nowUnixMs, allowLocalWsForTests)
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

    private fun parseInternet(
        input: String,
        nowUnixMs: Long,
        allowLocalWsForTests: Boolean,
    ): BootstrapParseResult {
        val encodedJson = input.substring("kpnet1:".length)
        if (!outerBase64Pattern.matches(encodedJson)) return malformed()
        val jsonBytes = try {
            Base64.decode(encodedJson, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return malformed()
        }
        var sessionToClear: ByteArray? = null
        var roomToClear: ByteArray? = null
        try {
            if (jsonBytes.size > MAX_LAN_JSON_BYTES || Base64.encodeToString(
                    jsonBytes,
                    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
                ) != encodedJson
            ) return malformed()
            val json = decodeUtf8Strict(jsonBytes) ?: return malformed()
            val fields = parseInternetJson(json) ?: return malformed()
            if (!isValidRelayOrigin(fields.relay, allowLocalWsForTests)) return malformed()
            val sessionId = decodeHex(fields.session, sessionPattern) ?: return malformed()
            if (sessionId.all { it == 0.toByte() }) {
                sessionId.fill(0)
                return malformed()
            }
            sessionToClear = sessionId
            val roomId = decodeHex(fields.room, roomPattern) ?: return malformed()
            if (roomId.all { it == 0.toByte() }) {
                roomId.fill(0)
                return malformed()
            }
            roomToClear = roomId
            val result = when (fields.kind) {
                "pair" -> parseInternetInvitation(
                    sessionId = sessionId,
                    roomId = roomId,
                    relayOrigin = fields.relay,
                    encodedInvite = fields.data,
                    nowUnixMs = nowUnixMs,
                )
                "reconnect" -> parseInternetReconnect(
                    sessionId = sessionId,
                    roomId = roomId,
                    relayOrigin = fields.relay,
                    encodedDeviceId = fields.data,
                )
                else -> malformed()
            }
            if (result is BootstrapParseResult.Success) {
                sessionToClear = null
            }
            return result
        } catch (_: Exception) {
            return malformed()
        } finally {
            sessionToClear?.fill(0)
            roomToClear?.fill(0)
            jsonBytes.fill(0)
        }
    }

    /**
     * Both routes in one code: a LAN carrier whose relay room is the fallback when the LAN
     * address cannot be reached. Every field is validated as strictly as in its own format.
     */
    private fun parseAuto(
        input: String,
        nowUnixMs: Long,
        allowLocalWsForTests: Boolean,
    ): BootstrapParseResult {
        val encodedJson = input.substring("kpauto1:".length)
        if (!outerBase64Pattern.matches(encodedJson)) return malformed()
        val jsonBytes = try {
            Base64.decode(encodedJson, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        } catch (_: IllegalArgumentException) {
            return malformed()
        }
        var sessionToClear: ByteArray? = null
        var roomToClear: ByteArray? = null
        try {
            if (jsonBytes.size > MAX_LAN_JSON_BYTES || Base64.encodeToString(
                    jsonBytes,
                    Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
                ) != encodedJson
            ) return malformed()
            val json = decodeUtf8Strict(jsonBytes) ?: return malformed()
            val fields = parseFlatJson(json, autoJsonFieldNames, numberFields = setOf("v", "port")) ?: return malformed()
            if (fields["v"] != "1") return malformed()
            val port = parsePort(fields.getValue("port")) ?: return malformed()
            val host = fields.getValue("host")
            if (!LanAddress.isAllowed(host)) return malformed()
            val relay = fields.getValue("relay")
            if (!isValidRelayOrigin(relay, allowLocalWsForTests)) return malformed()
            val sessionId = decodeHex(fields.getValue("session"), sessionPattern) ?: return malformed()
            sessionToClear = sessionId
            if (sessionId.all { it == 0.toByte() }) return malformed()
            val roomId = decodeHex(fields.getValue("room"), roomPattern) ?: return malformed()
            roomToClear = roomId
            if (roomId.all { it == 0.toByte() }) return malformed()
            val result = when (fields.getValue("kind")) {
                "pair" -> parseInvitation(
                    port = port,
                    sessionId = sessionId,
                    encodedInvite = fields.getValue("data"),
                    nowUnixMs = nowUnixMs,
                    host = host,
                    carrier = PairingCarrier.LAN_WEBRTC,
                    relayOrigin = relay,
                    roomId = roomId,
                )
                "reconnect" -> parseReconnect(
                    port = port,
                    sessionId = sessionId,
                    encodedDeviceId = fields.getValue("data"),
                    host = host,
                    carrier = PairingCarrier.LAN_WEBRTC,
                    relayOrigin = relay,
                    roomId = roomId,
                )
                else -> malformed()
            }
            // Both parsers take ownership of the session id, success or not.
            sessionToClear = null
            return result
        } catch (_: Exception) {
            return malformed()
        } finally {
            sessionToClear?.fill(0)
            roomToClear?.fill(0)
            jsonBytes.fill(0)
        }
    }

    /** Strict flat object of exactly [names]; [numberFields] must be JSON numbers, the rest strings. */
    private fun parseFlatJson(json: String, names: Set<String>, numberFields: Set<String>): Map<String, String>? = try {
        val values = HashMap<String, String>(names.size)
        JsonReader(StringReader(json)).use { reader ->
            reader.isLenient = false
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (name !in names || name in values) return null
                val expected = if (name in numberFields) JsonToken.NUMBER else JsonToken.STRING
                if (reader.peek() != expected) return null
                values[name] = reader.nextString()
            }
            reader.endObject()
            if (reader.peek() != JsonToken.END_DOCUMENT) return null
        }
        values.takeIf { it.keys == names }
    } catch (_: Exception) {
        null
    }

    private fun parseInternetJson(json: String): InternetJsonFields? = try {
        val seen = HashSet<String>(internetJsonFieldNames.size)
        var version: String? = null
        var relay: String? = null
        var room: String? = null
        var session: String? = null
        var kind: String? = null
        var data: String? = null
        JsonReader(StringReader(json)).use { reader ->
            reader.isLenient = false
            reader.beginObject()
            while (reader.hasNext()) {
                val name = reader.nextName()
                if (name !in internetJsonFieldNames || !seen.add(name)) return null
                when (name) {
                    "v" -> {
                        if (reader.peek() != JsonToken.NUMBER) return null
                        version = reader.nextString()
                    }
                    "relay" -> {
                        if (reader.peek() != JsonToken.STRING) return null
                        relay = reader.nextString()
                    }
                    "room" -> {
                        if (reader.peek() != JsonToken.STRING) return null
                        room = reader.nextString()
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
        if (seen != internetJsonFieldNames || version != "1") return null
        InternetJsonFields(
            relay = relay ?: return null,
            room = room ?: return null,
            session = session ?: return null,
            kind = kind ?: return null,
            data = data ?: return null,
        )
    } catch (_: Exception) {
        null
    }

    private fun parseInternetInvitation(
        sessionId: ByteArray,
        roomId: ByteArray,
        relayOrigin: String,
        encodedInvite: String,
        nowUnixMs: Long,
    ): BootstrapParseResult {
        val parsed = parseInvitation(
            port = 0,
            sessionId = sessionId,
            encodedInvite = encodedInvite,
            nowUnixMs = nowUnixMs,
            host = "",
            carrier = PairingCarrier.INTERNET_WEBRTC,
            relayOrigin = relayOrigin,
            roomId = roomId,
        )
        if (parsed !is BootstrapParseResult.Success) roomId.fill(0)
        return parsed
    }

    private fun parseInternetReconnect(
        sessionId: ByteArray,
        roomId: ByteArray,
        relayOrigin: String,
        encodedDeviceId: String,
    ): BootstrapParseResult {
        val deviceId = decodeHex(encodedDeviceId, deviceIdPattern)
        if (deviceId == null || deviceId.all { it == 0.toByte() }) {
            deviceId?.fill(0)
            sessionId.fill(0)
            roomId.fill(0)
            return malformed()
        }
        return try {
            BootstrapParseResult.Success(
                PairingBootstrap.Reconnect(
                    port = 0,
                    sessionId = sessionId,
                    expectedDeviceId = deviceId,
                    host = "",
                    carrier = PairingCarrier.INTERNET_WEBRTC,
                    relayOrigin = relayOrigin,
                    roomId = roomId,
                ),
            )
        } finally {
            deviceId.fill(0)
        }
    }

    /**
     * The one QR format: `kp2:` + a protobuf PairingOffer, decoded and validated by the shared
     * core. Every LAN endpoint is checked again here as a LAN literal; the ones that fail are
     * dropped, and an offer left with no route at all is malformed.
     */
    private fun parseOffer(
        input: String,
        nowUnixMs: Long,
        allowLocalWsForTests: Boolean,
    ): BootstrapParseResult {
        val offer = try {
            decodePairingOffer(input)
        } catch (_: Exception) {
            android.util.Log.w(LOG_TAG, "phase=offer_parse result=rejected")
            return malformed()
        }
        val sessionId = offer.sessionId
        val roomId = offer.room
        val invitationBytes = offer.invitation
        val deviceId = offer.reconnectDeviceId
        var sessionOwned = false
        try {
            val endpoints = offer.lan.mapNotNull { endpoint ->
                val host = runCatching { InetAddress.getByAddress(endpoint.address).hostAddress }
                    .getOrNull()
                    ?.takeIf { LanAddress.isAllowed(it) }
                host?.let { LanEndpoint(it, endpoint.port.toInt()) }
            }
            val relay = offer.relayOrigin
            if (relay != null && !isValidRelayOrigin(relay, allowLocalWsForTests)) return malformed()
            if (relay != null && roomId == null) return malformed()
            if (endpoints.isEmpty() && relay == null) return malformed()
            if (sessionId.size != 16 || sessionId.all { it == 0.toByte() }) return malformed()
            val carrier = if (endpoints.isEmpty()) PairingCarrier.INTERNET_WEBRTC else PairingCarrier.LAN_WEBRTC
            val first = endpoints.firstOrNull()
            android.util.Log.i(
                LOG_TAG,
                "phase=offer_parse result=ok kind=${if (deviceId != null) "reconnect" else "pair"} " +
                    "lan=${endpoints.size}/${offer.lan.size} " +
                    "ipv4=${endpoints.count { ':' !in it.host }} internet=${relay != null}",
            )
            val result = when {
                invitationBytes != null -> {
                    if (invitationBytes.size > ProtocolLimits.MAX_PAIRING_INVITE_SIZE) return malformed()
                    val invitation = try {
                        PairingInvitation.fromQrBytes(invitationBytes)
                    } catch (_: Exception) {
                        return malformed()
                    }
                    if (nowUnixMs < 0 || invitation.expiresAtUnixMs <= nowUnixMs.toULong()) {
                        invitation.close()
                        return BootstrapParseResult.Failure(BootstrapFailure.EXPIRED)
                    }
                    BootstrapParseResult.Success(
                        PairingBootstrap.Pairing(
                            port = first?.port ?: 0,
                            sessionId = sessionId,
                            invitation = invitation,
                            host = first?.host ?: "",
                            carrier = carrier,
                            relayOrigin = relay,
                            roomId = roomId,
                            lanEndpoints = endpoints,
                        ),
                    )
                }
                deviceId != null -> {
                    if (deviceId.size != 32 || deviceId.all { it == 0.toByte() }) return malformed()
                    BootstrapParseResult.Success(
                        PairingBootstrap.Reconnect(
                            port = first?.port ?: 0,
                            sessionId = sessionId,
                            expectedDeviceId = deviceId,
                            host = first?.host ?: "",
                            carrier = carrier,
                            relayOrigin = relay,
                            roomId = roomId,
                            lanEndpoints = endpoints,
                        ),
                    )
                }
                else -> return malformed()
            }
            // The bootstrap keeps the session id and wipes it when closed.
            sessionOwned = true
            return result
        } finally {
            if (!sessionOwned) sessionId.fill(0)
            roomId?.fill(0)
            invitationBytes?.fill(0)
            deviceId?.fill(0)
        }
    }

    private fun isValidRelayOrigin(value: String, allowLocalWsForTests: Boolean): Boolean {
        return InternetTransportConfig.isValidRelayOrigin(value, allowLocalWsForTests)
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
            if (!LanAddress.isAllowed(fields.host)) return malformed()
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
                    carrier = PairingCarrier.LAN_WEBRTC,
                )
                "reconnect" -> parseReconnect(
                    port = port,
                    sessionId = sessionId,
                    encodedDeviceId = fields.data,
                    host = fields.host,
                    carrier = PairingCarrier.LAN_WEBRTC,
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
        host: String = PairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: PairingCarrier = PairingCarrier.LOOPBACK_TCP,
        relayOrigin: String? = null,
        roomId: ByteArray? = null,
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
                PairingBootstrap.Pairing(port, sessionId, invitation, host, carrier, relayOrigin, roomId),
            )
        } finally {
            inviteBytes.fill(0)
        }
    }

    private fun parseReconnect(
        port: Int,
        sessionId: ByteArray,
        encodedDeviceId: String,
        host: String = PairingBootstrap.DEFAULT_LOOPBACK_HOST,
        carrier: PairingCarrier = PairingCarrier.LOOPBACK_TCP,
        relayOrigin: String? = null,
        roomId: ByteArray? = null,
    ): BootstrapParseResult {
        val deviceId = decodeHex(encodedDeviceId, deviceIdPattern)
        if (deviceId == null || deviceId.all { it == 0.toByte() }) {
            deviceId?.fill(0)
            sessionId.fill(0)
            return malformed()
        }
        return BootstrapParseResult.Success(
            PairingBootstrap.Reconnect(port, sessionId, deviceId, host, carrier, relayOrigin, roomId),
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

    private class InternetJsonFields(
        val relay: String,
        val room: String,
        val session: String,
        val kind: String,
        val data: String,
    )

}
