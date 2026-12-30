package org.kryptopass.transport

import org.kryptopass.net.LanAddress
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/** One service instance named by an mDNS answer. Everything in it is untrusted. */
data class MdnsInstance(
    val name: String,
    val port: Int,
    val addresses: List<String>,
    val attributes: Map<String, String>,
    /** The instance said it is leaving. */
    val leaving: Boolean,
)

/** The few DNS messages (RFC 6762) needed to find one service type. */
object MdnsMessage {
    private const val TYPE_A = 1
    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16
    private const val TYPE_AAAA = 28
    private const val TYPE_SRV = 33
    private const val MAX_RECORDS = 64
    private const val MAX_POINTERS = 16

    /** A PTR question for [type] that asks for a unicast answer. */
    fun question(type: String): ByteArray = ByteArrayOutputStream().apply {
        write(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        type.trim('.').split('.').forEach { label ->
            write(label.length)
            write(label.toByteArray(Charsets.US_ASCII))
        }
        write(byteArrayOf(0, 0, TYPE_PTR.toByte(), 0x80.toByte(), 1))
    }.toByteArray()

    /** The instances of [type] an answer describes completely; empty for anything malformed. */
    fun instances(packet: ByteArray, length: Int, type: String): List<MdnsInstance> = try {
        parse(ByteBuffer.wrap(packet, 0, length).slice(), "." + type.trim('.').lowercase())
    } catch (_: RuntimeException) {
        emptyList()
    }

    private class Service(val port: Int, val host: String, val ttl: Long)

    private fun parse(data: ByteBuffer, suffix: String): List<MdnsInstance> {
        val flags = data.getShort(2).toInt()
        if (flags and 0x8000 == 0) return emptyList()
        val questions = data.getShort(4).toInt() and 0xffff
        val records = (6..10 step 2).sumOf { data.getShort(it).toInt() and 0xffff }
        if (questions > MAX_RECORDS || records > MAX_RECORDS) return emptyList()
        data.position(12)
        repeat(questions) { name(data); data.position(data.position() + 4) }

        val services = LinkedHashMap<String, Service>()
        val texts = HashMap<String, Map<String, String>>()
        val addresses = HashMap<String, MutableList<String>>()
        val names = HashMap<String, String>()
        val left = HashSet<String>()
        repeat(records) {
            val owner = name(data)
            val type = data.short.toInt() and 0xffff
            data.short
            val ttl = data.int.toLong() and 0xffffffffL
            val size = data.short.toInt() and 0xffff
            val end = data.position() + size
            require(end <= data.limit())
            val key = owner.lowercase()
            when (type) {
                TYPE_PTR -> if (ttl == 0L) left += name(data).also { names[it.lowercase()] = it }.lowercase()
                TYPE_SRV -> {
                    data.int
                    val port = data.short.toInt() and 0xffff
                    names[key] = owner
                    services[key] = Service(port, name(data).lowercase(), ttl)
                }
                TYPE_TXT -> texts[key] = text(data, end)
                TYPE_A, TYPE_AAAA -> if (size == 4 || size == 16) {
                    val address = InetAddress.getByAddress(ByteArray(size).also(data::get)).hostAddress
                    if (address != null) addresses.getOrPut(key) { mutableListOf() } += address
                }
            }
            data.position(end)
        }
        return (services.keys + left).filter { it.endsWith(suffix) && it.length > suffix.length }.map { key ->
            val service = services[key]
            MdnsInstance(
                name = names.getValue(key).dropLast(suffix.length),
                port = service?.port ?: 0,
                addresses = service?.let { addresses[it.host] }.orEmpty(),
                attributes = texts[key].orEmpty(),
                leaving = service == null || service.ttl == 0L || key in left,
            )
        }
    }

    private fun text(data: ByteBuffer, end: Int): Map<String, String> = buildMap {
        while (data.position() < end) {
            val size = data.get().toInt() and 0xff
            require(data.position() + size <= end)
            val entry = String(ByteArray(size).also(data::get), Charsets.UTF_8)
            val separator = entry.indexOf('=')
            if (separator > 0) putIfAbsent(entry.take(separator), entry.drop(separator + 1))
        }
    }

    /** Reads a possibly compressed name and leaves [data] right after it. */
    private fun name(data: ByteBuffer): String {
        val labels = StringBuilder()
        var after = -1
        var pointers = 0
        while (true) {
            val size = data.get().toInt() and 0xff
            when {
                size == 0 -> {
                    if (after >= 0) data.position(after)
                    return labels.toString()
                }
                size and 0xc0 == 0xc0 -> {
                    val target = (size and 0x3f shl 8) or (data.get().toInt() and 0xff)
                    if (after < 0) after = data.position()
                    require(++pointers <= MAX_POINTERS)
                    data.position(target)
                }
                else -> {
                    require(size < 64 && labels.length + size < 256)
                    if (labels.isNotEmpty()) labels.append('.')
                    labels.append(String(ByteArray(size).also(data::get), Charsets.UTF_8))
                }
            }
        }
    }
}

/**
 * Asks the LAN for a service type without Android's discovery service, which can stop sending
 * queries for every app after the Wi-Fi changes. Answers come back to this socket alone, so no
 * multicast reception is needed.
 */
class MdnsQuery(
    private val type: String,
    private val onAnswer: (instance: MdnsInstance, sender: String) -> Unit,
) : Closeable {
    @Volatile private var closed = false
    @Volatile private var socket: DatagramSocket? = null
    /** The last attempt to ask the LAN failed. */
    @Volatile var failing = false
        private set

    fun start() {
        Thread(::run, "kp-mdns-query").apply { isDaemon = true }.start()
    }

    private fun run() {
        var round = 0
        while (!closed) {
            try {
                DatagramSocket().use { current ->
                    socket = current
                    while (!closed) {
                        ask(current)
                        failing = false
                        if (round == 0) Log.i(LOG_TAG, "Direct mDNS query sent")
                        listen(current, INTERVALS_MS[round.coerceAtMost(INTERVALS_MS.lastIndex)])
                        round++
                    }
                }
            } catch (failure: Exception) {
                if (closed) return
                failing = true
                // Android refuses it with the app in the background or without the LAN permission.
                if (round == 0) Log.w(LOG_TAG, "Direct mDNS query failed reason=${failure.javaClass.simpleName}: ${failure.message?.take(60)}")
                round++
                runCatching { Thread.sleep(RETRY_MS) }
            }
        }
    }

    private fun ask(current: DatagramSocket) {
        val question = MdnsMessage.question(type)
        current.send(DatagramPacket(question, question.size, InetAddress.getByAddress(GROUP), PORT))
    }

    private fun listen(current: DatagramSocket, millis: Long) {
        val deadline = System.nanoTime() + millis * 1_000_000
        val buffer = ByteArray(MAX_PACKET)
        while (!closed) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return
            current.soTimeout = left.toInt().coerceAtLeast(1)
            val packet = DatagramPacket(buffer, buffer.size)
            try { current.receive(packet) } catch (_: SocketTimeoutException) { return }
            val sender = packet.address?.hostAddress ?: continue
            if (!LanAddress.isAllowed(sender)) continue
            MdnsMessage.instances(packet.data, packet.length, type).forEach { onAnswer(it, sender) }
        }
    }

    override fun close() {
        closed = true
        socket?.close()
    }

    private companion object {
        const val LOG_TAG = "KryptoPassLan"
        const val PORT = 5353
        const val MAX_PACKET = 9000
        const val RETRY_MS = 5_000L
        val GROUP = byteArrayOf(224.toByte(), 0, 0, 251.toByte())
        val INTERVALS_MS = longArrayOf(1_000L, 2_000L, 4_000L, 10_000L)
    }
}
