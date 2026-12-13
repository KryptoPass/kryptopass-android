package org.kryptopass.android.pairing

import android.util.Log
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import org.kryptopass.peers.PairingTransportError
import org.kryptopass.peers.PairingTransportException

/**
 * Happy Eyeballs (RFC 8305) for the addresses of one offer: a TCP connection to each, started
 * [STAGGER_MS] apart in the offered order, and the first that the other device accepts wins.
 * The probe only proves the port answers; the carrier and Noise run afterwards on the winner,
 * so a wrong device behind an address still fails authentication.
 */
internal object LanEndpointRace {
    private const val LOG_TAG = "KryptoPassPairing"
    const val STAGGER_MS = 250L

    private sealed interface Outcome {
        data class Reached(val index: Int) : Outcome
        data class Failed(val index: Int, val reason: String) : Outcome
    }

    /**
     * Returns the first endpoint that accepted a connection within [timeoutMs], or null. With a
     * single endpoint there is nothing to race and it is returned without a probe.
     * [socketFactory] gives the factory for an endpoint (bound to its LAN), or null to skip it.
     */
    fun first(
        endpoints: List<LanEndpoint>,
        timeoutMs: Long,
        socketFactory: (LanEndpoint) -> SocketFactory?,
        isCancelled: () -> Boolean,
    ): LanEndpoint? {
        if (endpoints.size <= 1) return endpoints.firstOrNull()
        val started = System.nanoTime()
        val outcomes = LinkedBlockingQueue<Outcome>()
        val sockets = java.util.Collections.synchronizedList(ArrayList<Socket>())
        val executor = Executors.newFixedThreadPool(endpoints.size) { runnable ->
            Thread(runnable, "kp-lan-race").apply { isDaemon = true }
        }
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        try {
            endpoints.forEachIndexed { index, endpoint ->
                executor.execute {
                    try {
                        Thread.sleep(index * STAGGER_MS)
                        if (done.get()) return@execute
                        val factory = socketFactory(endpoint)
                        if (factory == null) {
                            outcomes.put(Outcome.Failed(index, "no_lan_route"))
                            return@execute
                        }
                        val socket = factory.createSocket()
                        sockets += socket
                        val remaining = (timeoutMs - elapsedMs(started)).coerceAtLeast(1L)
                        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), remaining.toInt())
                        outcomes.put(Outcome.Reached(index))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    } catch (error: Exception) {
                        outcomes.put(Outcome.Failed(index, error.javaClass.simpleName))
                    }
                }
            }
            var failed = 0
            while (failed < endpoints.size) {
                if (isCancelled()) throw PairingTransportException(PairingTransportError.CANCELLED)
                val remaining = timeoutMs - elapsedMs(started)
                if (remaining <= 0) break
                when (val outcome = outcomes.poll(minOf(remaining, 200L), TimeUnit.MILLISECONDS)) {
                    null -> Unit
                    is Outcome.Reached -> {
                        val winner = endpoints[outcome.index]
                        Log.i(
                            LOG_TAG,
                            "phase=lan_race result=reached index=${outcome.index} of=${endpoints.size} " +
                                "family=${family(winner)} ms=${elapsedMs(started)}",
                        )
                        return winner
                    }
                    is Outcome.Failed -> {
                        failed++
                        Log.i(
                            LOG_TAG,
                            "phase=lan_race result=failed index=${outcome.index} " +
                                "family=${family(endpoints[outcome.index])} reason=${outcome.reason}",
                        )
                    }
                }
            }
            Log.w(
                LOG_TAG,
                "phase=lan_race result=none of=${endpoints.size} failed=$failed ms=${elapsedMs(started)}",
            )
            return null
        } finally {
            done.set(true)
            executor.shutdownNow()
            synchronized(sockets) { sockets.forEach { runCatching { it.close() } } }
        }
    }

    private fun family(endpoint: LanEndpoint) = if (':' in endpoint.host) "ipv6" else "ipv4"

    private fun elapsedMs(started: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
}
