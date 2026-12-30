package org.kryptopass.connection

import org.kryptopass.net.LanEnd
import org.kryptopass.net.PassAnswer
import org.kryptopass.net.Passes
import org.kryptopass.transport.androidNetwork
import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadLocalRandom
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

/** The rooms that are of no use with what is chosen now. Without knowing it, none; with no server that can be used, all. */
internal fun roomsToDrop(rooms: List<HostedRoom>, choices: Choices?): List<HostedRoom> =
    if (choices == null) emptyList() else rooms.filter { it.relayOrigin != choices.server }

/** The relay rooms this device holds for its peers, one per peer. */
internal class HostedRoomStore(context: Context, profileName: String) {
    private val preferences = context.getSharedPreferences("kryptopass-hosted-rooms-$profileName", Context.MODE_PRIVATE)

    @Synchronized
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

    /** Removes what [select] picks, with no [save] in between: a room just made is never taken for the one it replaces. */
    @Synchronized
    fun drop(select: (List<HostedRoom>) -> List<HostedRoom>): Boolean {
        val editor = preferences.edit()
        select(all()).forEach { editor.remove(it.peerIdHex) }
        return editor.commit()
    }
}

/**
 * The host's signaling connection to a relay room, as a blocking socket. A long wait ends as soon
 * as [keepWaiting], asked every few seconds, says the room is no longer wanted.
 */
internal class RelayHostSocket(
    client: OkHttpClient,
    url: String,
    private val keepWaiting: () -> Boolean = { true },
) : SignalingSocket {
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
            val left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (left <= 0) return null
            val text = incoming.poll(left.coerceAtMost(KEEP_CHECK_MILLIS), TimeUnit.MILLISECONDS)
            when {
                text === CLOSED -> {
                    incoming.put(CLOSED)
                    return null
                }
                text != null -> return text
                !keepWaiting() -> return null
            }
        }
    }

    override fun sendText(text: String) {
        if (closed.get() || !socket.send(text)) throw java.io.IOException("signal_send")
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            socket.cancel()
            incoming.put(CLOSED)
        }
    }

    private companion object {
        const val MAX_MESSAGE_CHARS = 256 * 1024
        const val MAX_QUEUED = 8
        const val KEEP_CHECK_MILLIS = 5_000L

        /** Wakes the reader when the socket closes; told apart by identity, never by content. */
        val CLOSED = String(charArrayOf('c'))
    }
}

/**
 * Keeps this device reachable by the peers it already trusts, the same role Desktop's host plays:
 * a LAN listener announced through mDNS, plus the relay rooms it holds. It only ever opens a route.
 * Noise authenticates whoever arrives, and new devices only come in through an invitation.
 */
