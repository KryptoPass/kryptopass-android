package org.kryptopass.connection

/**
 * The addresses of the local network where somebody answered for a device and could not prove to be it. Anybody in the same
 * Wi-Fi can announce any device: that must stop the calls to that address, never the looking for the device.
 */
internal class EndpointDoubts(private val now: () -> Long = System::nanoTime) {
    private data class Address(val idHex: String, val host: String, val port: Int)

    private val until = LinkedHashMap<Address, Long>()

    @Synchronized
    fun note(idHex: String, host: String, port: Int) {
        prune()
        // Whoever announces without end does not fill the memory.
        if (until.size >= MAX) until.remove(until.keys.first())
        until[Address(idHex, host, port)] = now() + LASTS_NANOS
    }

    @Synchronized
    fun about(idHex: String, host: String, port: Int): Boolean {
        prune()
        return Address(idHex, host, port) in until
    }

    /** The person asks for that device: every address is tried again. */
    @Synchronized
    fun forget(idHex: String) {
        until.keys.removeAll { it.idHex == idHex }
    }

    /** In another network the same address is another device. */
    @Synchronized
    fun clear() = until.clear()

    private fun prune() {
        val at = now()
        until.values.removeAll { it - at <= 0L }
    }

    private companion object {
        const val MAX = 256
        const val LASTS_NANOS = 600_000_000_000L
    }
}
