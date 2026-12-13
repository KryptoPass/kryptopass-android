package org.kryptopass.android.pairing

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Looper
import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import android.util.Log
import java.io.StringReader
import java.io.StringWriter
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.SocketFactory
import org.kryptopass.core.protocol.Channel
import org.kryptopass.core.protocol.ProtocolLimits
import org.kryptopass.peers.TransportFrame
import org.kryptopass.peers.PairingTransportError
import org.kryptopass.peers.PairingTransportException
import okhttp3.OkHttpClient
import okhttp3.Dns
import okhttp3.Call
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.Logging
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.kryptopass.peers.HostNegotiation
import org.kryptopass.peers.ConnectionInfo
import org.kryptopass.peers.ConnectionRoute
import org.kryptopass.peers.ConnectionFamily
import org.webrtc.RTCStatsCollectorCallback
import org.webrtc.RTCStatsReport
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.kryptopass.core.ffi.CandidateVerdict
import org.kryptopass.core.ffi.classifyCandidate

/**
 * Debug LAN carrier for the pairing engine. A WebRTC connection only transports bytes; it does
 * not authenticate or trust the remote identity. Noise and local approval remain the engine's
 * responsibility.
 */
class WebRtcTransport private constructor(
    context: Context,
    private val host: String,
    private val port: Int,
    sessionId: ByteArray?,
    private val resumeMode: Boolean,
    private val durableLocalDeviceIdHex: String?,
    private val internetRelayOrigin: String? = null,
    private val internetRoomHex: String? = null,
    private val internetLocalDeviceIdHex: String? = null,
    expectedInternetSessionId: ByteArray? = null,
    private val hostNegotiation: HostNegotiation? = null,
) : ConnectableTransport {
    constructor(context: Context, host: String, port: Int, sessionId: ByteArray) :
        this(context, host, port, sessionId, false, null)

    private val applicationContext = context.applicationContext
    private var sessionIdBytes = sessionId?.copyOf() ?: ByteArray(SESSION_ID_SIZE)
    private val closedFlag = AtomicBoolean(false)
    private val connectStarted = AtomicBoolean(false)
    private val stateLock = Object()

    // All state below is guarded by stateLock unless marked volatile.
    @Volatile
    private var closed = false
    private var terminalError: PairingTransportError? = null
    private var okHttpClient: OkHttpClient? = null
    private var turnBrokerCall: Call? = null
    private var internetIceBundle: InternetIceBundle? = null
    @Volatile
    private var internetNetworkCapture: InternetNetworkCapture? = null
    @Volatile
    private var internetNetworkCaptureIsCurrent: (InternetNetworkCapture) -> Boolean = { false }
    @Volatile
    private var lanNetworkCapture: LanNetworkCapture? = null
    @Volatile
    private var lanNetworkCaptureIsCurrent: (LanNetworkCapture) -> Boolean = { false }
    private var observedInfo: ConnectionInfo? = null
    private var observedInfoAt = 0L
    private var statsRequestedAt = 0L
    private var statsPending = false

    override fun connectionInfo(): ConnectionInfo? {
        var query: PeerConnection? = null
        val now = System.nanoTime()
        val cached = synchronized(stateLock) {
            if (closed || !dataChannelOpen) return null
            if ((statsRequestedAt == 0L || now - statsRequestedAt >= 2_000_000_000L) &&
                (!statsPending || now - statsRequestedAt >= 5_000_000_000L)) {
                statsRequestedAt = now
                statsPending = true
                query = peerConnection
            }
            observedInfo.takeIf { now - observedInfoAt < 6_000_000_000L }
        }
        query?.let { connection ->
            try {
                connection.getStats(RTCStatsCollectorCallback { report ->
                    val info = runCatching {
                        val summary = summarizeSelectedInternetPath(report)
                        summary?.let {
                            val stats = report.statsMap
                            val pairId = stats.values.firstOrNull { stat -> stat.type == "transport" }
                                ?.members?.get("selectedCandidatePairId") as? String
                            val pair = pairId?.let(stats::get)?.takeIf { it.type == "candidate-pair" } ?: stats.values.firstOrNull { stat ->
                                stat.type == "candidate-pair" && (stat.members["selected"] == true ||
                                    (stat.members["nominated"] == true && stat.members["state"] == "succeeded"))
                            }
                            val local = (pair?.members?.get("localCandidateId") as? String)?.let(stats::get)
                            val remote = (pair?.members?.get("remoteCandidateId") as? String)?.let(stats::get)
                            val localAddress = local?.members?.get("address") as? String
                            val remoteAddress = remote?.members?.get("address") as? String
                            val remotePort = (remote?.members?.get("port") as? Number)?.toInt()
                            val advertisedRelay = connection.remoteDescription?.description
                                ?.lineSequence()?.filter { line -> line.startsWith("a=candidate:") }
                                ?.take(64)?.any { line ->
                                    val fields = line.removePrefix("a=candidate:").trim().split(Regex("""\s+"""))
                                    fields.size >= 8 && fields[7] == "relay" && fields[4] == remoteAddress &&
                                        fields[5].toIntOrNull() == remotePort
                                } == true
                            val route = when {
                                it.localType == "relay" || it.remoteType == "relay" || advertisedRelay -> ConnectionRoute.TURN
                                it.localType == "host" && it.remoteType == "host" &&
                                    localAddress?.let(LanAddress::isAllowed) == true &&
                                    remoteAddress?.let(LanAddress::isAllowed) == true -> ConnectionRoute.LOCAL
                                else -> ConnectionRoute.DIRECT
                            }
                            val family = when (it.family) {
                                "IPv4" -> ConnectionFamily.IPV4
                                "IPv6" -> ConnectionFamily.IPV6
                                "mixed" -> ConnectionFamily.MIXED
                                else -> ConnectionFamily.UNKNOWN
                            }
                            ConnectionInfo(route, family)
                        }
                    }.getOrNull()
                    synchronized(stateLock) {
                        if (statsRequestedAt == now) {
                            statsPending = false
                            if (!closed && dataChannelOpen && peerConnection === connection) {
                                observedInfo = info
                                observedInfoAt = System.nanoTime()
                            }
                        }
                    }
                })
            } catch (_: Exception) {
                synchronized(stateLock) { if (statsRequestedAt == now) statsPending = false }
            }
        }
        return cached
    }

    private var webSocket: WebSocket? = null
    private var webSocketOpened = false
    private var resumeReadyReceived = false
    private var internetReadyReceived = false
    private val internetExpectedSessionIdBytes = expectedInternetSessionId?.copyOf()
    private val internetMode = internetRelayOrigin != null
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var localOffer: SessionDescription? = null
    private var localDescriptionSet = false
    private var candidateEventCount = 0
    private var offerSent = false
    private var answerReceived = false
    private var remoteAnswer: String? = null
    private var remoteDescriptionSet = false
    private var dataChannelOpen = false
    private var remoteEof = false
    private var sendInProgress = false
    private var stage = WebRtcStage.FACTORY
    private var usableLocalCandidateObserved = false
    private var lastLocalCandidateNanos = 0L
    private var localSrflxCandidateObserved = false
    private var localRelayCandidateObserved = false
    private var turnServersConfigured = false
    private var connectStartedNanos = 0L
    private var localGatheringStartedNanos = 0L
    private var incomingAssembly: IncomingAssembly? = null
    private val incomingFrames = ArrayDeque<TransportFrame>()

    init {
        val roomHex = internetRoomHex
        val localDeviceHex = internetLocalDeviceIdHex
        val expectedInternetSession = internetExpectedSessionIdBytes
        val durableLocalId = durableLocalDeviceIdHex
        val validInternet = internetRelayOrigin != null &&
            InternetTransportConfig.isValidRelayOrigin(internetRelayOrigin) &&
            roomHex != null && INTERNET_ROOM_ID.matches(roomHex) && roomHex.any { it != '0' } &&
            localDeviceHex != null && DURABLE_DEVICE_ID.matches(localDeviceHex) && localDeviceHex.any { it != '0' } &&
            port == 0 && host.isEmpty() && resumeMode &&
            durableLocalDeviceIdHex == null &&
            (expectedInternetSession?.let { bytes ->
                bytes.size == SESSION_ID_SIZE && bytes.any { byte: Byte -> byte != 0.toByte() }
            } != false)
        val validLan = internetRelayOrigin == null && internetRoomHex == null && internetLocalDeviceIdHex == null &&
            internetExpectedSessionIdBytes == null && port in 1..65535 && LanAddress.isAllowed(host) &&
            (!resumeMode && (sessionIdBytes.size == SESSION_ID_SIZE && sessionIdBytes.any { it != 0.toByte() }) ||
                (resumeMode && sessionId == null)) &&
            // Only a resume session may carry the durable local DeviceId.
            (resumeMode || durableLocalDeviceIdHex == null) &&
            (durableLocalId == null || DURABLE_DEVICE_ID.matches(durableLocalId) &&
                durableLocalId != "0".repeat(64))
        // The answering side: the guest already reached us (LAN listener or relay room), so there
        // is no address to dial and the session id comes from the pairing or resume exchange.
        val validHost = hostNegotiation != null && host.isEmpty() && port == 0 && !resumeMode &&
            sessionId == null && durableLocalDeviceIdHex == null && internetRoomHex == null &&
            internetLocalDeviceIdHex == null && internetExpectedSessionIdBytes == null &&
            (internetRelayOrigin == null || InternetTransportConfig.isValidRelayOrigin(internetRelayOrigin))
        if (!validInternet && !validLan && !validHost) {
            sessionIdBytes.fill(0)
            internetExpectedSessionIdBytes?.fill(0)
            throw IllegalArgumentException("Invalid LAN transport parameters")
        }
    }

    /**
     * Connects to the peer's literal LAN address, negotiates a complete ICE offer/answer, and
     * returns only after the reliable data channel is open. Must be called off the main thread.
     */
    override fun connect() = connect(CONNECT_TIMEOUT_MS)

    private fun ensureInternetPolicyCurrent() {
        ensureNetworkPolicyCurrent()
    }

    /** Bind an Internet transport to the effective app-default Network before any network I/O. */
    internal fun configureNetworkPolicy(
        capture: InternetNetworkCapture,
        isCurrent: (InternetNetworkCapture) -> Boolean,
    ) {
        synchronized(stateLock) {
            if (!internetMode || connectStarted.get() || closed) {
                throw transportFailure(PairingTransportError.CLOSED)
            }
            internetNetworkCapture = capture
            internetNetworkCaptureIsCurrent = isCurrent
        }
        ensureNetworkPolicyCurrent()
    }

    /** LAN discovery and direct sockets are separately authorized and generation-bound. */
    internal fun configureLanNetworkPolicy(
        capture: LanNetworkCapture,
        isCurrent: (LanNetworkCapture) -> Boolean,
    ) {
        synchronized(stateLock) {
            if (internetMode || connectStarted.get() || closed) {
                throw transportFailure(PairingTransportError.CLOSED)
            }
            lanNetworkCapture = capture
            lanNetworkCaptureIsCurrent = isCurrent
        }
        ensureNetworkPolicyCurrent()
    }

    internal fun networkPolicyCapture(): InternetNetworkCapture? = internetNetworkCapture

    internal fun isNetworkPolicyCurrent(): Boolean = runCatching {
        ensureNetworkPolicyCurrent()
        true
    }.getOrDefault(false)

    private fun ensureNetworkPolicyCurrent() {
        if (internetMode) {
            val capture = internetNetworkCapture ?: throw transportFailure(PairingTransportError.CANCELLED)
            if (!internetNetworkCaptureIsCurrent(capture)) {
                throw transportFailure(PairingTransportError.CANCELLED)
            }
        } else if (lanNetworkCapture != null) {
            val capture = checkNotNull(lanNetworkCapture)
            if (!lanNetworkCaptureIsCurrent(capture)) {
                throw transportFailure(PairingTransportError.CANCELLED)
            }
            if (capture.targetHost != null && capture.targetHost != host) {
                throw transportFailure(PairingTransportError.CANCELLED)
            }
        } else {
            // LAN signaling and the direct socket need an explicit process-owned generation too.
            throw transportFailure(PairingTransportError.CANCELLED)
        }
    }

    /** Connects within a caller-owned monotonic deadline. */
    fun connect(timeoutMillis: Long) {
        requireWorkerThread()
        if (timeoutMillis <= 0L) throw transportFailure(PairingTransportError.TIMEOUT)
        synchronized(stateLock) {
            throwIfTerminatedLocked()
            if (!connectStarted.compareAndSet(false, true)) {
                if (dataChannelOpen) return
                throw transportFailure(PairingTransportError.CLOSED)
            }
        }

        val connectionDeadline = deadlineAfter(minOf(timeoutMillis, CONNECT_TIMEOUT_MS))
        synchronized(stateLock) { connectStartedNanos = System.nanoTime() }
        try {
            if (hostNegotiation != null) {
                answerOffer(hostNegotiation, connectionDeadline)
                return
            }
            ensureInternetPolicyCurrent()
            setStage(WebRtcStage.FACTORY)
            createPeerConnection()
            ensureInternetPolicyCurrent()
            // Gather while the signaling rendezvous runs; the offer itself still waits
            // for READY/RESUME, so overlapping only removes gathering from the critical path.
            setStage(WebRtcStage.LOCAL_OFFER)
            startLocalOffer(connectionDeadline)
            ensureInternetPolicyCurrent()
            setStage(WebRtcStage.WEBSOCKET)
            val client = createOkHttpClient()
            installClient(client)
            val request = Request.Builder().url(signalingUrl()).build()
            val socket = client.newWebSocket(request, signalingListener)
            if (!installWebSocket(socket)) {
                socket.cancel()
                throw currentFailure()
            }
            awaitState(minOf(connectionDeadline, deadlineAfter(WEBSOCKET_TIMEOUT_MS))) {
                webSocketOpened
            }

            if (internetMode) {
                setStage(WebRtcStage.RESUME_READY)
                awaitState(connectionDeadline) { internetReadyReceived }
                val socket = synchronized(stateLock) {
                    throwIfTerminatedLocked()
                    webSocket ?: throw transportFailure(PairingTransportError.CLOSED)
                }
                if (!socket.send(encodeInternetRequest(checkNotNull(internetLocalDeviceIdHex)))) {
                    throw transportFailure(PairingTransportError.IO)
                }
                awaitState(connectionDeadline) { resumeReadyReceived }
            } else if (resumeMode) {
                setStage(WebRtcStage.RESUME_READY)
                awaitState(connectionDeadline) { resumeReadyReceived }
            }

            setStage(WebRtcStage.LOCAL_ICE)
            val offer = awaitGatheredOffer(connectionDeadline)
            ensureInternetPolicyCurrent()
            val offerSdp = sanitizeLocalOfferSdp(offer.description)
                ?: throw transportFailure(PairingTransportError.IO)
            ensureInternetPolicyCurrent()
            Log.i(LOG_TAG, "WebRTC offer ready ${candidateTypeSummary(offerSdp)}")
            val offerJson = encodeSignal("offer", offerSdp)
            synchronized(stateLock) {
                throwIfTerminatedLocked()
                offerSent = true
            }
            val openSocket = synchronized(stateLock) {
                throwIfTerminatedLocked()
                webSocket ?: throw transportFailure(PairingTransportError.CLOSED)
            }
            if (!openSocket.send(offerJson)) throw transportFailure(PairingTransportError.IO)

            setStage(WebRtcStage.REMOTE_ANSWER)
            awaitState(connectionDeadline) { answerReceived }
            val answerSdp = synchronized(stateLock) {
                throwIfTerminatedLocked()
                remoteAnswer ?: throw transportFailure(PairingTransportError.IO)
            }
            if (!isSafeDataOnlySdp(answerSdp)) throw transportFailure(PairingTransportError.IO)
            Log.i(LOG_TAG, "WebRTC answer received ${candidateTypeSummary(answerSdp)}")
            applyRemoteAnswer(answerSdp, connectionDeadline)

            setStage(WebRtcStage.DATA_CHANNEL)
            awaitState(connectionDeadline) { dataChannelOpen }
            setStage(WebRtcStage.OPEN)
            closeSignalingAfterDataChannelOpen()
            synchronized(stateLock) { throwIfTerminatedLocked() }
            if (internetMode) logSelectedInternetIcePath()
        } catch (error: PairingTransportException) {
            terminate(error.error)
            throw error
        } catch (failure: LinkageError) {
            logSetupFailure(failure)
            terminate(PairingTransportError.IO)
            throw transportFailure(PairingTransportError.IO)
        } catch (failure: Exception) {
            logSetupFailure(failure)
            val error = currentFailureCode() ?: PairingTransportError.IO
            terminate(error)
            throw transportFailure(error)
        }
    }

    /** Sends one complete lane/length/offset-framed message with a bounded reliable queue. */
    override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
        requireWorkerThread()
        ensureNetworkPolicyCurrent()
        if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw transportFailure(PairingTransportError.FRAME_TOO_LARGE)
        }
        if (timeoutMillis <= 0L) throw transportFailure(PairingTransportError.TIMEOUT)
        val timeout = minOf(timeoutMillis, SEND_TIMEOUT_MS)
        val deadline = deadlineAfter(timeout)
        val payload = frame.copyOf()
        var sentFragments = 0
        var sendSlotAcquired = false
        try {
            acquireSendSlot(deadline)
            sendSlotAcquired = true
            var offset = 0
            while (offset < payload.size) {
                val chunkLength = minOf(MAX_CHUNK_SIZE, payload.size - offset)
                val wireMessage = ByteArray(FRAME_HEADER_SIZE + chunkLength)
                try {
                    ByteBuffer.wrap(wireMessage).order(ByteOrder.BIG_ENDIAN).apply {
                        put(if (channel == Channel.CONTROL) CONTROL_LANE else DATA_LANE)
                        putInt(payload.size)
                        putInt(offset)
                        put(payload, offset, chunkLength)
                    }

                    awaitState(deadline) {
                        val current = dataChannel
                        dataChannelOpen && current != null &&
                            current.bufferedAmount() <= MAX_BUFFERED_AMOUNT - wireMessage.size
                    }
                    val current = synchronized(stateLock) {
                        throwIfTerminatedLocked()
                        dataChannel ?: throw transportFailure(PairingTransportError.CLOSED)
                    }
                    if (!current.send(DataChannel.Buffer(ByteBuffer.wrap(wireMessage), true))) {
                        throw transportFailure(PairingTransportError.IO)
                    }
                    sentFragments += 1
                    offset += chunkLength
                } finally {
                    wireMessage.fill(0)
                }
            }
        } catch (error: PairingTransportException) {
            if (sentFragments > 0 || error.error == PairingTransportError.IO) {
                terminate(error.error)
            }
            throw error
        } catch (_: Exception) {
            terminate(PairingTransportError.IO)
            throw transportFailure(PairingTransportError.IO)
        } finally {
            if (sendSlotAcquired) releaseSendSlot()
            payload.fill(0)
        }
    }

    /** Returns the next complete frame, or null when this receive call expires. */
    override fun receive(timeoutMillis: Long): TransportFrame? {
        requireWorkerThread()
        ensureNetworkPolicyCurrent()
        synchronized(stateLock) {
            if (incomingFrames.isNotEmpty()) return incomingFrames.removeFirst()
            throwIfTerminatedLocked()
            if (!dataChannelOpen) throw transportFailure(PairingTransportError.CLOSED)
            if (timeoutMillis <= 0L) return null
            val deadline = deadlineAfter(timeoutMillis)
            while (incomingFrames.isEmpty()) {
                if (remoteEof) throw transportFailure(PairingTransportError.CLOSED)
                throwIfTerminatedLocked()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return null
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingTransportError.CANCELLED)
                }
            }
            if (remoteEof) {
                if (incomingFrames.isEmpty()) throw transportFailure(PairingTransportError.CLOSED)
            } else {
                throwIfTerminatedLocked()
            }
            return incomingFrames.removeFirst()
        }
    }

    /** Cancels the carrier and wakes blocked operations without waiting for native cleanup. */
    override fun cancel() = terminate(PairingTransportError.CANCELLED)

    /** Closes the carrier and wakes blocked operations without waiting for native cleanup. */
    override fun close() = terminate(PairingTransportError.CLOSED)

    /** Installs one local TURN bundle before connect; it never accepts data from a QR or peer. */
    internal fun setInternetIce(bundle: InternetIceBundle) {
        synchronized(stateLock) {
            throwIfTerminatedLocked()
            if (!internetMode || connectStarted.get() || internetIceBundle != null ||
                (bundle.relayOnly && bundle.turnServerCount == 0)
            ) {
                throw transportFailure(PairingTransportError.IO)
            }
            internetIceBundle = bundle
        }
        when (bundle.brokerState) {
            InternetIceBundle.BrokerState.AVAILABLE -> Log.i(
                LOG_TAG,
                "Internet ICE broker configured turnServers=${bundle.turnServerCount} relayOnly=${bundle.relayOnly}",
            )
            InternetIceBundle.BrokerState.UNAVAILABLE ->
                Log.w(LOG_TAG, if (bundle.relayOnly) "Internet TURN unavailable; blocked" else "Internet TURN unavailable; using system route")
        }
    }

    /** Active broker calls share the transport cancellation lifecycle. */
    internal fun registerTurnBrokerCall(call: Call?) {
        val cancelImmediately = synchronized(stateLock) {
            if (call == null) {
                turnBrokerCall = null
                false
            } else if (closed || connectStarted.get()) {
                true
            } else {
                turnBrokerCall = call
                false
            }
        }
        if (cancelImmediately) call?.cancel()
    }

    internal fun reportInternetTurnFailure(configurationInvalid: Boolean, relayOnly: Boolean): PairingTransportException {
        val message = when {
            configurationInvalid -> "Internet TURN broker configuration invalid"
            relayOnly -> "Internet TURN required; credentials unavailable"
            else -> "Internet TURN unavailable; using STUN/direct"
        }
        Log.w(LOG_TAG, message)
        return transportFailure(PairingTransportError.IO)
    }

    internal fun internetIceMetadataForTests(): InternetIceMetadata = synchronized(stateLock) {
        val bundle = internetIceBundle
        InternetIceMetadata(
            brokerConfigured = bundle != null,
            brokerAvailable = bundle?.brokerState == InternetIceBundle.BrokerState.AVAILABLE,
            relayOnly = bundle?.relayOnly == true,
            turnServerCount = bundle?.turnServerCount ?: InternetTransportConfig.manualTurnServerCount(),
        )
    }

    /** Returns the WebSocket-ready session id after resume transport negotiation completes. */
    fun copyNegotiatedSessionId(): ByteArray = synchronized(stateLock) {
        throwIfTerminatedLocked()
        if (!connectStarted.get() || !dataChannelOpen || (resumeMode && !resumeReadyReceived) ||
            sessionIdBytes.size != SESSION_ID_SIZE || sessionIdBytes.all { it == 0.toByte() }
        ) {
            throw transportFailure(PairingTransportError.CLOSED)
        }
        sessionIdBytes.copyOf()
    }

    override fun toString(): String = "WebRtcTransport([redacted])"

    private fun createPeerConnection() {
        ensureInternetPolicyCurrent()
        val selectedIceBundle = synchronized(stateLock) { internetIceBundle }
        val capture = internetNetworkCapture
        val relayOnly = capture?.relayOnly == true || selectedIceBundle?.relayOnly == true
        // Under a VPN that leaves the LAN out of its routes, binding sockets to the Wi-Fi network
        // is forbidden (EPERM). Without the network monitor WebRTC binds to the interface address
        // only, and the system sends the packets over the LAN as it does for the signaling socket.
        val unboundLanSockets = !internetMode && lanNetworkCapture?.socketNetwork != null
        if (unboundLanSockets) Log.i(LOG_TAG, "WebRTC LAN under VPN: network monitor off")
        val factory = createFactory(
            applicationContext,
            if (internetMode) checkNotNull(capture).networkIgnoreMask
            else checkNotNull(lanNetworkCapture).networkIgnoreMask,
            disableNetworkMonitor = unboundLanSockets,
        )
        if (!installFactory(factory)) {
            runCatching { factory.dispose() }
            throw currentFailure()
        }

        val configuration = PeerConnection.RTCConfiguration(emptyList()).apply {
            iceServers = if (internetMode) {
                InternetTransportConfig.iceServers(selectedIceBundle, relayOnly)
            } else {
                emptyList()
            }
            iceTransportsType = if (relayOnly) {
                PeerConnection.IceTransportsType.RELAY
            } else {
                PeerConnection.IceTransportsType.ALL
            }
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            iceCandidatePoolSize = 0
        }
        val turnConfigured = configuration.iceServers.any { server ->
            server.urls.any { url -> url.startsWith("turn:", ignoreCase = true) || url.startsWith("turns:", ignoreCase = true) }
        }
        synchronized(stateLock) { turnServersConfigured = turnConfigured }
        setStage(WebRtcStage.PEER_CONNECTION)
        val peer = factory.createPeerConnection(configuration, MediaConstraints(), peerObserver)
            ?: throw transportFailure(PairingTransportError.IO)
        if (!installPeerConnection(peer)) {
            disposePeer(peer)
            throw currentFailure()
        }

        // As host the guest creates the channel and it arrives through onDataChannel.
        if (hostNegotiation != null) return
        val init = DataChannel.Init().apply {
            ordered = true
            maxRetransmits = -1
            maxRetransmitTimeMs = -1
            protocol = ""
            negotiated = false
        }
        setStage(WebRtcStage.DATA_CHANNEL_CREATE)
        val channel = peer.createDataChannel(DATA_CHANNEL_LABEL, init)
            ?: throw transportFailure(PairingTransportError.IO)
        channel.registerObserver(newDataChannelObserver(channel))
        if (!installDataChannel(channel)) {
            disposeDataChannel(channel)
            throw currentFailure()
        }
    }

    /** The host's side of [connect]: the guest offers and opens the channel, this device answers. */
    private fun answerOffer(negotiation: HostNegotiation, connectionDeadline: Long) {
        fun remaining() = ((connectionDeadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
        ensureInternetPolicyCurrent()
        setStage(WebRtcStage.FACTORY)
        createPeerConnection()
        setStage(WebRtcStage.REMOTE_OFFER)
        val offer = negotiation.receiveOffer(remaining())
        if (!isSafeDataOnlySdp(offer)) throw transportFailure(PairingTransportError.IO)
        Log.i(LOG_TAG, "WebRTC offer received ${candidateTypeSummary(offer)}")
        applyRemoteDescription(SessionDescription.Type.OFFER, offer, connectionDeadline)
        ensureInternetPolicyCurrent()
        setStage(WebRtcStage.LOCAL_OFFER)
        startLocalAnswer(connectionDeadline)
        setStage(WebRtcStage.LOCAL_ICE)
        val answer = awaitGatheredOffer(connectionDeadline)
        ensureInternetPolicyCurrent()
        val answerSdp = sanitizeLocalOfferSdp(answer.description)
            ?: throw transportFailure(PairingTransportError.IO)
        Log.i(LOG_TAG, "WebRTC answer ready ${candidateTypeSummary(answerSdp)}")
        negotiation.sendAnswer(answerSdp)
        setStage(WebRtcStage.DATA_CHANNEL)
        awaitState(connectionDeadline) { dataChannelOpen }
        setStage(WebRtcStage.OPEN)
        negotiation.close()
        synchronized(stateLock) { throwIfTerminatedLocked() }
    }

    /** Creates and applies the local offer so ICE gathering starts; the SDP is read later. */
    private fun startLocalOffer(connectionDeadline: Long) = startLocalDescription(connectionDeadline) { peer, observer ->
        peer.createOffer(observer, MediaConstraints())
    }

    private fun startLocalAnswer(connectionDeadline: Long) = startLocalDescription(connectionDeadline) { peer, observer ->
        peer.createAnswer(observer, MediaConstraints())
    }

    private fun startLocalDescription(connectionDeadline: Long, create: (PeerConnection, SdpObserver) -> Unit) {
        val peer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            peerConnection ?: throw transportFailure(PairingTransportError.CLOSED)
        }
        create(
            peer,
            object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription) {
                    synchronized(stateLock) {
                        if (!closed) {
                            localOffer = description
                            stateLock.notifyAll()
                        }
                    }
                }

                override fun onSetSuccess() = Unit

                override fun onCreateFailure(error: String) = terminate(PairingTransportError.IO)

                override fun onSetFailure(error: String) = terminate(PairingTransportError.IO)
            },
        )
        awaitState(connectionDeadline) { localOffer != null }
        val offer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            localOffer ?: throw transportFailure(PairingTransportError.IO)
        }

        synchronized(stateLock) { localGatheringStartedNanos = System.nanoTime() }
        peer.setLocalDescription(
            object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription) = Unit

                override fun onSetSuccess() {
                    synchronized(stateLock) {
                        if (!closed) {
                            localDescriptionSet = true
                            stateLock.notifyAll()
                        }
                    }
                }

                override fun onCreateFailure(error: String) = terminate(PairingTransportError.IO)

                override fun onSetFailure(error: String) = terminate(PairingTransportError.IO)
            },
            offer,
        )
    }

    /**
     * Returns a complete candidate snapshot for the offer (no Trickle ICE yet). Deadlines run
     * from the start of gathering, which overlaps the signaling rendezvous.
     */
    private fun awaitGatheredOffer(connectionDeadline: Long): SessionDescription {
        val peer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            peerConnection ?: throw transportFailure(PairingTransportError.CLOSED)
        }
        val gatheringStarted = synchronized(stateLock) { localGatheringStartedNanos }
        val gatheringDeadline = minOf(connectionDeadline, nanosAfter(gatheringStarted, ICE_GATHER_TIMEOUT_MS))
        // Android's network monitor starts asynchronously. COMPLETE can arrive while it
        // has only loopback; wait for a usable LAN candidate, including late interfaces.
        awaitState(gatheringDeadline) { localDescriptionSet && usableLocalCandidateObserved }
        // A quiet period alone can snapshot before the STUN/TURN replies that make an
        // Internet path possible, so wait (bounded) for the candidate type that matters.
        val reachableWaitMillis = reachableCandidateWaitMillis()
        val waitForRelay = synchronized(stateLock) { turnServersConfigured }
        val gatherReason = when {
            reachableWaitMillis == 0L -> "usable"
            awaitStateUntil(minOf(gatheringDeadline, nanosAfter(gatheringStarted, reachableWaitMillis))) {
                if (waitForRelay) localRelayCandidateObserved else localSrflxCandidateObserved
            } -> if (waitForRelay) "relay_ready" else "srflx_ready"
            else -> "deadline"
        }
        synchronized(stateLock) {
            while (true) {
                throwIfTerminatedLocked()
                val now = System.nanoTime()
                val settleUntil = minOf(gatheringDeadline, lastLocalCandidateNanos + 250_000_000L)
                if (now >= settleUntil) break
                try { waitNanos(stateLock, settleUntil - now) }
                catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingTransportError.CANCELLED)
                }
            }
        }
        // Native getters can invoke the signaling thread; never call one while holding
        // the observer lock, because that thread also delivers candidate callbacks.
        val gathered = peer.localDescription ?: throw transportFailure(PairingTransportError.IO)
        Log.i(LOG_TAG, "WebRTC offer gathered reason=$gatherReason elapsedMs=${elapsedSinceConnectMillis()}")
        // connect() filters unsupported local interfaces before applying strict SDP validation.
        return gathered
    }

    /** Zero when the first usable candidate already suffices (LAN, or relay-only filtering). */
    private fun reachableCandidateWaitMillis(): Long = when {
        !internetMode || isRelayOnlyPolicyActive() -> 0L
        synchronized(stateLock) { turnServersConfigured } -> TURN_CANDIDATE_WAIT_MS
        else -> STUN_CANDIDATE_WAIT_MS
    }

    private fun applyRemoteAnswer(sdp: String, connectionDeadline: Long) =
        applyRemoteDescription(SessionDescription.Type.ANSWER, sdp, connectionDeadline)

    private fun applyRemoteDescription(type: SessionDescription.Type, sdp: String, connectionDeadline: Long) {
        val peer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            peerConnection ?: throw transportFailure(PairingTransportError.CLOSED)
        }
        peer.setRemoteDescription(
            object : SdpObserver {
                override fun onCreateSuccess(description: SessionDescription) = Unit

                override fun onSetSuccess() {
                    synchronized(stateLock) {
                        if (!closed) {
                            remoteDescriptionSet = true
                            remoteAnswer = null
                            stateLock.notifyAll()
                        }
                    }
                }

                override fun onCreateFailure(error: String) = terminate(PairingTransportError.IO)

                override fun onSetFailure(error: String) {
                    if (internetMode) Log.w(LOG_TAG, "Internet RTC setRemoteDescription failure")
                    terminate(PairingTransportError.IO)
                }
            },
            SessionDescription(type, sdp),
        )
        awaitState(connectionDeadline) { remoteDescriptionSet }
    }

    private fun createOkHttpClient(): OkHttpClient {
        ensureNetworkPolicyCurrent()
        val capture = internetNetworkCapture
        val route = if (internetMode) capture?.network ?: throw transportFailure(PairingTransportError.IO) else null
        val socketFactory = if (internetMode) checkNotNull(route).socketFactory
        else lanSocketFactory(applicationContext, host, checkNotNull(lanNetworkCapture))
        return OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .dns(if (route == null) Dns.SYSTEM else Dns { hostname ->
                ensureNetworkPolicyCurrent()
                val addresses = route.getAllByName(hostname).toList()
                ensureNetworkPolicyCurrent()
                addresses
            })
            .socketFactory(
                BoundedSocketFactory(
                    socketFactory,
                    MAX_SIGNAL_SOCKET_BYTES,
                    ::ensureNetworkPolicyCurrent,
                ),
            )
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            // OkHttp negotiates permessage-deflate by default. Strip the extension from both
            // sides of the upgrade so a hostile peer cannot expand a tiny frame before our
            // bounded input stream and JSON checks see it.
            // Network interceptors are skipped for WebSocket upgrades in OkHttp.
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .removeHeader("Sec-WebSocket-Extensions")
                    .build()
                chain.proceed(request).newBuilder()
                    .removeHeader("Sec-WebSocket-Extensions")
                    .build()
            }
            .connectTimeout(WEBSOCKET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(0L, TimeUnit.MILLISECONDS)
            .writeTimeout(WEBSOCKET_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun signalingUrl(): String {
        if (internetMode) {
            val origin = checkNotNull(internetRelayOrigin).trimEnd('/')
            return "$origin$INTERNET_SIGNALING_PATH_PREFIX${checkNotNull(internetRoomHex)}/join"
        }
        if (resumeMode) {
            val urlHost = if (host.indexOf(':') >= 0) "[$host]" else host
            val resumePath = durableLocalDeviceIdHex?.let { "$RESUME_SIGNALING_PATH/$it" }
                ?: RESUME_SIGNALING_PATH
            return "ws://$urlHost:$port$resumePath"
        }
        val sessionHex = synchronized(stateLock) {
            throwIfTerminatedLocked()
            buildString(sessionIdBytes.size * 2) {
                sessionIdBytes.forEach { byte ->
                    val value = byte.toInt() and 0xff
                    append(HEX[value ushr 4])
                    append(HEX[value and 0x0f])
                }
            }
        }
        val urlHost = if (host.indexOf(':') >= 0) "[$host]" else host
        return "ws://$urlHost:$port$SIGNALING_PATH_PREFIX$sessionHex"
    }

    /** Prefer the Wi-Fi/Ethernet network that owns a matching private LAN route. */
    private fun lanSocketFactory(
        context: Context,
        literalHost: String,
        capture: LanNetworkCapture,
    ): SocketFactory {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: throw java.io.IOException("LAN network inventory unavailable")
        if (capture.targetHost != null && capture.targetHost != literalHost) {
            throw java.io.IOException("LAN target changed")
        }
        val destination = try {
            // literalHost has already passed the strict IPv4/IPv6 allowlist; this cannot perform DNS.
            InetAddress.getByName(literalHost)
        } catch (_: Exception) {
            throw java.io.IOException("LAN destination unavailable")
        }
        val selected = capture.network
        val capabilities = try { manager.getNetworkCapabilities(selected) } catch (_: Exception) { null }
            ?: throw java.io.IOException("LAN network inventory unavailable")
        if (capture.allowPhysicalNetworkException &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        ) throw java.io.IOException("LAN exception route unavailable")
        val properties = try { manager.getLinkProperties(selected) } catch (_: Exception) { null }
            ?: throw java.io.IOException("LAN route unavailable")
        if (!LanRouteReachability.matches(properties.routes.map { it.destination }, destination)) {
            throw java.io.IOException("LAN destination is outside the captured network")
        }
        return try { (capture.socketNetwork ?: selected).socketFactory } catch (_: Exception) {
            throw java.io.IOException("LAN socket binding unavailable")
        }
    }

    private fun encodeSignal(type: String, sdp: String): String {
        val output = StringWriter()
        val writer = JsonWriter(output)
        writer.isLenient = false
        writer.beginObject()
            .name("v").value(1)
            .name("type").value(type)
            .name("sdp").value(sdp)
            .endObject()
        writer.close()
        val json = output.toString()
        if (strictUtf8Length(json, MAX_SIGNAL_BYTES) == null) {
            throw transportFailure(PairingTransportError.IO)
        }
        return json
    }

    private fun encodeInternetRequest(deviceIdHex: String): String {
        if (!DURABLE_DEVICE_ID.matches(deviceIdHex) || deviceIdHex.all { it == '0' }) {
            throw transportFailure(PairingTransportError.IO)
        }
        val output = StringWriter()
        JsonWriter(output).use { writer ->
            writer.isLenient = false
            writer.beginObject()
                .name("v").value(1)
                .name("type").value("request")
                .name("device").value(deviceIdHex)
                .endObject()
        }
        return output.toString().also {
            if (strictUtf8Length(it, MAX_READY_SIGNAL_BYTES) == null) {
                throw transportFailure(PairingTransportError.IO)
            }
        }
    }

    private fun parseAnswerSignal(text: String): String? {
        if (strictUtf8Length(text, MAX_SIGNAL_BYTES) == null) return null

        return try {
            var version: String? = null
            var type: String? = null
            var sdp: String? = null
            val names = HashSet<String>(3)
            JsonReader(StringReader(text)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!names.add(name)) return null
                    when (name) {
                        "v" -> {
                            if (reader.peek() != JsonToken.NUMBER) return null
                            version = reader.nextString()
                        }
                        "type" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            type = reader.nextString()
                        }
                        "sdp" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            sdp = reader.nextString()
                        }
                        else -> return null
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return null
            }
            if (names != SIGNAL_FIELDS || version != "1" || type != "answer") return null
            sdp
        } catch (_: Exception) {
            null
        }
    }

    /** Parses the server's first resume frame before any SDP is exchanged. */
    private fun parseResumeReadySignal(text: String): ByteArray? {
        if (text.length > MAX_RESUME_READY_CHARS || strictUtf8Length(text, MAX_RESUME_READY_BYTES) == null) {
            return null
        }
        return try {
            var version: String? = null
            var type: String? = null
            var session: String? = null
            val names = HashSet<String>(3)
            JsonReader(StringReader(text)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!names.add(name)) return null
                    when (name) {
                        "v" -> {
                            if (reader.peek() != JsonToken.NUMBER) return null
                            version = reader.nextString()
                        }
                        "type" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            type = reader.nextString()
                        }
                        "session" -> {
                            if (reader.peek() != JsonToken.STRING) return null
                            session = reader.nextString()
                        }
                        else -> return null
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return null
            }
            if (names != RESUME_READY_FIELDS || version != "1" || type != "resume") return null
            val encodedSession = session ?: return null
            if (!LOWER_HEX_SESSION.matches(encodedSession)) return null
            val bytes = ByteArray(SESSION_ID_SIZE)
            for (index in bytes.indices) {
                val high = encodedSession[index * 2].digitToIntOrNull(16) ?: return null
                val low = encodedSession[index * 2 + 1].digitToIntOrNull(16) ?: return null
                bytes[index] = ((high shl 4) or low).toByte()
            }
            if (bytes.all { it == 0.toByte() }) {
                bytes.fill(0)
                null
            } else {
                bytes
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseInternetReadySignal(text: String): Boolean {
        if (text.length > MAX_READY_SIGNAL_CHARS || strictUtf8Length(text, MAX_READY_SIGNAL_BYTES) == null) return false
        return try {
            var version: String? = null
            var type: String? = null
            val names = HashSet<String>(2)
            JsonReader(StringReader(text)).use { reader ->
                reader.isLenient = false
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (!names.add(name)) return false
                    when (name) {
                        "v" -> {
                            if (reader.peek() != JsonToken.NUMBER) return false
                            version = reader.nextString()
                        }
                        "type" -> {
                            if (reader.peek() != JsonToken.STRING) return false
                            type = reader.nextString()
                        }
                        else -> return false
                    }
                }
                reader.endObject()
                if (reader.peek() != JsonToken.END_DOCUMENT) return false
            }
            names == READY_SIGNAL_FIELDS && version == "1" && type == "ready"
        } catch (_: Exception) {
            false
        }
    }

    /** Strict, bounded validation of data-only SDP and each candidate allowed by its transport. */
    private fun isSafeDataOnlySdp(sdp: String): Boolean {
        val lines = splitSdpLines(sdp) ?: return false
        val mediaLines = lines.filter { it.startsWith("m=") }
        if (mediaLines.size != 1 || !isDataChannelMediaLine(mediaLines.single())) return false

        var candidateCount = 0
        for (line in lines) {
            val lower = line.lowercase(Locale.ROOT)
            if (lower.contains("stun:") || lower.contains("turn:") ||
                lower.startsWith("a=ice-server:") || lower.startsWith("a=remote-candidates:")
            ) {
                return false
            }
            if (line.startsWith("a=candidate:")) {
                candidateCount += 1
                if (candidateCount > MAX_CANDIDATES || !isAllowedCandidate(line)) return false
            } else if (line.startsWith("a=candidate")) {
                return false
            }
        }
        return candidateCount in 1..MAX_CANDIDATES
    }

    private fun hasInternetCandidatePolicyViolation(sdp: String): Boolean {
        val lines = splitSdpLines(sdp) ?: return false
        var candidateCount = 0
        for (line in lines) {
            if (line.startsWith("a=candidate:")) {
                candidateCount += 1
                if (candidateCount > MAX_CANDIDATES || !isAllowedCandidate(line)) return true
            } else if (line.startsWith("a=candidate")) {
                return true
            }
        }
        return false
    }

    /** Filters unsafe local interfaces before sending the offer; remote answers remain strict. */
    private fun sanitizeLocalOfferSdp(sdp: String): String? {
        val lines = splitSdpLines(sdp) ?: return null
        val mediaLines = lines.filter { it.startsWith("m=") }
        if (mediaLines.size != 1 || !isDataChannelMediaLine(mediaLines.single())) return null
        val relayOnly = internetNetworkCapture?.relayOnly == true || synchronized(stateLock) {
            internetIceBundle?.relayOnly == true
        }
        val vpnAddresses = if (internetMode) internetNetworkCapture?.vpnAddresses else null

        val safeLines = ArrayList<String>(lines.size)
        var candidateCount = 0
        var originCount = 0
        for (line in lines) {
            when {
                internetMode && line.startsWith("o=") -> {
                    originCount += 1
                    if (originCount != 1) return null
                    safeLines += normalizeInternetOfferOrigin(line) ?: return null
                }
                internetMode && line.startsWith("c=") -> {
                    safeLines += normalizeInternetOfferConnection(line) ?: return null
                }
                line.startsWith("a=candidate:") -> {
                    when (classifyCandidate(line, vpnAddresses?.map { it.address })) {
                        CandidateVerdict.OFF_VPN_INTERFACE -> {
                            // WebRTC gathered on another interface despite the VPN-only mask:
                            // sending anything would risk the real address, so fail closed.
                            android.util.Log.w("KryptoPassLan", "WebRTC candidate outside the VPN; offer refused")
                            return null
                        }
                        CandidateVerdict.UNVERIFIABLE -> continue
                        CandidateVerdict.OK -> Unit
                    }
                    val safeCandidate = InternetSdpPrivacy.sanitizeCandidateLine(
                        line,
                        relayOnly,
                        ::isAllowedCandidate,
                    )
                    if (safeCandidate != null) {
                        candidateCount += 1
                        if (candidateCount > MAX_CANDIDATES) return null
                        safeLines += safeCandidate
                    }
                }
                line.startsWith("a=candidate") -> Unit
                else -> safeLines += line
            }
        }
        if (internetMode && originCount != 1) return null
        if (candidateCount == 0) return null
        val sanitized = safeLines.joinToString(separator = "\r\n", postfix = "\r\n")
        return sanitized.takeIf(::isSafeDataOnlySdp)
    }

    /** JSEP does not use the origin address for ICE; keep its identity/version fields only. */
    private fun normalizeInternetOfferOrigin(line: String): String? {
        if (!line.startsWith("o=")) return null
        val fields = line.substring(2).split(' ')
        if (fields.size != 6 || fields.any(String::isEmpty)) return null
        val username = fields[0]
        val sessionId = fields[1]
        val sessionVersion = fields[2]
        if (!SDP_ORIGIN_USERNAME.matches(username) ||
            !SDP_ORIGIN_NUMBER.matches(sessionId) || !SDP_ORIGIN_NUMBER.matches(sessionVersion) ||
            fields[3] != "IN" || fields[4] !in SDP_ADDRESS_TYPES ||
            !SDP_ADDRESS_TOKEN.matches(fields[5])
        ) return null
        return "o=$username $sessionId $sessionVersion IN IP4 0.0.0.0"
    }

    /** Replace only the local offer's connection address, never an answer or ICE candidate. */
    private fun normalizeInternetOfferConnection(line: String): String? {
        if (!line.startsWith("c=")) return null
        val fields = line.substring(2).split(' ')
        if (fields.size != 3 || fields.any(String::isEmpty) ||
            fields[0] != "IN" || fields[1] !in SDP_ADDRESS_TYPES ||
            !SDP_ADDRESS_TOKEN.matches(fields[2])
        ) return null
        return "c=IN IP4 0.0.0.0"
    }

    private fun splitSdpLines(sdp: String): List<String>? {
        if (sdp.isEmpty() || sdp.length > MAX_SIGNAL_BYTES || !sdp.endsWith("\r\n")) return null
        if (sdp.any { char -> char.code !in 0x20..0x7e && char != '\r' && char != '\n' }) return null
        for (index in sdp.indices) {
            when (sdp[index]) {
                '\r' -> if (index + 1 >= sdp.length || sdp[index + 1] != '\n') return null
                '\n' -> if (index == 0 || sdp[index - 1] != '\r') return null
            }
        }
        return sdp.substring(0, sdp.length - 2).split("\r\n")
    }

    private fun isDataChannelMediaLine(line: String): Boolean {
        val fields = line.split(' ')
        if (fields.size != 4 || fields.any { it.isEmpty() }) return false
        if (fields[0] != "m=application") return false
        val port = fields[1].toIntOrNull() ?: return false
        if (port !in 1..65535) return false
        val proto = fields[2].uppercase(Locale.ROOT)
        return when (proto) {
            "UDP/DTLS/SCTP" -> fields[3].equals("webrtc-datachannel", ignoreCase = true)
            "DTLS/SCTP" -> {
                val sctpPort = fields[3].toIntOrNull() ?: return false
                sctpPort in 1..65535
            }
            else -> false
        }
    }

    private fun isAllowedCandidate(line: String): Boolean {
        if (!line.startsWith("a=candidate:") || line.length > MAX_CANDIDATE_LINE_CHARS) return false
        val fields = line.substring("a=candidate:".length).split(Regex("[ \\t]+"))
        if (fields.size < 8) return false
        if (!CANDIDATE_FOUNDATION.matches(fields[0]) || fields[1] != "1") return false
        val protocol = fields[2].lowercase(Locale.ROOT)
        if (protocol != "udp") return false
        val priority = fields[3].toLongOrNull() ?: return false
        if (priority !in 0L..MAX_UINT32) return false
        val candidateType = fields[7].lowercase(Locale.ROOT)
        val addressAllowed = if (internetMode) {
            InternetAddress.isAllowed(
                fields[4],
                allowPrivateIpv4 = candidateType == "host",
                allowPrivateIpv6 = candidateType == "host",
            )
        } else {
            LanAddress.isAllowed(fields[4])
        }
        if (!addressAllowed) return false
        val portValue = fields[5].toIntOrNull() ?: return false
        if (portValue !in 1..65535 || !fields[6].equals("typ", ignoreCase = true)) return false
        if (if (internetMode) candidateType !in setOf("host", "srflx", "prflx", "relay")
            else candidateType !in setOf("host", "prflx")
        ) return false
        if ((fields.size - 8) % 2 != 0) return false

        val extensionNames = HashSet<String>()
        var relatedAddress: String? = null
        var relatedPort: String? = null
        var tcpType: String? = null
        var index = 8
        while (index < fields.size) {
            val name = fields[index].lowercase(Locale.ROOT)
            val value = fields[index + 1]
            if (!extensionNames.add(name) || value.isEmpty() || value.length > MAX_CANDIDATE_EXTENSION_CHARS) {
                return false
            }
            when (name) {
                "generation", "network-id", "network-cost" -> {
                    val numeric = value.toLongOrNull() ?: return false
                    if (numeric !in 0L..MAX_UINT32) return false
                }
                "ufrag" -> if (!ICE_UFRAG.matches(value)) return false
                "raddr" -> {
                    val allowed = if (internetMode) value.length in 1..45 &&
                        value.all { it.isLetterOrDigit() || it == '.' || it == ':' }
                    else LanAddress.isAllowed(value)
                    if (!allowed) return false
                    relatedAddress = value
                }
                "rport" -> {
                    val related = value.toIntOrNull() ?: return false
                    if (if (internetMode) related !in 0..65535 else related !in 1..65535) return false
                    relatedPort = value
                }
                "tcptype" -> {
                    if (!internetMode || value.lowercase(Locale.ROOT) !in setOf("active", "passive", "so")) return false
                    tcpType = value.lowercase(Locale.ROOT)
                }
                else -> return false
            }
            index += 2
        }
        if ((relatedAddress == null) != (relatedPort == null)) return false
        if (candidateType == "host" && relatedAddress != null) return false
        if (internetMode && relatedAddress != null) {
            val redactedAddress = relatedAddress == "0.0.0.0" || relatedAddress == "::"
            val numericRelatedPort = relatedPort?.toIntOrNull() ?: return false
            if (redactedAddress) {
                if (relatedPort != "0" && relatedPort != "9") return false
            } else if (!InternetAddress.isAllowed(
                    relatedAddress,
                    allowPrivateIpv4 = true,
                    allowPrivateIpv6 = true,
                ) ||
                numericRelatedPort !in 1..65535
            ) {
                return false
            }
        }
        if ((protocol == "tcp") != (tcpType != null)) return false
        return true
    }

    private fun isAllowedLocalCandidate(line: String): Boolean {
        if (!isAllowedCandidate(line)) return false
        return !isRelayOnlyPolicyActive() || isRelayCandidate(line)
    }

    private fun isRelayOnlyPolicyActive(): Boolean = internetNetworkCapture?.relayOnly == true || synchronized(stateLock) {
        internetIceBundle?.relayOnly == true
    }

    private fun isRelayCandidate(line: String): Boolean = candidateType(line) == "relay"

    /** Lower-case `typ` of an `a=candidate:` line, or null when the line is not a candidate. */
    private fun candidateType(line: String): String? = if (line.startsWith("a=candidate:")) {
        line.removePrefix("a=candidate:").split(Regex("[ \\t]+")).getOrNull(7)?.lowercase(Locale.ROOT)
    } else {
        null
    }

    /** Component-one candidate counts by type; diagnostics never carry addresses or SDP. */
    private fun candidateTypeSummary(sdp: String): String {
        val counts = sdp.lineSequence()
            .map { it.trimEnd('\r') }
            .filter { line ->
                line.startsWith("a=candidate:") &&
                    line.removePrefix("a=candidate:").split(Regex("[ \\t]+")).getOrNull(1) == "1"
            }
            .groupingBy { line -> candidateType(line) ?: "other" }
            .eachCount()
        return "host=${counts["host"] ?: 0} srflx=${counts["srflx"] ?: 0} " +
            "prflx=${counts["prflx"] ?: 0} relay=${counts["relay"] ?: 0}"
    }

    private fun closeSignalingAfterDataChannelOpen() {
        val socket = synchronized(stateLock) {
            if (closed || !dataChannelOpen) null else webSocket.also { webSocket = null }
        }
        socket?.close(WEBSOCKET_NORMAL_CLOSE, "")
    }

    /** Emits only candidate types and address family; candidate addresses and SDP stay private. */
    private fun logSelectedInternetIcePath() {
        val connection = synchronized(stateLock) {
            if (closed) null else peerConnection
        } ?: return
        try {
            connection.getStats(RTCStatsCollectorCallback { report ->
                val summary = summarizeSelectedInternetPath(report) ?: return@RTCStatsCollectorCallback
                if (!closed) {
                    Log.i(
                        LOG_TAG,
                        "Internet ICE path local=${summary.localType} remote=${summary.remoteType} " +
                            "family=${summary.family} wanProof=${summary.wanProof}",
                    )
                }
            })
        } catch (_: Exception) {
            // Stats are diagnostic only; a failure must not affect the secure session.
        }
    }

    private fun summarizeSelectedInternetPath(report: RTCStatsReport): InternetIcePathSummary? {
        val stats = report.statsMap
        val selectedPairId = stats.values
            .firstOrNull { it.type == "transport" }
            ?.members
            ?.get("selectedCandidatePairId") as? String
        val pair = selectedPairId?.let(stats::get)?.takeIf { it.type == "candidate-pair" }
            ?: stats.values.firstOrNull { candidatePair ->
                if (candidatePair.type != "candidate-pair") return@firstOrNull false
                val members = candidatePair.members
                members["selected"] == true ||
                    (members["nominated"] == true && members["state"] == "succeeded")
            }
            ?: return null
        val members = pair.members
        val local = (members["localCandidateId"] as? String)?.let(stats::get) ?: return null
        val remote = (members["remoteCandidateId"] as? String)?.let(stats::get) ?: return null
        val localType = local.members["candidateType"] as? String ?: return null
        val remoteType = remote.members["candidateType"] as? String ?: return null
        if (localType !in INTERNET_CANDIDATE_TYPES || remoteType !in INTERNET_CANDIDATE_TYPES) return null
        val families = listOf(local, remote).mapNotNull { candidate ->
            (candidate.members["address"] as? String)?.let { address ->
                when {
                    InternetAddress.isIpv6Literal(address) -> "IPv6"
                    address.split('.').let { parts -> parts.size == 4 && parts.all { part ->
                        part.isNotEmpty() && part.all { it in '0'..'9' } && part.toIntOrNull() in 0..255
                    } } -> "IPv4"
                    else -> null
                }
            }
        }
        val family = when {
            families.size != 2 -> "unknown"
            families[0] == families[1] -> families[0]
            else -> "mixed"
        }
        // Host-to-host paths can be two devices sharing a LAN, so they never prove WAN traversal.
        val wanProof = localType != "host" || remoteType != "host"
        return InternetIcePathSummary(localType, remoteType, family, wanProof)
    }

    private data class InternetIcePathSummary(
        val localType: String,
        val remoteType: String,
        val family: String,
        val wanProof: Boolean,
    )

    private fun installClient(value: OkHttpClient) {
        val installed = synchronized(stateLock) {
            if (closed) false else {
                okHttpClient = value
                true
            }
        }
        if (!installed) {
            shutdownClient(value)
            throw currentFailure()
        }
    }

    private fun installWebSocket(value: WebSocket): Boolean = synchronized(stateLock) {
        if (closed || (webSocket != null && webSocket !== value)) false else {
            webSocket = value
            true
        }
    }

    private fun installFactory(value: PeerConnectionFactory): Boolean = synchronized(stateLock) {
        if (closed) false else {
            peerConnectionFactory = value
            true
        }
    }

    private fun installPeerConnection(value: PeerConnection): Boolean = synchronized(stateLock) {
        if (closed) false else {
            peerConnection = value
            true
        }
    }

    private fun installDataChannel(value: DataChannel): Boolean = synchronized(stateLock) {
        if (closed) false else {
            dataChannel = value
            true
        }
    }

    /** Like [awaitState], but reaching [deadline] returns false instead of failing the transport. */
    private fun awaitStateUntil(deadline: Long, ready: () -> Boolean): Boolean {
        synchronized(stateLock) {
            while (true) {
                throwIfTerminatedLocked()
                ensureNetworkPolicyCurrent()
                if (ready()) return true
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return false
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingTransportError.CANCELLED)
                }
            }
        }
    }

    private fun awaitState(deadline: Long, ready: () -> Boolean) {
        synchronized(stateLock) {
            while (true) {
                throwIfTerminatedLocked()
                ensureNetworkPolicyCurrent()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) throw transportFailure(PairingTransportError.TIMEOUT)
                if (ready()) return
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingTransportError.CANCELLED)
                }
            }
        }
    }

    private fun throwIfTerminatedLocked() {
        terminalError?.let { throw transportFailure(it) }
        if (closed) throw transportFailure(PairingTransportError.CLOSED)
    }

    private fun currentFailure(): PairingTransportException =
        transportFailure(currentFailureCode() ?: PairingTransportError.CLOSED)

    private fun currentFailureCode(): PairingTransportError? = synchronized(stateLock) { terminalError }

    /** Log code locations only: exception messages and native diagnostics can contain SDP or addresses. */
    private fun logSetupFailure(failure: Throwable) {
        val location = failure.stackTrace.firstOrNull()
        Log.w(LOG_TAG, "WebRTC setup type=${failure.javaClass.simpleName} at=${location?.className}.${location?.methodName}")
    }

    private fun terminate(reason: PairingTransportError) {
        hostNegotiation?.let { runCatching { it.close() } }
        var failedStage = WebRtcStage.FACTORY
        var failedAfterMillis = 0L
        var activeBrokerCall: Call? = null
        val resources = synchronized(stateLock) {
            if (closedFlag.getAndSet(true)) {
                if (remoteEof) {
                    // An explicit local close/cancel after orderly EOF is still abortive.
                    remoteEof = false
                    terminalError = reason
                    clearIncomingLocked()
                    stateLock.notifyAll()
                }
                return
            }
            failedStage = stage
            failedAfterMillis = elapsedSinceConnectMillisLocked()
            terminalError = reason
            closed = true
            observedInfo = null
            activeBrokerCall = turnBrokerCall.also { turnBrokerCall = null }
            webSocketOpened = false
            localOffer = null
            remoteAnswer = null
            clearIncomingLocked()
            sessionIdBytes.fill(0)
            internetExpectedSessionIdBytes?.fill(0)
            stateLock.notifyAll()

            CleanupResources(
                client = okHttpClient.also { okHttpClient = null },
                webSocket = webSocket.also { webSocket = null },
                dataChannel = dataChannel.also { dataChannel = null },
                peerConnection = peerConnection.also { peerConnection = null },
                factory = peerConnectionFactory.also { peerConnectionFactory = null },
            )
        }
        runCatching { activeBrokerCall?.cancel() }
        if (reason == PairingTransportError.IO || reason == PairingTransportError.TIMEOUT) {
            Log.w(LOG_TAG, "WebRTC ${failedStage.name} ${reason.name} elapsedMs=$failedAfterMillis")
        }
        scheduleCleanup(resources, drainOutput = reason == PairingTransportError.CLOSED)
    }

    /** Marks native peer shutdown as a drainable EOF after an opened data channel. */
    private fun markRemoteEof() {
        var failBeforeOpen = false
        val resources = synchronized(stateLock) {
            if (closed) return
            if (!dataChannelOpen && incomingFrames.isEmpty()) {
                failBeforeOpen = true
                null
            } else {
                closedFlag.set(true)
                closed = true
                remoteEof = true
                terminalError = null
                webSocketOpened = false
                localOffer = null
                remoteAnswer = null
                incomingAssembly?.bytes?.fill(0)
                incomingAssembly = null
                sessionIdBytes.fill(0)
                internetExpectedSessionIdBytes?.fill(0)
                stateLock.notifyAll()

                CleanupResources(
                    client = okHttpClient.also { okHttpClient = null },
                    webSocket = webSocket.also { webSocket = null },
                    dataChannel = dataChannel.also { dataChannel = null },
                    peerConnection = peerConnection.also { peerConnection = null },
                    factory = peerConnectionFactory.also { peerConnectionFactory = null },
                )
            }
        }
        if (failBeforeOpen) {
            terminate(PairingTransportError.IO)
        } else {
            resources?.let(::scheduleCleanup)
        }
    }

    private fun clearIncomingLocked() {
        incomingAssembly?.bytes?.fill(0)
        incomingAssembly = null
        while (incomingFrames.isNotEmpty()) incomingFrames.removeFirst().close()
    }

    private fun scheduleCleanup(resources: CleanupResources, drainOutput: Boolean = false) {
        val worker = Thread({ cleanup(resources, drainOutput) }, "pairing-webrtc-cleanup").apply { isDaemon = true }
        try {
            worker.start()
        } catch (_: RuntimeException) {
            // A failed cleanup thread must never turn close/cancel into a blocking UI operation.
        }
    }

    private fun cleanup(resources: CleanupResources, drainOutput: Boolean) {
        runCatching { resources.webSocket?.cancel() }
        resources.dataChannel?.let { channel ->
            if (drainOutput) {
                // Only the cleanup worker waits: give the authenticated close frame
                // a bounded chance to leave SCTP before releasing the native peer.
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                try {
                    while (channel.state() == DataChannel.State.OPEN &&
                        channel.bufferedAmount() > 0L && System.nanoTime() < deadline
                    ) {
                        Thread.sleep(10)
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } catch (_: Exception) {
                    // Cleanup still runs if the native channel has already closed.
                }
            }
            runCatching { channel.unregisterObserver() }
            runCatching { channel.close() }
        }
        resources.peerConnection?.let { peer ->
            runCatching { peer.close() }
            runCatching { peer.dispose() }
        }
        runCatching { resources.dataChannel?.dispose() }
        runCatching { resources.factory?.dispose() }
        resources.client?.let(::shutdownClient)
    }

    private fun shutdownClient(client: OkHttpClient) {
        runCatching { client.dispatcher.cancelAll() }
        runCatching { client.connectionPool.evictAll() }
        runCatching { client.dispatcher.executorService.shutdown() }
    }

    private fun disposePeer(peer: PeerConnection) {
        runCatching { peer.close() }
        runCatching { peer.dispose() }
    }

    private fun disposeDataChannel(channel: DataChannel) {
        runCatching { channel.unregisterObserver() }
        runCatching { channel.close() }
        runCatching { channel.dispose() }
    }

    private fun requireWorkerThread() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw transportFailure(PairingTransportError.IO)
        }
    }

    private fun setStage(value: WebRtcStage) {
        val elapsedMillis = synchronized(stateLock) {
            if (closed) return
            stage = value
            elapsedSinceConnectMillisLocked()
        }
        Log.i(LOG_TAG, "WebRTC stage=${value.name} elapsedMs=$elapsedMillis")
    }

    private fun elapsedSinceConnectMillis(): Long = synchronized(stateLock) { elapsedSinceConnectMillisLocked() }

    private fun elapsedSinceConnectMillisLocked(): Long =
        if (connectStartedNanos == 0L) 0L else (System.nanoTime() - connectStartedNanos) / NANOS_PER_MILLI

    private fun acquireSendSlot(deadline: Long) {
        synchronized(stateLock) {
            while (sendInProgress) {
                throwIfTerminatedLocked()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) throw transportFailure(PairingTransportError.TIMEOUT)
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingTransportError.CANCELLED)
                }
            }
            throwIfTerminatedLocked()
            sendInProgress = true
        }
    }

    private fun releaseSendSlot() {
        synchronized(stateLock) {
            sendInProgress = false
            stateLock.notifyAll()
        }
    }

    private fun terminateFromCallback(error: PairingTransportError) = terminate(error)

    private fun shouldIgnoreSignaling(webSocket: WebSocket): Boolean = synchronized(stateLock) {
        closed || dataChannelOpen || this@WebRtcTransport.webSocket !== webSocket
    }

    private fun failSignalingBeforeDataChannelOpen(webSocket: WebSocket) {
        val fail = synchronized(stateLock) {
            !closed && !dataChannelOpen && this@WebRtcTransport.webSocket === webSocket
        }
        if (fail) terminateFromCallback(PairingTransportError.IO)
    }

    private val signalingListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
            if (!runCatching(::ensureNetworkPolicyCurrent).isSuccess) {
                webSocket.cancel()
                terminateFromCallback(PairingTransportError.CANCELLED)
                return
            }
            var reject = false
            synchronized(stateLock) {
                if (closed || (this@WebRtcTransport.webSocket != null &&
                    this@WebRtcTransport.webSocket !== webSocket)
                ) {
                    reject = true
                } else {
                    this@WebRtcTransport.webSocket = webSocket
                    webSocketOpened = true
                    stateLock.notifyAll()
                }
            }
            if (reject) webSocket.cancel()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (shouldIgnoreSignaling(webSocket)) return
            if (!runCatching(::ensureNetworkPolicyCurrent).isSuccess) {
                terminateFromCallback(PairingTransportError.CANCELLED)
                return
            }
            if (internetMode) {
                val internetStage = synchronized(stateLock) {
                    when {
                        !internetReadyReceived -> 0
                        !resumeReadyReceived -> 1
                        else -> 2
                    }
                }
                if (internetStage == 0) {
                    if (!parseInternetReadySignal(text)) {
                        failSignalingBeforeDataChannelOpen(webSocket)
                        return
                    }
                    val accepted = synchronized(stateLock) {
                        if (closed || this@WebRtcTransport.webSocket !== webSocket || internetReadyReceived) false
                        else {
                            internetReadyReceived = true
                            stateLock.notifyAll()
                            true
                        }
                    }
                    if (!accepted) failSignalingBeforeDataChannelOpen(webSocket)
                    return
                }
                if (internetStage == 1) {
                    val negotiated = parseResumeReadySignal(text)
                    if (negotiated == null) {
                        failSignalingBeforeDataChannelOpen(webSocket)
                        return
                    }
                    val expected = internetExpectedSessionIdBytes
                    val accepted = synchronized(stateLock) {
                        if (closed || this@WebRtcTransport.webSocket !== webSocket || resumeReadyReceived ||
                            (expected != null && !expected.contentEquals(negotiated))
                        ) false
                        else {
                            sessionIdBytes.fill(0)
                            sessionIdBytes = negotiated
                            resumeReadyReceived = true
                            stateLock.notifyAll()
                            true
                        }
                    }
                    if (!accepted) {
                        negotiated.fill(0)
                        failSignalingBeforeDataChannelOpen(webSocket)
                    }
                    return
                }
            }
            val expectsReady = synchronized(stateLock) {
                resumeMode && !resumeReadyReceived && !offerSent
            }
            if (expectsReady) {
                val readySessionId = parseResumeReadySignal(text)
                if (readySessionId == null) {
                    failSignalingBeforeDataChannelOpen(webSocket)
                    return
                }
                var accepted = false
                synchronized(stateLock) {
                    if (!closed && this@WebRtcTransport.webSocket === webSocket &&
                        !resumeReadyReceived && !offerSent
                    ) {
                        sessionIdBytes.fill(0)
                        sessionIdBytes = readySessionId
                        resumeReadyReceived = true
                        stateLock.notifyAll()
                        accepted = true
                    }
                }
                if (!accepted) {
                    readySessionId.fill(0)
                    failSignalingBeforeDataChannelOpen(webSocket)
                }
                return
            }
            val answer = parseAnswerSignal(text)
            if (answer == null || !isSafeDataOnlySdp(answer)) {
                if (internetMode && answer != null && hasInternetCandidatePolicyViolation(answer)) {
                    Log.w(LOG_TAG, "Internet SDP candidate_policy")
                }
                failSignalingBeforeDataChannelOpen(webSocket)
                return
            }
            var rejected = false
            synchronized(stateLock) {
                if (closed) return
                if (this@WebRtcTransport.webSocket !== webSocket || !offerSent || answerReceived) {
                    rejected = true
                } else {
                    answerReceived = true
                    remoteAnswer = answer
                    stateLock.notifyAll()
                }
            }
            if (rejected) failSignalingBeforeDataChannelOpen(webSocket)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!runCatching(::ensureNetworkPolicyCurrent).isSuccess) {
                terminateFromCallback(PairingTransportError.CANCELLED)
                return
            }
            failSignalingBeforeDataChannelOpen(webSocket)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            val accepted = synchronized(stateLock) {
                !closed && (dataChannelOpen ||
                    (code == WEBSOCKET_NORMAL_CLOSE && answerReceived))
            }
            if (!closed && !accepted) {
                failSignalingBeforeDataChannelOpen(webSocket)
            } else if (accepted) {
                webSocket.close(WEBSOCKET_NORMAL_CLOSE, "")
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val accepted = synchronized(stateLock) {
                closed || dataChannelOpen ||
                    (code == WEBSOCKET_NORMAL_CLOSE && answerReceived)
            }
            if (!accepted) failSignalingBeforeDataChannelOpen(webSocket)
        }

        override fun onFailure(webSocket: WebSocket, error: Throwable, response: okhttp3.Response?) {
            // Class and errno only (EPERM, ECONNREFUSED...): the message itself carries addresses.
            val errno = generateSequence(error) { it.cause }.mapNotNull { cause ->
                cause.message?.let { Regex("\\bE[A-Z]{2,}\\b").find(it)?.value }
            }.firstOrNull()
            Log.w(LOG_TAG, "WebRTC signaling socket failed error=${error.javaClass.simpleName} " +
                "cause=${error.cause?.javaClass?.simpleName} errno=$errno http=${response?.code}")
            val opened = synchronized(stateLock) { !closed && dataChannelOpen }
            if (!closed && !opened) failSignalingBeforeDataChannelOpen(webSocket)
        }
    }

    private val peerObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            if (closed) return
            when (state) {
                PeerConnection.IceConnectionState.FAILED ->
                    terminateFromCallback(PairingTransportError.IO)
                PeerConnection.IceConnectionState.CLOSED -> markRemoteEof()
                else -> Unit
            }
        }

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            if (closed) return
            when (state) {
                PeerConnection.PeerConnectionState.FAILED ->
                    terminateFromCallback(PairingTransportError.IO)
                PeerConnection.PeerConnectionState.CLOSED -> markRemoteEof()
                else -> Unit
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            synchronized(stateLock) {
                if (!closed) {
                    stateLock.notifyAll()
                }
            }
        }

        override fun onIceCandidate(candidate: IceCandidate) {
            if (!runCatching(::ensureNetworkPolicyCurrent).isSuccess) {
                terminateFromCallback(PairingTransportError.CANCELLED)
                return
            }
            var excessive = false
            synchronized(stateLock) {
                if (!closed) {
                    candidateEventCount += 1
                    excessive = candidateEventCount > MAX_CANDIDATES
                    val line = if (candidate.sdp.startsWith("a=")) candidate.sdp else "a=${candidate.sdp}"
                    if (isAllowedLocalCandidate(line)) {
                        usableLocalCandidateObserved = true
                        lastLocalCandidateNanos = System.nanoTime()
                        when (candidateType(line)) {
                            "srflx" -> localSrflxCandidateObserved = true
                            "relay" -> localRelayCandidateObserved = true
                        }
                    }
                    stateLock.notifyAll()
                }
            }
            if (excessive) terminateFromCallback(PairingTransportError.IO)
        }

        override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit

        override fun onAddStream(stream: org.webrtc.MediaStream) = Unit

        override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit

        override fun onDataChannel(channel: DataChannel) {
            if (closed) return
            // Only a host receives a channel, and only one, with our label.
            if (hostNegotiation == null || channel.label() != DATA_CHANNEL_LABEL || !installDataChannel(channel)) {
                disposeDataChannel(channel)
                terminateFromCallback(PairingTransportError.IO)
                return
            }
            val observer = newDataChannelObserver(channel)
            channel.registerObserver(observer)
            // It may already be open by the time it reaches us, and then no change will fire.
            observer.onStateChange()
        }

        override fun onRenegotiationNeeded() = Unit
    }

    private fun newDataChannelObserver(channel: DataChannel): DataChannel.Observer = object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {
            synchronized(stateLock) {
                if (!closed) stateLock.notifyAll()
            }
        }

        override fun onStateChange() {
            if (!runCatching(::ensureNetworkPolicyCurrent).isSuccess) {
                terminateFromCallback(PairingTransportError.CANCELLED)
                return
            }
            var openedSocket: WebSocket? = null
            var remoteClosed = false
            synchronized(stateLock) {
                if (closed) return
                when (channel.state()) {
                    DataChannel.State.OPEN -> {
                        dataChannelOpen = true
                        openedSocket = webSocket.also { webSocket = null }
                        stateLock.notifyAll()
                    }
                    DataChannel.State.CLOSED -> remoteClosed = true
                    else -> Unit
                }
            }
            if (remoteClosed) markRemoteEof()
            openedSocket?.close(WEBSOCKET_NORMAL_CLOSE, "")
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
            if (closed) return
            if (!runCatching(::ensureNetworkPolicyCurrent).isSuccess) {
                terminateFromCallback(PairingTransportError.CANCELLED)
                return
            }
            if (!buffer.binary) {
                terminateFromCallback(PairingTransportError.IO)
                return
            }
            val source = buffer.data.asReadOnlyBuffer()
            if (source.remaining() !in (FRAME_HEADER_SIZE + 1)..DATA_CHANNEL_MESSAGE_LIMIT) {
                terminateFromCallback(PairingTransportError.FRAME_TOO_LARGE)
                return
            }
            val message = ByteArray(source.remaining())
            source.get(message)
            val failure = try {
                receiveFragment(message)
            } finally {
                message.fill(0)
            }
            failure?.let(::terminateFromCallback)
        }
    }

    private fun receiveFragment(message: ByteArray): PairingTransportError? {
        if (message.size !in (FRAME_HEADER_SIZE + 1)..DATA_CHANNEL_MESSAGE_LIMIT) {
            return PairingTransportError.FRAME_TOO_LARGE
        }
        val input = ByteBuffer.wrap(message).order(ByteOrder.BIG_ENDIAN)
        val lane = when (input.get()) {
            CONTROL_LANE -> Channel.CONTROL
            DATA_LANE -> Channel.DATA
            else -> return PairingTransportError.IO
        }
        val total = input.int.toLong() and MAX_UINT32
        val offset = input.int.toLong() and MAX_UINT32
        if (total !in 1L..ProtocolLimits.MAX_FRAME_SIZE.toLong()) {
            return PairingTransportError.FRAME_TOO_LARGE
        }
        if (offset >= total) return PairingTransportError.IO
        val payloadLength = message.size - FRAME_HEADER_SIZE
        val expectedLength = minOf(MAX_CHUNK_SIZE.toLong(), total - offset).toInt()
        if (payloadLength != expectedLength) return PairingTransportError.IO

        synchronized(stateLock) {
            if (closed) return null
            val existing = incomingAssembly
            if (existing == null) {
                if (offset != 0L) return PairingTransportError.IO
                if (incomingFrames.size >= MAX_QUEUED_FRAMES) return PairingTransportError.IO
                val bytes = ByteArray(total.toInt())
                System.arraycopy(message, FRAME_HEADER_SIZE, bytes, 0, payloadLength)
                if (payloadLength == total.toInt()) {
                    if (!enqueueCompleteFrame(lane, bytes)) return PairingTransportError.IO
                } else {
                    incomingAssembly = IncomingAssembly(
                        channel = lane,
                        total = total.toInt(),
                        bytes = bytes,
                        nextOffset = payloadLength,
                        fragmentCount = 1,
                    )
                }
                stateLock.notifyAll()
                return null
            }

            if (lane != existing.channel || total.toInt() != existing.total ||
                offset != existing.nextOffset.toLong() || existing.fragmentCount >= MAX_FRAGMENTS
            ) {
                return PairingTransportError.IO
            }
            System.arraycopy(message, FRAME_HEADER_SIZE, existing.bytes, existing.nextOffset, payloadLength)
            existing.nextOffset += payloadLength
            existing.fragmentCount += 1
            if (existing.nextOffset == existing.total) {
                incomingAssembly = null
                if (!enqueueCompleteFrame(existing.channel, existing.bytes)) {
                    existing.bytes.fill(0)
                    return PairingTransportError.IO
                }
            }
            stateLock.notifyAll()
            return null
        }
    }

    private fun enqueueCompleteFrame(channel: Channel, bytes: ByteArray): Boolean {
        if (incomingFrames.size >= MAX_QUEUED_FRAMES) {
            bytes.fill(0)
            return false
        }
        try {
            incomingFrames.addLast(TransportFrame(channel, bytes))
        } finally {
            bytes.fill(0)
        }
        return true
    }

    private class IncomingAssembly(
        val channel: Channel,
        val total: Int,
        val bytes: ByteArray,
        var nextOffset: Int,
        var fragmentCount: Int,
    )

    private enum class WebRtcStage {
        REMOTE_OFFER,
        FACTORY,
        PEER_CONNECTION,
        DATA_CHANNEL_CREATE,
        LOCAL_OFFER,
        WEBSOCKET,
        RESUME_READY,
        LOCAL_ICE,
        REMOTE_ANSWER,
        DATA_CHANNEL,
        OPEN,
    }

    private data class CleanupResources(
        val client: OkHttpClient?,
        val webSocket: WebSocket?,
        val dataChannel: DataChannel?,
        val peerConnection: PeerConnection?,
        val factory: PeerConnectionFactory?,
    )

    private fun transportFailure(error: PairingTransportError) = PairingTransportException(error)

    private fun deadlineAfter(timeoutMillis: Long): Long = nanosAfter(System.nanoTime(), timeoutMillis)

    private fun nanosAfter(startNanos: Long, timeoutMillis: Long): Long {
        val duration = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        return if (duration > 0L && startNanos > Long.MAX_VALUE - duration) Long.MAX_VALUE else startNanos + duration
    }

    private fun waitNanos(monitor: Object, nanos: Long) {
        val millis = nanos / NANOS_PER_MILLI
        val extraNanos = (nanos % NANOS_PER_MILLI).toInt()
        monitor.wait(millis, extraNanos)
    }

    private fun strictUtf8Length(value: String, maximum: Int): Int? {
        var byteCount = 0
        var index = 0
        while (index < value.length) {
            val char = value[index]
            when {
                char.code <= 0x7f -> byteCount += 1
                char.code <= 0x7ff -> byteCount += 2
                Character.isHighSurrogate(char) -> {
                    if (index + 1 >= value.length || !Character.isLowSurrogate(value[index + 1])) return null
                    byteCount += 4
                    index += 1
                }
                Character.isLowSurrogate(char) -> return null
                else -> byteCount += 3
            }
            if (byteCount > maximum) return null
            index += 1
        }
        return byteCount
    }

    companion object {
        private const val SESSION_ID_SIZE = 16
        private const val INTERNET_ROOM_SIZE = 32
        private const val DEVICE_ID_SIZE = 32
        private const val DATA_CHANNEL_LABEL = "kryptopass-v1"
        private const val SIGNALING_PATH_PREFIX = "/kp/lan/v1/"
        private const val RESUME_SIGNALING_PATH = "/kp/lan/v1/resume"
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val ICE_GATHER_TIMEOUT_MS = 15_000L
        // Bounded waits for the candidate that makes an Internet path possible; they
        // match Desktop's answer-side caps and overlap the signaling rendezvous.
        private const val TURN_CANDIDATE_WAIT_MS = 5_000L
        private const val STUN_CANDIDATE_WAIT_MS = 3_000L
        private const val WEBSOCKET_TIMEOUT_MS = 10_000L
        private const val SEND_TIMEOUT_MS = 10_000L
        private const val MAX_SIGNAL_BYTES = 256 * 1024
        private const val MAX_RESUME_READY_CHARS = 256
        private const val MAX_RESUME_READY_BYTES = 256
        private const val MAX_READY_SIGNAL_CHARS = 128
        private const val MAX_READY_SIGNAL_BYTES = 128
        private const val MAX_SIGNAL_SOCKET_BYTES = 262_144L + 16_384L
        private const val MAX_CANDIDATES = 64
        private const val MAX_CANDIDATE_LINE_CHARS = 1024
        private const val MAX_CANDIDATE_EXTENSION_CHARS = 256
        private const val MAX_QUEUED_FRAMES = 32
        private const val MAX_FRAGMENTS = 5
        private const val MAX_CHUNK_SIZE = 16_375
        private const val FRAME_HEADER_SIZE = 9
        private const val DATA_CHANNEL_MESSAGE_LIMIT = 16_384
        private const val MAX_BUFFERED_AMOUNT = 256 * 1024L
        private const val CONTROL_LANE: Byte = 0
        private const val DATA_LANE: Byte = 1
        private const val WEBSOCKET_NORMAL_CLOSE = 1000
        private const val LOG_TAG = "KryptoPassLan"
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val MAX_UINT32 = 0xffff_ffffL
        private const val HEX = "0123456789abcdef"
        private const val INTERNET_SIGNALING_PATH_PREFIX = "/kp/relay/v1/"
        private val SIGNAL_FIELDS = setOf("v", "type", "sdp")
        private val RESUME_READY_FIELDS = setOf("v", "type", "session")
        private val LOWER_HEX_SESSION = Regex("[0-9a-f]{32}")
        private val DURABLE_DEVICE_ID = Regex("[0-9a-f]{64}")
        private val INTERNET_ROOM_ID = Regex("[0-9a-f]{64}")
        private val CANDIDATE_FOUNDATION = Regex("[A-Za-z0-9+/_-]{1,32}")
        private val SDP_ORIGIN_USERNAME = Regex("[A-Za-z0-9._~-]{1,128}")
        private val SDP_ORIGIN_NUMBER = Regex("[0-9]{1,20}")
        private val SDP_ADDRESS_TOKEN = Regex("[A-Za-z0-9.:%_-]{1,255}")
        private val SDP_ADDRESS_TYPES = setOf("IP4", "IP6")
        private val ICE_UFRAG = Regex("[A-Za-z0-9+/_-]{4,256}")
        private val READY_SIGNAL_FIELDS = setOf("v", "type")
        private val INTERNET_CANDIDATE_TYPES = setOf("host", "srflx", "prflx", "relay")
        private val initializationLock = Any()
        @Volatile
        private var webRtcInitialized = false

        /** The answering side of a LAN session, through a signaling connection this device accepted. */
        fun forLanHost(context: Context, negotiation: HostNegotiation): WebRtcTransport =
            WebRtcTransport(context, "", 0, null, false, null, hostNegotiation = negotiation)

        /** The answering side of an Internet session, through a relay room this device holds. */
        fun forRelayHost(context: Context, relayOrigin: String, negotiation: HostNegotiation): WebRtcTransport {
            if (!InternetTransportConfig.isValidRelayOrigin(relayOrigin)) {
                throw IllegalArgumentException("Invalid Internet relay origin")
            }
            return WebRtcTransport(
                context,
                "",
                0,
                null,
                false,
                null,
                internetRelayOrigin = relayOrigin,
                hostNegotiation = negotiation,
            )
        }

        /** Creates a fresh WebRTC connection using the server-allocated resume session id. */
        fun forReconnect(context: Context, host: String, port: Int): WebRtcTransport =
            WebRtcTransport(context, host, port, null, true, null)

        /** Creates a durable resume request scoped to this already-authenticated local DeviceId. */
        fun forDurableReconnect(
            context: Context,
            host: String,
            port: Int,
            localDeviceId: ByteArray,
        ): WebRtcTransport {
            if (localDeviceId.size != 32 || localDeviceId.all { it == 0.toByte() }) {
                throw IllegalArgumentException("Invalid local DeviceId")
            }
            val hex = buildString(localDeviceId.size * 2) {
                localDeviceId.forEach { byte ->
                    val value = byte.toInt() and 0xff
                    append(HEX[value ushr 4])
                    append(HEX[value and 0x0f])
                }
            }
            return WebRtcTransport(context, host, port, null, true, hex)
        }

        /** Creates a fresh Internet session bound to the exact session id carried out of band. */
        fun forInternetPairing(
            context: Context,
            relayOrigin: String,
            roomId: ByteArray,
            expectedSessionId: ByteArray,
            localDeviceId: ByteArray,
        ): WebRtcTransport {
            requireInternetBytes(roomId, INTERNET_ROOM_SIZE)
            requireInternetBytes(expectedSessionId, SESSION_ID_SIZE)
            requireInternetBytes(localDeviceId, DEVICE_ID_SIZE)
            if (!InternetTransportConfig.isValidRelayOrigin(relayOrigin)) {
                throw IllegalArgumentException("Invalid Internet relay origin")
            }
            val roomHex = toLowerHex(roomId)
            val sessionHexBytes = expectedSessionId.copyOf()
            return try {
                WebRtcTransport(
                    context,
                    "",
                    0,
                    sessionHexBytes,
                    true,
                    null,
                    relayOrigin,
                    roomHex,
                    toLowerHex(localDeviceId),
                    expectedSessionId,
                )
            } finally {
                sessionHexBytes.fill(0)
            }
        }

        /** Creates a fresh Internet reconnect; the room host supplies a new per-attempt session id. */
        fun forInternetReconnect(
            context: Context,
            relayOrigin: String,
            roomId: ByteArray,
            localDeviceId: ByteArray,
        ): WebRtcTransport {
            requireInternetBytes(roomId, INTERNET_ROOM_SIZE)
            requireInternetBytes(localDeviceId, DEVICE_ID_SIZE)
            if (!InternetTransportConfig.isValidRelayOrigin(relayOrigin)) {
                throw IllegalArgumentException("Invalid Internet relay origin")
            }
            return WebRtcTransport(
                context,
                "",
                0,
                null,
                true,
                null,
                relayOrigin,
                toLowerHex(roomId),
                toLowerHex(localDeviceId),
                null,
            )
        }

        private fun requireInternetBytes(bytes: ByteArray, size: Int) {
            require(bytes.size == size && bytes.any { it != 0.toByte() })
        }

        private fun toLowerHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            bytes.forEach { byte ->
                val value = byte.toInt() and 0xff
                append(HEX[value ushr 4])
                append(HEX[value and 0x0f])
            }
        }

        private fun createFactory(
            context: Context,
            networkIgnoreMask: Int,
            disableNetworkMonitor: Boolean = false,
        ): PeerConnectionFactory {
            synchronized(initializationLock) {
                if (!webRtcInitialized) {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(context)
                            .setInjectableLogger({ _, _, _ -> }, Logging.Severity.LS_NONE)
                            .createInitializationOptions(),
                    )
                    webRtcInitialized = true
                }
            }
            val options = PeerConnectionFactory.Options().apply {
                this.networkIgnoreMask = networkIgnoreMask
                this.disableNetworkMonitor = disableNetworkMonitor
            }
            return PeerConnectionFactory.builder().setOptions(options).createPeerConnectionFactory()
        }

        /** Socket wrapper enforcing a total inbound signaling budget before OkHttp parses it. */
        private class BoundedSocketFactory(
            private val delegate: SocketFactory,
            private val inboundLimit: Long,
            private val beforeCreate: () -> Unit = {},
        ) : SocketFactory() {
            override fun createSocket(): Socket { beforeCreate(); return bounded(delegate.createSocket()) }

            override fun createSocket(host: String, port: Int): Socket {
                beforeCreate()
                return bounded(delegate.createSocket(host, port))
            }

            override fun createSocket(
                host: String,
                port: Int,
                localAddress: InetAddress,
                localPort: Int,
            ): Socket { beforeCreate(); return bounded(delegate.createSocket(host, port, localAddress, localPort)) }

            override fun createSocket(address: InetAddress, port: Int): Socket {
                beforeCreate()
                return bounded(delegate.createSocket(address, port))
            }

            override fun createSocket(
                address: InetAddress,
                port: Int,
                localAddress: InetAddress,
                localPort: Int,
            ): Socket { beforeCreate(); return bounded(delegate.createSocket(address, port, localAddress, localPort)) }

            private fun bounded(socket: Socket): Socket = BoundedSocket(socket, inboundLimit)
        }

        private class BoundedSocket(
            private val delegate: Socket,
            private val inboundLimit: Long,
        ) : Socket() {
            private var cappedInput: InputStream? = null

            override fun connect(endpoint: SocketAddress, timeout: Int) =
                delegate.connect(endpoint, timeout)

            override fun connect(endpoint: SocketAddress) = delegate.connect(endpoint)

            override fun bind(endpoint: SocketAddress?) = delegate.bind(endpoint)

            override fun getInetAddress(): InetAddress? = delegate.inetAddress

            override fun getLocalAddress(): InetAddress = delegate.localAddress

            override fun getPort(): Int = delegate.port

            override fun getLocalPort(): Int = delegate.localPort

            override fun getRemoteSocketAddress(): SocketAddress? = delegate.remoteSocketAddress

            override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress

            override fun getInputStream(): InputStream = synchronized(this) {
                cappedInput ?: BoundedInputStream(delegate.getInputStream(), inboundLimit)
                    .also { cappedInput = it }
            }

            override fun getOutputStream(): OutputStream = delegate.getOutputStream()

            override fun setTcpNoDelay(on: Boolean) = delegate.setTcpNoDelay(on)

            override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay

            override fun setSoLinger(on: Boolean, linger: Int) = delegate.setSoLinger(on, linger)

            override fun getSoLinger(): Int = delegate.soLinger

            override fun setSoTimeout(timeout: Int) = delegate.setSoTimeout(timeout)

            override fun getSoTimeout(): Int = delegate.soTimeout

            override fun setSendBufferSize(size: Int) = delegate.setSendBufferSize(size)

            override fun getSendBufferSize(): Int = delegate.sendBufferSize

            override fun setReceiveBufferSize(size: Int) = delegate.setReceiveBufferSize(size)

            override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize

            override fun setKeepAlive(on: Boolean) = delegate.setKeepAlive(on)

            override fun getKeepAlive(): Boolean = delegate.keepAlive

            override fun setReuseAddress(on: Boolean) = delegate.setReuseAddress(on)

            override fun getReuseAddress(): Boolean = delegate.reuseAddress

            override fun setTrafficClass(trafficClass: Int) = delegate.setTrafficClass(trafficClass)

            override fun getTrafficClass(): Int = delegate.trafficClass

            override fun shutdownInput() = delegate.shutdownInput()

            override fun shutdownOutput() = delegate.shutdownOutput()

            override fun close() = delegate.close()

            override fun isConnected(): Boolean = delegate.isConnected

            override fun isBound(): Boolean = delegate.isBound

            override fun isClosed(): Boolean = delegate.isClosed

            override fun isInputShutdown(): Boolean = delegate.isInputShutdown

            override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown

            override fun setPerformancePreferences(connectionTime: Int, latency: Int, bandwidth: Int) =
                delegate.setPerformancePreferences(connectionTime, latency, bandwidth)

            override fun toString(): String = "BoundedSocket([redacted])"
        }

        private class BoundedInputStream(
            private val delegate: InputStream,
            private val maximumBytes: Long,
        ) : InputStream() {
            private var consumedBytes = 0L

            override fun read(): Int {
                ensureBudget()
                val value = delegate.read()
                if (value >= 0) consumedBytes += 1L
                return value
            }

            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                if (offset < 0 || length < 0 || length > bytes.size - offset) {
                    throw IndexOutOfBoundsException()
                }
                if (length == 0) return 0
                ensureBudget()
                val allowed = minOf(length.toLong(), maximumBytes - consumedBytes).toInt()
                val count = delegate.read(bytes, offset, allowed)
                if (count > 0) consumedBytes += count.toLong()
                return count
            }

            override fun skip(byteCount: Long): Long {
                if (byteCount <= 0L) return 0L
                val scratch = ByteArray(minOf(8192L, byteCount, maximumBytes - consumedBytes).toInt())
                if (scratch.isEmpty()) {
                    ensureBudget()
                    return 0L
                }
                var skipped = 0L
                while (skipped < byteCount) {
                    val count = read(scratch, 0, minOf(scratch.size.toLong(), byteCount - skipped).toInt())
                    if (count <= 0) break
                    skipped += count.toLong()
                }
                return skipped
            }

            override fun available(): Int =
                minOf(delegate.available().toLong(), maximumBytes - consumedBytes).toInt()

            override fun close() = delegate.close()

            private fun ensureBudget() {
                if (consumedBytes >= maximumBytes) {
                    throw java.io.IOException("Signaling input limit exceeded")
                }
            }
        }
    }
}
