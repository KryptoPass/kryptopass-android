package org.kryptopass.android.pairing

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
 * are the first of [lanEndpoints]; a `kp1:` offer may list several, tried at once.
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

/**
 * Strict parser for the one QR format, `kp1:`: the invitation or reconnect offer of another
 * device, decoded and validated by the shared core. No other format is accepted.
 */
object PairingBootstrapParser {
    private const val MAX_BOOTSTRAP_CHARS = 4096
    private const val OFFER_PREFIX = "kp1:"
    private const val LOG_TAG = "KryptoPassPairing"

    /** The caller should immediately clear the EditText after parsing this token-bearing input. */
    fun parse(
        input: String,
        nowUnixMs: Long = System.currentTimeMillis(),
        allowLocalWsForTests: Boolean = false,
    ): BootstrapParseResult {
        if (input.length !in 1..MAX_BOOTSTRAP_CHARS || !input.startsWith(OFFER_PREFIX)) {
            return malformed()
        }
        return parseOffer(input, nowUnixMs, allowLocalWsForTests)
    }

    /**
     * The one QR format: `kp1:` + a protobuf PairingOffer, decoded and validated by the shared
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
            // A Desktop in emulator mode offers only its loopback: from the emulator that is
            // 10.0.2.2, over the plain TCP test carrier.
            val emulator = relay == null && endpoints.isNotEmpty() &&
                endpoints.all { it.host == "127.0.0.1" }
            val carrier = when {
                emulator -> PairingCarrier.LOOPBACK_TCP
                endpoints.isEmpty() -> PairingCarrier.INTERNET_WEBRTC
                else -> PairingCarrier.LAN_WEBRTC
            }
            val first = if (emulator) {
                LanEndpoint(PairingBootstrap.DEFAULT_LOOPBACK_HOST, endpoints.first().port)
            } else {
                endpoints.firstOrNull()
            }
            android.util.Log.i(
                LOG_TAG,
                "phase=offer_parse result=ok kind=${if (deviceId != null) "reconnect" else "pair"} " +
                    "lan=${endpoints.size}/${offer.lan.size} " +
                    "ipv4=${endpoints.count { ':' !in it.host }} internet=${relay != null} emulator=$emulator",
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
                            lanEndpoints = if (emulator) emptyList() else endpoints,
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
                            lanEndpoints = if (emulator) emptyList() else endpoints,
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

    private fun malformed() = BootstrapParseResult.Failure(BootstrapFailure.MALFORMED)
}
