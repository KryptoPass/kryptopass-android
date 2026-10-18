package org.kryptopass.android.pairing

import android.content.Context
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
import org.kryptopass.pairinglab.LabTransportFrame
import org.kryptopass.pairinglab.PairingLabTransportError
import org.kryptopass.pairinglab.PairingLabTransportException
import okhttp3.OkHttpClient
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
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/**
 * Debug LAN carrier for the pairing engine. A WebRTC connection only transports bytes; it does
 * not authenticate or trust the remote identity. Noise and local approval remain the engine's
 * responsibility.
 */
class DebugWebRtcTransport(
    context: Context,
    private val host: String,
    private val port: Int,
    sessionId: ByteArray,
) : DebugConnectableTransport {
    private val applicationContext = context.applicationContext
    private val sessionIdBytes = sessionId.copyOf()
    private val closedFlag = AtomicBoolean(false)
    private val connectStarted = AtomicBoolean(false)
    private val stateLock = Object()

    // All state below is guarded by stateLock unless marked volatile.
    @Volatile
    private var closed = false
    private var terminalError: PairingLabTransportError? = null
    private var okHttpClient: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var webSocketOpened = false
    private var peerConnectionFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var localOffer: SessionDescription? = null
    private var localDescriptionSet = false
    private var gatheringComplete = false
    private var candidateEventCount = 0
    private var offerSent = false
    private var answerReceived = false
    private var remoteAnswer: String? = null
    private var remoteDescriptionSet = false
    private var dataChannelOpen = false
    private var remoteEof = false
    private var sendInProgress = false
    private var stage = WebRtcStage.FACTORY
    private var incomingAssembly: IncomingAssembly? = null
    private val incomingFrames = ArrayDeque<LabTransportFrame>()

    init {
        if (port !in 1..65535 || !DebugLanAddress.isAllowed(host) ||
            sessionIdBytes.size != SESSION_ID_SIZE || sessionIdBytes.all { it == 0.toByte() }
        ) {
            sessionIdBytes.fill(0)
            throw IllegalArgumentException("Invalid LAN transport parameters")
        }
    }

    /**
     * Connects to the peer's literal LAN address, negotiates a complete ICE offer/answer, and
     * returns only after the reliable data channel is open. Must be called off the main thread.
     */
    override fun connect() {
        requireWorkerThread()
        synchronized(stateLock) {
            throwIfTerminatedLocked()
            if (!connectStarted.compareAndSet(false, true)) {
                if (dataChannelOpen) return
                throw transportFailure(PairingLabTransportError.CLOSED)
            }
        }

        val connectionDeadline = deadlineAfter(CONNECT_TIMEOUT_MS)
        try {
            setStage(WebRtcStage.FACTORY)
            createPeerConnection()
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

            setStage(WebRtcStage.LOCAL_ICE)
            val offer = createLocalOffer(connectionDeadline)
            val offerSdp = sanitizeLocalOfferSdp(offer.description)
                ?: throw transportFailure(PairingLabTransportError.IO)
            val offerJson = encodeSignal("offer", offerSdp)
            synchronized(stateLock) {
                throwIfTerminatedLocked()
                offerSent = true
            }
            val openSocket = synchronized(stateLock) {
                throwIfTerminatedLocked()
                webSocket ?: throw transportFailure(PairingLabTransportError.CLOSED)
            }
            if (!openSocket.send(offerJson)) throw transportFailure(PairingLabTransportError.IO)

            setStage(WebRtcStage.REMOTE_ANSWER)
            awaitState(connectionDeadline) { answerReceived }
            val answerSdp = synchronized(stateLock) {
                throwIfTerminatedLocked()
                remoteAnswer ?: throw transportFailure(PairingLabTransportError.IO)
            }
            if (!isSafeDataOnlySdp(answerSdp)) throw transportFailure(PairingLabTransportError.IO)
            applyRemoteAnswer(answerSdp, connectionDeadline)

            setStage(WebRtcStage.DATA_CHANNEL)
            awaitState(connectionDeadline) { dataChannelOpen }
            setStage(WebRtcStage.OPEN)
            closeSignalingAfterDataChannelOpen()
            synchronized(stateLock) { throwIfTerminatedLocked() }
        } catch (error: PairingLabTransportException) {
            terminate(error.error)
            throw error
        } catch (_: LinkageError) {
            terminate(PairingLabTransportError.IO)
            throw transportFailure(PairingLabTransportError.IO)
        } catch (_: Exception) {
            val error = currentFailureCode() ?: PairingLabTransportError.IO
            terminate(error)
            throw transportFailure(error)
        }
    }

    /** Sends one complete lane/length/offset-framed message with a bounded reliable queue. */
    override fun send(channel: Channel, frame: ByteArray, timeoutMillis: Long) {
        requireWorkerThread()
        if (frame.isEmpty() || frame.size > ProtocolLimits.MAX_FRAME_SIZE) {
            throw transportFailure(PairingLabTransportError.FRAME_TOO_LARGE)
        }
        if (timeoutMillis <= 0L) throw transportFailure(PairingLabTransportError.TIMEOUT)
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
                        dataChannel ?: throw transportFailure(PairingLabTransportError.CLOSED)
                    }
                    if (!current.send(DataChannel.Buffer(ByteBuffer.wrap(wireMessage), true))) {
                        throw transportFailure(PairingLabTransportError.IO)
                    }
                    sentFragments += 1
                    offset += chunkLength
                } finally {
                    wireMessage.fill(0)
                }
            }
        } catch (error: PairingLabTransportException) {
            if (sentFragments > 0 || error.error == PairingLabTransportError.IO) {
                terminate(error.error)
            }
            throw error
        } catch (_: Exception) {
            terminate(PairingLabTransportError.IO)
            throw transportFailure(PairingLabTransportError.IO)
        } finally {
            if (sendSlotAcquired) releaseSendSlot()
            payload.fill(0)
        }
    }

    /** Returns the next complete frame, or null when this receive call expires. */
    override fun receive(timeoutMillis: Long): LabTransportFrame? {
        requireWorkerThread()
        synchronized(stateLock) {
            if (incomingFrames.isNotEmpty()) return incomingFrames.removeFirst()
            throwIfTerminatedLocked()
            if (!dataChannelOpen) throw transportFailure(PairingLabTransportError.CLOSED)
            if (timeoutMillis <= 0L) return null
            val deadline = deadlineAfter(timeoutMillis)
            while (incomingFrames.isEmpty()) {
                if (remoteEof) throw transportFailure(PairingLabTransportError.CLOSED)
                throwIfTerminatedLocked()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) return null
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingLabTransportError.CANCELLED)
                }
            }
            if (remoteEof) {
                if (incomingFrames.isEmpty()) throw transportFailure(PairingLabTransportError.CLOSED)
            } else {
                throwIfTerminatedLocked()
            }
            return incomingFrames.removeFirst()
        }
    }

    /** Cancels the carrier and wakes blocked operations without waiting for native cleanup. */
    override fun cancel() = terminate(PairingLabTransportError.CANCELLED)

    /** Closes the carrier and wakes blocked operations without waiting for native cleanup. */
    override fun close() = terminate(PairingLabTransportError.CLOSED)

    override fun toString(): String = "DebugWebRtcTransport([redacted])"

    private fun createPeerConnection() {
        val factory = createFactory(applicationContext)
        if (!installFactory(factory)) {
            runCatching { factory.dispose() }
            throw currentFailure()
        }

        val configuration = PeerConnection.RTCConfiguration(emptyList()).apply {
            iceServers = emptyList()
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            iceCandidatePoolSize = 0
        }
        val peer = factory.createPeerConnection(configuration, MediaConstraints(), peerObserver)
            ?: throw transportFailure(PairingLabTransportError.IO)
        if (!installPeerConnection(peer)) {
            disposePeer(peer)
            throw currentFailure()
        }

        val init = DataChannel.Init().apply {
            ordered = true
            maxRetransmits = -1
            maxRetransmitTimeMs = -1
            protocol = ""
            negotiated = false
        }
        val channel = peer.createDataChannel(DATA_CHANNEL_LABEL, init)
            ?: throw transportFailure(PairingLabTransportError.IO)
        channel.registerObserver(newDataChannelObserver(channel))
        if (!installDataChannel(channel)) {
            disposeDataChannel(channel)
            throw currentFailure()
        }
    }

    private fun createLocalOffer(connectionDeadline: Long): SessionDescription {
        val peer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            peerConnection ?: throw transportFailure(PairingLabTransportError.CLOSED)
        }
        peer.createOffer(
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

                override fun onCreateFailure(error: String) = terminate(PairingLabTransportError.IO)

                override fun onSetFailure(error: String) = terminate(PairingLabTransportError.IO)
            },
            MediaConstraints(),
        )
        awaitState(connectionDeadline) { localOffer != null }
        val offer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            localOffer ?: throw transportFailure(PairingLabTransportError.IO)
        }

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

                override fun onCreateFailure(error: String) = terminate(PairingLabTransportError.IO)

                override fun onSetFailure(error: String) = terminate(PairingLabTransportError.IO)
            },
            offer,
        )

        val gatheringDeadline = minOf(connectionDeadline, deadlineAfter(ICE_GATHER_TIMEOUT_MS))
        awaitState(gatheringDeadline) { localDescriptionSet && gatheringComplete }
        val gathered = synchronized(stateLock) {
            throwIfTerminatedLocked()
            peerConnection?.localDescription ?: throw transportFailure(PairingLabTransportError.IO)
        }
        // connect() filters unsupported local interfaces before applying strict SDP validation.
        return gathered
    }

    private fun applyRemoteAnswer(sdp: String, connectionDeadline: Long) {
        val peer = synchronized(stateLock) {
            throwIfTerminatedLocked()
            peerConnection ?: throw transportFailure(PairingLabTransportError.CLOSED)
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

                override fun onCreateFailure(error: String) = terminate(PairingLabTransportError.IO)

                override fun onSetFailure(error: String) = terminate(PairingLabTransportError.IO)
            },
            SessionDescription(SessionDescription.Type.ANSWER, sdp),
        )
        awaitState(connectionDeadline) { remoteDescriptionSet }
    }

    private fun createOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .socketFactory(BoundedSocketFactory(SocketFactory.getDefault(), MAX_SIGNAL_SOCKET_BYTES))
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

    private fun signalingUrl(): String {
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
            throw transportFailure(PairingLabTransportError.IO)
        }
        return json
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

    /** Strict, bounded validation of the data-only SDP and every host/prflx ICE candidate. */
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

    /** Filters unsafe local interfaces before sending the offer; remote answers remain strict. */
    private fun sanitizeLocalOfferSdp(sdp: String): String? {
        val lines = splitSdpLines(sdp) ?: return null
        val mediaLines = lines.filter { it.startsWith("m=") }
        if (mediaLines.size != 1 || !isDataChannelMediaLine(mediaLines.single())) return null

        val safeLines = ArrayList<String>(lines.size)
        var candidateCount = 0
        for (line in lines) {
            when {
                line.startsWith("a=candidate:") -> {
                    if (isAllowedCandidate(line)) {
                        candidateCount += 1
                        if (candidateCount > MAX_CANDIDATES) return null
                        safeLines += line
                    }
                }
                line.startsWith("a=candidate") -> Unit
                else -> safeLines += line
            }
        }
        if (candidateCount == 0) return null
        val sanitized = safeLines.joinToString(separator = "\r\n", postfix = "\r\n")
        return sanitized.takeIf(::isSafeDataOnlySdp)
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
        if (line.length > MAX_CANDIDATE_LINE_CHARS) return false
        val fields = line.substring("a=candidate:".length).split(Regex("[ \\t]+"))
        if (fields.size < 8) return false
        if (!CANDIDATE_FOUNDATION.matches(fields[0]) || fields[1] != "1") return false
        if (!fields[2].equals("udp", ignoreCase = true)) return false
        val priority = fields[3].toLongOrNull() ?: return false
        if (priority !in 0L..MAX_UINT32) return false
        if (!DebugLanAddress.isAllowed(fields[4])) return false
        val portValue = fields[5].toIntOrNull() ?: return false
        if (portValue !in 1..65535 || !fields[6].equals("typ", ignoreCase = true)) return false
        val candidateType = fields[7].lowercase(Locale.ROOT)
        if (candidateType != "host" && candidateType != "prflx") return false
        if ((fields.size - 8) % 2 != 0) return false

        val extensionNames = HashSet<String>()
        var relatedAddress: String? = null
        var relatedPort: String? = null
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
                    if (!DebugLanAddress.isAllowed(value)) return false
                    relatedAddress = value
                }
                "rport" -> {
                    val related = value.toIntOrNull() ?: return false
                    if (related !in 1..65535) return false
                    relatedPort = value
                }
                else -> return false
            }
            index += 2
        }
        if ((relatedAddress == null) != (relatedPort == null)) return false
        if (candidateType == "host" && relatedAddress != null) return false
        return true
    }

    private fun closeSignalingAfterDataChannelOpen() {
        val socket = synchronized(stateLock) {
            if (closed || !dataChannelOpen) null else webSocket.also { webSocket = null }
        }
        socket?.close(WEBSOCKET_NORMAL_CLOSE, "")
    }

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

    private fun awaitState(deadline: Long, ready: () -> Boolean) {
        synchronized(stateLock) {
            while (true) {
                throwIfTerminatedLocked()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) throw transportFailure(PairingLabTransportError.TIMEOUT)
                if (ready()) return
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingLabTransportError.CANCELLED)
                }
            }
        }
    }

    private fun throwIfTerminatedLocked() {
        terminalError?.let { throw transportFailure(it) }
        if (closed) throw transportFailure(PairingLabTransportError.CLOSED)
    }

    private fun currentFailure(): PairingLabTransportException =
        transportFailure(currentFailureCode() ?: PairingLabTransportError.CLOSED)

    private fun currentFailureCode(): PairingLabTransportError? = synchronized(stateLock) { terminalError }

    private fun terminate(reason: PairingLabTransportError) {
        var failedStage = WebRtcStage.FACTORY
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
            terminalError = reason
            closed = true
            webSocketOpened = false
            localOffer = null
            remoteAnswer = null
            clearIncomingLocked()
            sessionIdBytes.fill(0)
            stateLock.notifyAll()

            CleanupResources(
                client = okHttpClient.also { okHttpClient = null },
                webSocket = webSocket.also { webSocket = null },
                dataChannel = dataChannel.also { dataChannel = null },
                peerConnection = peerConnection.also { peerConnection = null },
                factory = peerConnectionFactory.also { peerConnectionFactory = null },
            )
        }
        if (reason == PairingLabTransportError.IO || reason == PairingLabTransportError.TIMEOUT) {
            Log.w(LOG_TAG, "WebRTC ${failedStage.name} ${reason.name}")
        }
        scheduleCleanup(resources)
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
            terminate(PairingLabTransportError.IO)
        } else {
            resources?.let(::scheduleCleanup)
        }
    }

    private fun clearIncomingLocked() {
        incomingAssembly?.bytes?.fill(0)
        incomingAssembly = null
        while (incomingFrames.isNotEmpty()) incomingFrames.removeFirst().close()
    }

    private fun scheduleCleanup(resources: CleanupResources) {
        val worker = Thread({ cleanup(resources) }, "pairing-webrtc-cleanup").apply { isDaemon = true }
        try {
            worker.start()
        } catch (_: RuntimeException) {
            // A failed cleanup thread must never turn close/cancel into a blocking UI operation.
        }
    }

    private fun cleanup(resources: CleanupResources) {
        runCatching { resources.webSocket?.cancel() }
        resources.dataChannel?.let { channel ->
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
            throw transportFailure(PairingLabTransportError.IO)
        }
    }

    private fun setStage(value: WebRtcStage) {
        synchronized(stateLock) {
            if (!closed) stage = value
        }
    }

    private fun acquireSendSlot(deadline: Long) {
        synchronized(stateLock) {
            while (sendInProgress) {
                throwIfTerminatedLocked()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0L) throw transportFailure(PairingLabTransportError.TIMEOUT)
                try {
                    waitNanos(stateLock, remaining)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw transportFailure(PairingLabTransportError.CANCELLED)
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

    private fun terminateFromCallback(error: PairingLabTransportError) = terminate(error)

    private val signalingListener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: okhttp3.Response) {
            var reject = false
            synchronized(stateLock) {
                if (closed || (this@DebugWebRtcTransport.webSocket != null &&
                    this@DebugWebRtcTransport.webSocket !== webSocket)
                ) {
                    reject = true
                } else {
                    this@DebugWebRtcTransport.webSocket = webSocket
                    webSocketOpened = true
                    stateLock.notifyAll()
                }
            }
            if (reject) webSocket.cancel()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closed) return
            val answer = parseAnswerSignal(text)
            if (answer == null || !isSafeDataOnlySdp(answer)) {
                terminateFromCallback(PairingLabTransportError.IO)
                return
            }
            var rejected = false
            synchronized(stateLock) {
                if (closed) return
                if (this@DebugWebRtcTransport.webSocket !== webSocket || !offerSent || answerReceived) {
                    rejected = true
                } else {
                    answerReceived = true
                    remoteAnswer = answer
                    stateLock.notifyAll()
                }
            }
            if (rejected) terminateFromCallback(PairingLabTransportError.IO)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!closed) terminateFromCallback(PairingLabTransportError.IO)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            val acceptedAnswer = synchronized(stateLock) { !closed && answerReceived }
            if (!closed && (!acceptedAnswer || code != WEBSOCKET_NORMAL_CLOSE)) {
                terminateFromCallback(PairingLabTransportError.IO)
            } else if (acceptedAnswer) {
                webSocket.close(code, "")
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            val acceptedAnswer = synchronized(stateLock) { !closed && answerReceived }
            if (!closed && (!acceptedAnswer || code != WEBSOCKET_NORMAL_CLOSE)) {
                terminateFromCallback(PairingLabTransportError.IO)
            }
        }

        override fun onFailure(webSocket: WebSocket, error: Throwable, response: okhttp3.Response?) {
            val acceptedAnswer = synchronized(stateLock) { !closed && answerReceived }
            if (!closed && !acceptedAnswer) terminateFromCallback(PairingLabTransportError.IO)
        }
    }

    private val peerObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit

        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            if (closed) return
            when (state) {
                PeerConnection.IceConnectionState.FAILED ->
                    terminateFromCallback(PairingLabTransportError.IO)
                PeerConnection.IceConnectionState.CLOSED -> markRemoteEof()
                else -> Unit
            }
        }

        override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
            if (closed) return
            when (state) {
                PeerConnection.PeerConnectionState.FAILED ->
                    terminateFromCallback(PairingLabTransportError.IO)
                PeerConnection.PeerConnectionState.CLOSED -> markRemoteEof()
                else -> Unit
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit

        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
            synchronized(stateLock) {
                if (!closed && state == PeerConnection.IceGatheringState.COMPLETE) {
                    gatheringComplete = true
                    stateLock.notifyAll()
                }
            }
        }

        override fun onIceCandidate(candidate: IceCandidate) {
            var excessive = false
            synchronized(stateLock) {
                if (!closed) {
                    candidateEventCount += 1
                    excessive = candidateEventCount > MAX_CANDIDATES
                }
            }
            if (excessive) terminateFromCallback(PairingLabTransportError.IO)
        }

        override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit

        override fun onAddStream(stream: org.webrtc.MediaStream) = Unit

        override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit

        override fun onDataChannel(channel: DataChannel) {
            if (!closed) {
                terminateFromCallback(PairingLabTransportError.IO)
            }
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
            if (!buffer.binary) {
                terminateFromCallback(PairingLabTransportError.IO)
                return
            }
            val source = buffer.data.asReadOnlyBuffer()
            if (source.remaining() !in (FRAME_HEADER_SIZE + 1)..DATA_CHANNEL_MESSAGE_LIMIT) {
                terminateFromCallback(PairingLabTransportError.FRAME_TOO_LARGE)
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

    private fun receiveFragment(message: ByteArray): PairingLabTransportError? {
        if (message.size !in (FRAME_HEADER_SIZE + 1)..DATA_CHANNEL_MESSAGE_LIMIT) {
            return PairingLabTransportError.FRAME_TOO_LARGE
        }
        val input = ByteBuffer.wrap(message).order(ByteOrder.BIG_ENDIAN)
        val lane = when (input.get()) {
            CONTROL_LANE -> Channel.CONTROL
            DATA_LANE -> Channel.DATA
            else -> return PairingLabTransportError.IO
        }
        val total = input.int.toLong() and MAX_UINT32
        val offset = input.int.toLong() and MAX_UINT32
        if (total !in 1L..ProtocolLimits.MAX_FRAME_SIZE.toLong()) {
            return PairingLabTransportError.FRAME_TOO_LARGE
        }
        if (offset >= total) return PairingLabTransportError.IO
        val payloadLength = message.size - FRAME_HEADER_SIZE
        val expectedLength = minOf(MAX_CHUNK_SIZE.toLong(), total - offset).toInt()
        if (payloadLength != expectedLength) return PairingLabTransportError.IO

        synchronized(stateLock) {
            if (closed) return null
            val existing = incomingAssembly
            if (existing == null) {
                if (offset != 0L) return PairingLabTransportError.IO
                if (incomingFrames.size >= MAX_QUEUED_FRAMES) return PairingLabTransportError.IO
                val bytes = ByteArray(total.toInt())
                System.arraycopy(message, FRAME_HEADER_SIZE, bytes, 0, payloadLength)
                if (payloadLength == total.toInt()) {
                    if (!enqueueCompleteFrame(lane, bytes)) return PairingLabTransportError.IO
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
                return PairingLabTransportError.IO
            }
            System.arraycopy(message, FRAME_HEADER_SIZE, existing.bytes, existing.nextOffset, payloadLength)
            existing.nextOffset += payloadLength
            existing.fragmentCount += 1
            if (existing.nextOffset == existing.total) {
                incomingAssembly = null
                if (!enqueueCompleteFrame(existing.channel, existing.bytes)) {
                    existing.bytes.fill(0)
                    return PairingLabTransportError.IO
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
            incomingFrames.addLast(LabTransportFrame(channel, bytes))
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
        FACTORY,
        WEBSOCKET,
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

    private fun transportFailure(error: PairingLabTransportError) = PairingLabTransportException(error)

    private fun deadlineAfter(timeoutMillis: Long): Long {
        val now = System.nanoTime()
        val duration = TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        return if (duration > 0L && now > Long.MAX_VALUE - duration) Long.MAX_VALUE else now + duration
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
        private const val DATA_CHANNEL_LABEL = "kryptopass-v1"
        private const val SIGNALING_PATH_PREFIX = "/kp/lan/v1/"
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val ICE_GATHER_TIMEOUT_MS = 15_000L
        private const val WEBSOCKET_TIMEOUT_MS = 10_000L
        private const val SEND_TIMEOUT_MS = 10_000L
        private const val MAX_SIGNAL_BYTES = 256 * 1024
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
        private val SIGNAL_FIELDS = setOf("v", "type", "sdp")
        private val CANDIDATE_FOUNDATION = Regex("[A-Za-z0-9+/_-]{1,32}")
        private val ICE_UFRAG = Regex("[A-Za-z0-9+/_-]{4,256}")
        private val initializationLock = Any()
        @Volatile
        private var webRtcInitialized = false

        private fun createFactory(context: Context): PeerConnectionFactory {
            synchronized(initializationLock) {
                if (!webRtcInitialized) {
                    PeerConnectionFactory.initialize(
                        PeerConnectionFactory.InitializationOptions.builder(context)
                            .createInitializationOptions(),
                    )
                    Logging.enableLogToDebugOutput(Logging.Severity.LS_NONE)
                    webRtcInitialized = true
                }
            }
            return PeerConnectionFactory.builder().createPeerConnectionFactory()
        }

        /** Socket wrapper enforcing a total inbound signaling budget before OkHttp parses it. */
        private class BoundedSocketFactory(
            private val delegate: SocketFactory,
            private val inboundLimit: Long,
        ) : SocketFactory() {
            override fun createSocket(): Socket = bounded(delegate.createSocket())

            override fun createSocket(host: String, port: Int): Socket =
                bounded(delegate.createSocket(host, port))

            override fun createSocket(
                host: String,
                port: Int,
                localAddress: InetAddress,
                localPort: Int,
            ): Socket = bounded(delegate.createSocket(host, port, localAddress, localPort))

            override fun createSocket(address: InetAddress, port: Int): Socket =
                bounded(delegate.createSocket(address, port))

            override fun createSocket(
                address: InetAddress,
                port: Int,
                localAddress: InetAddress,
                localPort: Int,
            ): Socket = bounded(delegate.createSocket(address, port, localAddress, localPort))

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
