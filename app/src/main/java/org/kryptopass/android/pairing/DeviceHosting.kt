package org.kryptopass.android.pairing

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.kryptopass.peers.HostNegotiation
import org.kryptopass.peers.LanSignalingServer
import org.kryptopass.peers.SignalingSocket

/** Where a peer that paired through a relay comes back to. Routing data, not a secret. */
internal data class HostedRoom(val peerIdHex: String, val relayOrigin: String, val roomHex: String)

/** The relay rooms this device holds for its peers, one per peer. */
internal class HostedRoomStore(context: Context, profileName: String) {
    private val preferences = context.getSharedPreferences("kryptopass-hosted-rooms-$profileName", Context.MODE_PRIVATE)

    fun save(room: HostedRoom): Boolean = preferences.edit()
        .putString(room.peerIdHex, JSONObject().put("relay", room.relayOrigin).put("room", room.roomHex).toString())
        .commit()

    fun all(): List<HostedRoom> = preferences.all.mapNotNull { (peer, value) ->
        val text = value as? String ?: return@mapNotNull null
        runCatching {
            val json = JSONObject(text)
            HostedRoom(peer, json.getString("relay"), json.getString("room"))
        }.getOrNull()
    }

    fun get(peerIdHex: String): HostedRoom? = all().firstOrNull { it.peerIdHex == peerIdHex }

    fun remove(peerIdHex: String): Boolean = preferences.edit().remove(peerIdHex).commit()

    fun clear(): Boolean = preferences.edit().clear().commit()
}

/** The host's signaling connection to a relay room, as a blocking socket. */
internal class RelayHostSocket(client: OkHttpClient, url: String) : SignalingSocket {
    private val LOG_TAG = DeviceHosting.LOG_TAG
    private val incoming = LinkedBlockingQueue<String>()
    private val closed = AtomicBoolean(false)
    private val socket: WebSocket = client.newWebSocket(
        Request.Builder().url(url).build(),
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(LOG_TAG, "Relay host socket open http=${response.code}")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.length > MAX_MESSAGE_CHARS || incoming.size >= MAX_QUEUED) {
                    Log.w(LOG_TAG, "Relay host socket dropped chars=${text.length} queued=${incoming.size}")
                    close()
                } else {
                    incoming.put(text)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(LOG_TAG, "Relay host socket closing code=$code reason=${reason.take(80)}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.i(LOG_TAG, "Relay host socket closed code=$code reason=${reason.take(80)}")
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(LOG_TAG, "Relay host socket failed http=${response?.code} error=${t.javaClass.simpleName}: ${t.message?.take(120)} cause=${t.cause?.javaClass?.simpleName}")
                close()
            }
        },
    )

    override fun receiveText(timeoutMillis: Long): String? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (true) {
            incoming.poll(POLL_MILLIS, TimeUnit.MILLISECONDS)?.let { return it }
            if (closed.get() || System.nanoTime() >= deadline) return null
        }
    }

    override fun sendText(text: String) {
        if (closed.get() || !socket.send(text)) throw java.io.IOException("signal_send")
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) socket.cancel()
    }

    private companion object {
        const val MAX_MESSAGE_CHARS = 256 * 1024
        const val MAX_QUEUED = 8
        const val POLL_MILLIS = 200L
    }
}

/**
 * Keeps this device reachable by the peers it already trusts, the same role Desktop's host plays:
 * a LAN listener announced through mDNS, plus the relay rooms it holds. It only ever opens a route.
 * Noise authenticates whoever arrives, and new devices only come in through an invitation.
 */