internal class DeviceHosting(
    context: Context,
    private val passes: Passes,
    /** The server of this moment. */
    private val server: () -> String?,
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
    fun forgetRooms(peerIdHex: String?): Boolean {
        val removed = if (peerIdHex == null) rooms.clear() else rooms.remove(peerIdHex)
        restart()
        return removed
    }

    /** The server changed. What is chosen is asked here and now: who noticed the change may be one behind. */
    fun dropRoomsOfOtherServers(choices: () -> Choices?) {
        if (!rooms.drop { roomsToDrop(it, choices()) }) Log.w(LOG_TAG, "Hosting rooms of other servers not removed")
        // Whoever waits in an old one stops, also if its room was already replaced.
        restart()
    }

    private fun restart() {
        synchronized(lock) {
            if (running != null) {
                setActive(false)
                setActive(true)
            }
        }
    }

    /** A room created by a pairing just now starts being held immediately. */
    fun addRoom(room: HostedRoom): Boolean = synchronized(lock) {
        // Saved and started together: a restart in between would leave two threads in the same room.
        val saved = rooms.save(room)
        if (saved) running?.let { startRoom(it, room) } else Log.w(LOG_TAG, "Hosting room not saved peer=${room.peerIdHex.take(8)}")
        saved
    }

    /** The room this device holds for [peerIdHex], if any. */
    fun roomFor(peerIdHex: String): HostedRoom? = rooms.get(peerIdHex)

    private fun startRoom(run: Run, room: HostedRoom) = run.thread("room") { roomLoop(run, room) }

    private fun lanLoop(run: Run) {
        while (!run.stop.get()) {
            val pass = (passes.lan(null) as? PassAnswer.Given)?.pass
            val address = (pass?.end as? LanEnd.ListenAt)?.at
            val local = guests.localDeviceIdHex()
            if (pass == null || address == null || local == null) {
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
                while (!run.stop.get() && passes.holds(pass)) {
                    var requested: ByteArray? = null
                    val connection = server.accept(ACCEPT_SLICE_MILLIS) { path ->
                        requested = HostNegotiation.resumePathDevice(path)
                        // The pass can have ended since the last look, and who calls then gets no answer.
                        requested?.let(guests::acceptsResume) == true && passes.holds(pass)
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
            // A room of another server, or with none that can be used, is not waited in.
            val answer = if (server() == room.relayOrigin) passes.internet() else null
            val pass = (answer as? PassAnswer.Given)?.pass
            if (pass == null) {
                run.pause(IDLE_RETRY_MILLIS)
                continue
            }
            val socket = RelayHostSocket(relayClient(pass.androidNetwork()), hostUrl(room)) {
                !run.stop.get() && passes.holds(pass) && server() == room.relayOrigin
            }
            run.closers += socket
            // Closing before it was listed would have missed it.
            if (run.stop.get()) socket.close()
            val negotiation = HostNegotiation(socket)
            val started = System.nanoTime()
            var paired = false
            val outcome = runCatching {
                negotiation.awaitReady(ROOM_WAIT_MILLIS + randomUpTo(ROOM_WAIT_SPREAD_MILLIS))
                paired = true
                val device = negotiation.receiveRequest(REQUEST_WAIT_MILLIS) { candidate ->
                    candidate.toLowerHex() == room.peerIdHex && guests.acceptsResume(candidate) &&
                        passes.holds(pass) && server() == room.relayOrigin
                }
                Log.i(LOG_TAG, "Hosting relay resume accepted")
                guests.resume(negotiation, device, room.relayOrigin).get(ATTEMPT_LIMIT_MILLIS, TimeUnit.MILLISECONDS)
            }
            runCatching { negotiation.close() }
            run.closers.remove(socket)
            if (run.stop.get()) break
            val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            val networkChanged = !passes.holds(pass)
            // Nobody coming is normal, and a wait that lasted proves the relay works.
            val quiet = !paired && (networkChanged || waited >= QUIET_WAIT_MILLIS)
            failures = if (outcome.isSuccess || quiet) 0 else failures + 1
            Log.i(
                LOG_TAG,
                "Hosting room ended paired=$paired quiet=$quiet network_changed=$networkChanged " +
                    "waited_s=${waited / 1_000} failures=$failures reason=${outcome.exceptionOrNull()?.message?.take(40)}",
            )
            if (quiet && !networkChanged) {
                // A restarting relay drops every device at once; they return over this time.
                run.pause(ROOM_RETRY_MILLIS + randomUpTo(ROOM_RETURN_SPREAD_MILLIS))
            } else {
                run.pause((ROOM_RETRY_MILLIS * (1L shl failures.coerceAtMost(5))).coerceAtMost(ROOM_RETRY_MAX_MILLIS))
            }
        }
    }

    companion object {
        const val LOG_TAG = "KryptoPassPairing"
        private const val SERVICE_TYPE = "_kryptopass._tcp."
        private const val POLL_MILLIS = 100L
        private const val IDLE_RETRY_MILLIS = 5_000L
        private const val ACCEPT_SLICE_MILLIS = 5_000L

        /** One stay in a room, plus a random part. The relay ends any stay at six hours. */
        private const val ROOM_WAIT_MILLIS = 3 * 60 * 60_000L
        private const val ROOM_WAIT_SPREAD_MILLIS = 2 * 60 * 60_000L
        private const val REQUEST_WAIT_MILLIS = 30_000L
        private const val QUIET_WAIT_MILLIS = 60_000L
        private const val ROOM_RETURN_SPREAD_MILLIS = 10_000L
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
            // Proxies drop a connection that stays silent for about 100 seconds.
            .pingInterval(45, TimeUnit.SECONDS)
            .build()

        private fun randomUpTo(millis: Long): Long = ThreadLocalRandom.current().nextLong(millis + 1)

        private fun ByteArray.toLowerHex() = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
