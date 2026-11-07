package org.kryptopass.peers

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanSignalingTest {
    private val executor = Executors.newCachedThreadPool()
    private val server = LanSignalingServer(InetAddress.getLoopbackAddress())

    @After
    fun stop() {
        server.close()
        executor.shutdownNow()
    }

    private fun connect(path: String, key: String = "dGhlIHNhbXBsZSBub25jZQ=="): Pair<Socket, String> {
        val socket = Socket(InetAddress.getLoopbackAddress(), server.port)
        socket.soTimeout = 5_000
        socket.getOutputStream().write(
            ("GET $path HTTP/1.1\r\nHost: x\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(),
        )
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val byte = socket.getInputStream().read()
            if (byte < 0) break
            head.append(byte.toChar())
        }
        return socket to head.toString()
    }

    private fun maskedFrame(opcode: Int, payload: ByteArray, masked: Boolean = true, fin: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((if (fin) 0x80 else 0) or opcode)
        val maskBit = if (masked) 0x80 else 0
        when {
            payload.size < 126 -> out.write(maskBit or payload.size)
            payload.size <= 0xffff -> {
                out.write(maskBit or 126)
                out.write(payload.size ushr 8)
                out.write(payload.size and 0xff)
            }
            else -> {
                out.write(maskBit or 127)
                for (shift in 56 downTo 0 step 8) out.write(((payload.size.toLong() ushr shift) and 0xff).toInt())
            }
        }
        if (masked) {
            val mask = byteArrayOf(1, 2, 3, 4)
            out.write(mask)
            payload.forEachIndexed { index, byte -> out.write(byte.toInt() xor mask[index % 4].toInt()) }
        } else {
            out.write(payload)
        }
        return out.toByteArray()
    }

    @Test
    fun theHandshakeAnswersWithTheRfcAcceptValue() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { true } }
        val (socket, head) = connect("/kp/lan/v1/abc")
        assertTrue(head, head.startsWith("HTTP/1.1 101"))
        assertTrue(head, head.contains("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo="))
        assertEquals("/kp/lan/v1/abc", accepted.get(5, TimeUnit.SECONDS)?.path)
        socket.close()
    }

    @Test
    fun textTravelsBothWaysIncludingLargeMessages() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { true } }
        val (socket, _) = connect("/x")
        val connection = assertNotNull(accepted.get(5, TimeUnit.SECONDS)).let { accepted.get()!! }
        socket.getOutputStream().write(maskedFrame(1, "hola".toByteArray()))
        assertEquals("hola", connection.receiveText(5_000))

        val big = "s".repeat(70_000)
        socket.getOutputStream().write(maskedFrame(1, big.toByteArray()))
        assertEquals(big, connection.receiveText(5_000))

        connection.sendText("respuesta")
        val input = socket.getInputStream()
        assertEquals(0x81, input.read())
        val length = input.read()
        assertEquals("respuesta".length, length)
        assertEquals("respuesta", String(ByteArray(length) { input.read().toByte() }))
        socket.close()
        connection.close()
    }

    @Test
    fun fragmentsJoinAndPingsAreAnswered() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { true } }
        val (socket, _) = connect("/x")
        val connection = accepted.get(5, TimeUnit.SECONDS)!!
        socket.getOutputStream().write(maskedFrame(1, "ho".toByteArray(), fin = false))
        socket.getOutputStream().write(maskedFrame(9, "p".toByteArray()))
        socket.getOutputStream().write(maskedFrame(0, "la".toByteArray()))
        assertEquals("hola", connection.receiveText(5_000))
        assertEquals(0x8A, socket.getInputStream().read())
        socket.close()
    }

    @Test
    fun aRefusedPathGetsA400AndTheServerKeepsWaiting() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { it == "/good" } }
        assertTrue(connect("/bad").second.startsWith("HTTP/1.1 400"))
        assertTrue(connect("/good?x=1").second.startsWith("HTTP/1.1 400"))
        assertTrue(connect("/good").second.startsWith("HTTP/1.1 101"))
        assertEquals("/good", accepted.get(5, TimeUnit.SECONDS)?.path)
    }

    @Test
    fun aRequestThatIsNotAnUpgradeIsRefused() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(1_000) { true } }
        val socket = Socket(InetAddress.getLoopbackAddress(), server.port)
        socket.soTimeout = 5_000
        socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
        val first = ByteArray(12)
        socket.getInputStream().read(first)
        assertTrue(String(first).startsWith("HTTP/1.1 400"))
        assertNull(accepted.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun nobodyConnectingIsATimeout() {
        assertNull(server.accept(50) { true })
    }

    @Test
    fun hostileFramesEndTheConnection() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { true } }
        val (socket, _) = connect("/x")
        val connection = accepted.get(5, TimeUnit.SECONDS)!!
        socket.getOutputStream().write(maskedFrame(1, "x".toByteArray(), masked = false))
        assertTrue(runCatching { connection.receiveText(5_000) }.isFailure)
    }

    @Test
    fun anOversizedMessageIsRefusedBeforeAllocating() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { true } }
        val (socket, _) = connect("/x")
        val connection = accepted.get(5, TimeUnit.SECONDS)!!
        val header = ByteArrayOutputStream()
        header.write(0x81)
        header.write(0x80 or 127)
        for (shift in 56 downTo 0 step 8) header.write(((1L shl 40) ushr shift and 0xff).toInt())
        socket.getOutputStream().write(header.toByteArray())
        assertTrue(runCatching { connection.receiveText(5_000) }.isFailure)
    }

    @Test
    fun aCloseFrameEndsTheConversation() {
        val accepted = executor.submit<LanSignalingConnection?> { server.accept(5_000) { true } }
        val (socket, _) = connect("/x")
        val connection = accepted.get(5, TimeUnit.SECONDS)!!
        socket.getOutputStream().write(maskedFrame(8, ByteArray(0)))
        assertNull(connection.receiveText(5_000))
    }

    @Test
    fun bootstrapTextsMatchWhatTheScannerExpects() {
        val session = ByteArray(16) { 1 }
        val invite = ByteArray(8) { 2 }
        val room = ByteArray(32) { 3 }
        fun decoded(text: String) = String(Base64.getUrlDecoder().decode(text.substringAfter(':')))
        val net = PairingBootstrapText.encode(session, invite, null, 0, "wss://r.example", room)
        assertTrue(net.startsWith("kpnet1:"))
        assertEquals(
            """{"v":1,"relay":"wss://r.example","room":"${"03".repeat(32)}","session":"${"01".repeat(16)}","kind":"pair","data":"AgICAgICAgI"}""",
            decoded(net),
        )
        val lan = PairingBootstrapText.encode(session, invite, "192.168.1.5", 4000, null, null)
        assertTrue(lan.startsWith("kplan1:"))
        assertTrue(decoded(lan).contains(""""host":"192.168.1.5","port":4000"""))
        assertTrue(PairingBootstrapText.encode(session, invite, "192.168.1.5", 4000, "wss://r.example", room).startsWith("kpauto1:"))
    }

}
