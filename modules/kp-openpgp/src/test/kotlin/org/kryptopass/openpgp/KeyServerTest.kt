package org.kryptopass.openpgp

import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.keystore.KeyFormat
import org.kryptopass.keystore.KeyOpener

/** Against a server of this computer. Never against the real one. */
class KeyServerTest {
    private val email = "ada+key@example.invalid"
    private val keyring = Keyring()
    private val key = keyring.create(UserId.parse("Ada <$email>"), "one".toCharArray(), Expiry.Never)
    private val certificate = KeyOpener().derivePublicCertificate(key)
    private val armored = keyring.publicKeyArmored(key).toByteArray()

    /** @return what it said and what it was asked, a request in each. */
    private fun search(status: String, body: ByteArray = ByteArray(0), headers: String = "", whom: String = email): Pair<KeyServer.Found, List<String>> {
        val requests = ArrayList<String>()
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
            val serving = thread(isDaemon = true) {
                try {
                    while (true) server.accept().use { socket ->
                        val lines = generateSequence(socket.getInputStream().bufferedReader()::readLine).takeWhile { it.isNotEmpty() }.toList()
                        requests += lines.joinToString("\n")
                        socket.getOutputStream().run {
                            write("HTTP/1.1 $status\r\n${headers}Content-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body); flush()
                        }
                    }
                } catch (_: java.io.IOException) { }
            }
            val found = runBlocking { KeyServer("http://127.0.0.1:${server.localPort}").byEmail(whom) { it.openConnection() } }
            server.close(); serving.join(5_000)
            return found to requests
        }
    }

    @Test fun findsTheKeyOfAnAddress() {
        val (found, requests) = search("200 OK", armored)
        assertArrayEquals(certificate, (found as KeyServer.Found.Certificate).encoded)
        assertEquals(email, found.info.userIds.single().email)
        val request = requests.single()
        assertTrue(request, request.startsWith("GET /vks/v1/by-email/ada%2Bkey%40example.invalid HTTP/1.1"))
        assertEquals("OpenPGP", request.lines().single { it.startsWith("User-Agent:") }.substringAfter(": "))
    }

    @Test fun onlyTheOneOfThatAddress() {
        assertEquals(KeyServer.Found.Wrong, search("200 OK", armored, whom = "eve@example.invalid").first)
        assertEquals(KeyServer.Found.Wrong, search("200 OK", "not a key".toByteArray()).first)
        assertEquals("A private key", KeyServer.Found.Wrong, search("200 OK", key).first)
    }

    @Test fun goesNowhereElse() {
        val (found, requests) = search("302 Found", headers = "Location: /elsewhere\r\n")
        assertEquals(KeyServer.Found.Unreachable, found)
        assertEquals(1, requests.size)
    }

    @Test fun saysWhyThereIsNone() {
        assertEquals(KeyServer.Found.Nothing, search("404 Not Found").first)
        assertEquals(KeyServer.Found.Busy, search("429 Too Many Requests").first)
        assertEquals(KeyServer.Found.Unreachable, search("500 Internal Server Error").first)
        val closed = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).run { localPort.also { close() } }
        assertEquals(KeyServer.Found.Unreachable, runBlocking { KeyServer("http://127.0.0.1:$closed").byEmail(email) { it.openConnection() } })
        assertEquals("Nothing goes out", KeyServer.Found.Blocked, runBlocking { KeyServer("http://127.0.0.1:$closed").byEmail(email) { null } })
    }

    @Test fun doesNotReadWithoutEnd() {
        assertEquals(KeyServer.Found.Wrong, search("200 OK", ByteArray(KeyFormat.MAX_KEY_BYTES + 1)).first)
    }
}
