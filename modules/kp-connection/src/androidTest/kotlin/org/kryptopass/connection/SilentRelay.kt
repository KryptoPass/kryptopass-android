package org.kryptopass.connection

import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A signalling server of this same phone that accepts whoever waits in it and never says a word. */
internal class SilentRelay : AutoCloseable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val entered = CountDownLatch(1)
    private val left = CountDownLatch(1)
    val origin = "ws://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().also { check(it >= 0) }.toChar())
                    val key = head.lines().first { it.startsWith("Sec-WebSocket-Key:", true) }.substringAfter(':').trim()
                    val accept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()),
                    )
                    socket.getOutputStream().write(
                        "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
                            .toByteArray(),
                    )
                    entered.countDown()
                    runCatching { while (input.read() >= 0) Unit }
                    left.countDown()
                }
            }
        }
    }

    fun awaitEntered() = entered.await(20, TimeUnit.SECONDS)
    fun awaitLeft() = left.await(20, TimeUnit.SECONDS)
    override fun close() = server.close()
}