internal class DeviceHosting(
    context: Context,
    private val privacy: NetworkPrivacyController,
    private val rooms: HostedRoomStore,
    private val guests: Guests,
) {
    interface Guests {
        /** Whether this device should take a resume from [deviceId] right now. */
        fun acceptsResume(deviceId: ByteArray): Boolean

        /** The local id to announce, or null without an identity. */
        fun localDeviceIdHex(): String?

        /** Takes over the route; the future ends when the attempt does. */
        fun resume(negotiation: HostNegotiation, deviceId: ByteArray, relayOrigin: String?): CompletableFuture<Unit>
    }

    private val appContext = context.applicationContext
    private val lock = Any()
    private var running: Run? = null

    private inner class Run {
        val stop = AtomicBoolean(false)
        val closers = java.util.concurrent.ConcurrentLinkedQueue<AutoCloseable>()
        val threads = ArrayList<Thread>()

        fun thread(name: String, body: () -> Unit) {
            threads += Thread({
                try {
                    body()
                } catch (failure: Exception) {
                    Log.w(LOG_TAG, "Hosting $name stopped reason=${failure.javaClass.simpleName}")
                }
            }, "kp-host-$name").apply {
                isDaemon = true
                start()
            }
        }

        fun pause(millis: Long) {
            val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis)
            while (!stop.get() && System.nanoTime() < until) Thread.sleep(POLL_MILLIS)
        }

        fun close() {
            stop.set(true)
            closers.forEach { runCatching { it.close() } }
            threads.forEach { it.interrupt() }
        }
    }

    /** Starts or stops listening; repeating the current state does nothing. */
    fun setActive(active: Boolean) {
        synchronized(lock) {
            if (active == (running != null)) return
            running?.close()
            running = null
            if (!active) return
            running = Run().also { run ->
                Log.i(LOG_TAG, "Hosting started rooms=${rooms.all().size}")
                run.thread("lan") { lanLoop(run) }
                rooms.all().forEach { room -> startRoom(run, room) }
            }
        }
    }

    /** Stops holding the room of [peerIdHex], or every room for null. */
    fun forgetRooms(peerIdHex: String?) {
        if (peerIdHex == null) rooms.clear() else rooms.remove(peerIdHex)
        synchronized(lock) {
            if (running != null) {
                setActive(false)
                setActive(true)
            }
        }
    }

    /** A room created by a pairing just now starts being held immediately. */
    fun addRoom(room: HostedRoom): Boolean {
        val saved = rooms.save(room)
        if (!saved) {
            Log.w(LOG_TAG, "Hosting room not saved peer=${room.peerIdHex.take(8)}")
            return false
        }
        synchronized(lock) { running?.let { startRoom(it, room) } }
        return true
    }

    /** The room this device holds for [peerIdHex], if any. */
    fun roomFor(peerIdHex: String): HostedRoom? = rooms.get(peerIdHex)

    private fun startRoom(run: Run, room: HostedRoom) = run.thread("room") { roomLoop(run, room) }

    private fun lanLoop(run: Run) {
        while (!run.stop.get()) {
            val capture = privacy.captureLan(null)
            val address = capture?.network?.let { localLanAddress(appContext, it) }
            val local = guests.localDeviceIdHex()
            if (address == null || local == null || !hasLanPermission(appContext)) {
                run.pause(IDLE_RETRY_MILLIS)
                continue
            }
            val server = try {
                LanSignalingServer(address)
            } catch (failure: java.io.IOException) {
                Log.w(LOG_TAG, "Hosting LAN bind failed reason=${failure.javaClass.simpleName}")
                run.pause(IDLE_RETRY_MILLIS)
                continue
            }
            run.closers += server
            val announcement = announce(local, server.port)
            Log.i(LOG_TAG, "Hosting LAN listener ready port=${server.port}")
            try {
                while (!run.stop.get() && privacy.isLanCurrent(capture)) {
                    var requested: ByteArray? = null
                    val connection = server.accept(ACCEPT_SLICE_MILLIS) { path ->
                        requested = HostNegotiation.resumePathDevice(path)
                        requested?.let(guests::acceptsResume) == true
                    } ?: continue
                    Log.i(LOG_TAG, "Hosting LAN resume accepted")
                    val negotiation = HostNegotiation(connection)
                    guests.resume(negotiation, checkNotNull(requested), null)
                }
            } catch (failure: java.io.IOException) {
                Log.i(LOG_TAG, "Hosting LAN listener restarting reason=${failure.javaClass.simpleName}")
            } finally {
                announcement?.close()
                server.close()
                run.closers.remove(server)
            }
        }
    }

    private fun announce(localDeviceIdHex: String, port: Int): AutoCloseable? {
        val manager = appContext.getSystemService(NsdManager::class.java) ?: return null
        val service = NsdServiceInfo().apply {
            serviceName = "kryptopass-resume-" + localDeviceIdHex.take(16)
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("v", "1")
            setAttribute("transport", "webrtc")
            setAttribute("mode", "resume")
            setAttribute("device", localDeviceIdHex)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {
                Log.w(LOG_TAG, "Hosting mDNS registration failed code=$code")
            }

            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
        }
        return try {
            manager.registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
            AutoCloseable { runCatching { manager.unregisterService(listener) } }
        } catch (failure: RuntimeException) {
            Log.w(LOG_TAG, "Hosting mDNS unavailable reason=${failure.javaClass.simpleName}")
            null
        }
    }

    private fun roomLoop(run: Run, room: HostedRoom) {
        var failures = 0
        while (!run.stop.get()) {
            val capture = privacy.captureInternet()
            if (capture == null) {
                run.pause(IDLE_RETRY_MILLIS)
                continue
            }
            val socket = RelayHostSocket(relayClient(capture.network), hostUrl(room))
            run.closers += socket
            val negotiation = HostNegotiation(socket)
            val outcome = runCatching {
                val device = negotiation.awaitRelayGuest(ROOM_WAIT_MILLIS) { candidate ->
                    candidate.toLowerHex() == room.peerIdHex && guests.acceptsResume(candidate)
                }
                Log.i(LOG_TAG, "Hosting relay resume accepted")
                guests.resume(negotiation, device, room.relayOrigin).get(ATTEMPT_LIMIT_MILLIS, TimeUnit.MILLISECONDS)
            }
            runCatching { negotiation.close() }
            run.closers.remove(socket)
            failures = if (outcome.isSuccess) 0 else failures + 1
            // A quiet room is normal, so only back off gently; the relay also rate-limits.
            run.pause((ROOM_RETRY_MILLIS * (1L shl failures.coerceAtMost(4))).coerceAtMost(ROOM_RETRY_MAX_MILLIS))
        }
    }

    companion object {
        const val LOG_TAG = "KryptoPassPairing"
        private const val SERVICE_TYPE = "_kryptopass._tcp."
        private const val POLL_MILLIS = 100L
        private const val IDLE_RETRY_MILLIS = 5_000L
        private const val ACCEPT_SLICE_MILLIS = 5_000L
        private const val ROOM_WAIT_MILLIS = 60_000L
        private const val ROOM_RETRY_MILLIS = 2_000L
        private const val ROOM_RETRY_MAX_MILLIS = 60_000L
        private const val ATTEMPT_LIMIT_MILLIS = 150_000L

        fun hostUrl(room: HostedRoom) = "${room.relayOrigin.trimEnd('/')}/kp/relay/v1/${room.roomHex}/host"

        fun relayClient(network: Network): OkHttpClient = OkHttpClient.Builder()
            .socketFactory(network.socketFactory)
            .dns { hostname -> network.getAllByName(hostname).toList() }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .build()

        /** The device's private IPv4 address on [network], the one peers there can reach. */
        fun localLanAddress(context: Context, network: Network): InetAddress? =
            context.getSystemService(ConnectivityManager::class.java)
                ?.getLinkProperties(network)
                ?.linkAddresses
                ?.map { it.address }
                ?.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }

        fun hasLanPermission(context: Context): Boolean {
            val permission = when {
                Build.VERSION.SDK_INT >= 37 -> "android.permission.ACCESS_LOCAL_NETWORK"
                Build.VERSION.SDK_INT == 36 -> "android.permission.NEARBY_WIFI_DEVICES"
                else -> return true
            }
            return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }

        private fun ByteArray.toLowerHex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
