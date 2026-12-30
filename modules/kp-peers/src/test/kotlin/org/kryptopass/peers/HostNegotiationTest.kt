package org.kryptopass.peers

import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HostNegotiationTest {
    private class ScriptedSocket(vararg incoming: String?) : SignalingSocket {
        val incoming = ArrayDeque(incoming.toList())
        val sent = ArrayList<String>()
        var closed = false

        override fun receiveText(timeoutMillis: Long): String? = incoming.removeFirstOrNull()

        override fun sendText(text: String) {
            sent += text
        }

        override fun close() {
            closed = true
        }
    }

    private val ready = """{"v":1,"type":"ready"}"""
    private val deviceHex = "ab".repeat(32)
    private val request = """{"v":1,"type":"request","device":"$deviceHex"}"""

    @Test
    fun aRelayGuestIsAuthorizedAfterReadyAndRequest() {
        val socket = ScriptedSocket(ready, request)
        var asked: ByteArray? = null
        val device = HostNegotiation(socket).awaitRelayGuest(1_000) {
            asked = it
            true
        }
        assertArrayEquals(ByteArray(32) { 0xab.toByte() }, device)
        assertArrayEquals(device, asked)
    }

    @Test
    fun waitingForTheRelayAndReadingTheGuestAreSeparateSteps() {
        val negotiation = HostNegotiation(ScriptedSocket(ready, request))
        negotiation.awaitReady(1_000)
        assertArrayEquals(ByteArray(32) { 0xab.toByte() }, negotiation.receiveRequest(1_000) { true })

        assertThrows(IOException::class.java) { HostNegotiation(ScriptedSocket(request)).awaitReady(1_000) }
    }

    @Test
    fun anUnauthorizedGuestStopsBeforeAnythingIsSent() {
        val socket = ScriptedSocket(ready, request)
        assertThrows(IOException::class.java) {
            HostNegotiation(socket).awaitRelayGuest(1_000) { false }
        }
        assertTrue(socket.sent.isEmpty())
    }

    @Test
    fun malformedRelayMessagesAreRefused() {
        val bad = listOf(
            listOf("""{"v":1,"type":"request"}""", request),
            listOf(ready, """{"v":1,"type":"request","device":"${"AB".repeat(32)}"}"""),
            listOf(ready, """{"v":1,"type":"request","device":"${"ab".repeat(31)}"}"""),
            listOf(ready, """{"v":1,"type":"request","device":"${"00".repeat(32)}"}"""),
            listOf(ready, """{"v":2,"type":"request","device":"$deviceHex"}"""),
            listOf(ready, """{"v":1,"type":"request","device":"$deviceHex","x":"y"}"""),
            listOf(ready),
            listOf("not json"),
        )
        for (script in bad) {
            val socket = ScriptedSocket(*script.toTypedArray())
            assertThrows(script.toString(), IOException::class.java) {
                HostNegotiation(socket).awaitRelayGuest(1_000) { true }
            }
        }
    }

    @Test
    fun theSessionNoticeIsWhatTheGuestParses() {
        val socket = ScriptedSocket()
        HostNegotiation(socket).announceSession(ByteArray(16) { 0x0f })
        assertEquals("""{"v":1,"type":"resume","session":"${"0f".repeat(16)}"}""", socket.sent.single())
        assertThrows(IllegalArgumentException::class.java) {
            HostNegotiation(socket).announceSession(ByteArray(16))
        }
    }

    @Test
    fun anOfferIsReadAndAnAnswerEscapesItsLineBreaks() {
        val socket = ScriptedSocket("""{"v":1,"type":"offer","sdp":"v=0\r\nm=x\r\n"}""")
        val negotiation = HostNegotiation(socket)
        assertEquals("v=0\r\nm=x\r\n", negotiation.receiveOffer(1_000))
        negotiation.sendAnswer("v=0\r\n\"quoted\"\\")
        assertEquals("""{"v":1,"type":"answer","sdp":"v=0\r\n\"quoted\"\\"}""", socket.sent.single())
        negotiation.close()
        assertTrue(socket.closed)
    }

    @Test
    fun onlyAnOfferIsAcceptedAsAnOffer() {
        for (text in listOf(
            """{"v":1,"type":"answer","sdp":"x"}""",
            """{"v":1,"type":"offer"}""",
            """{"v":1,"type":"offer","sdp":1}""",
            """{"v":"1","type":"offer","sdp":"x"}""",
            null,
        )) {
            val socket = ScriptedSocket(text)
            assertThrows(IOException::class.java) { HostNegotiation(socket).receiveOffer(1_000) }
        }
    }

    @Test
    fun resumePathsNameOneLowercaseDevice() {
        val prefix = HostNegotiation.RESUME_PATH_PREFIX
        assertArrayEquals(ByteArray(32) { 0xab.toByte() }, HostNegotiation.resumePathDevice(prefix + deviceHex))
        assertNull(HostNegotiation.resumePathDevice(prefix + "AB".repeat(32)))
        assertNull(HostNegotiation.resumePathDevice(prefix + "00".repeat(32)))
        assertNull(HostNegotiation.resumePathDevice(prefix + deviceHex + "/x"))
        assertNull(HostNegotiation.resumePathDevice("/kp/lan/v1/resume"))
        assertEquals("/kp/lan/v1/" + "01".repeat(16), HostNegotiation.pairingPath(ByteArray(16) { 1 }))
    }

    @Test
    fun theJsonReaderIsStrict() {
        assertEquals(mapOf("a" to 1, "b" to "x"), FlatJson.parse(""" { "a" : 1 , "b" : "x" } """))
        assertEquals(emptyMap<String, Any>(), FlatJson.parse("{}"))
        assertEquals("é\"/", FlatJson.parse("""{"a":"é\"\/"}""")?.get("a"))
        for (bad in listOf(
            "", "[]", "{", "{}x", """{"a":1,}""", """{"a":1,"a":2}""", """{"a":{"b":1}}""",
            """{"a":[1]}""", """{"a":01}""", """{"a":-1}""", """{"a":1.5}""", """{"a":true}""",
            """{"a":null}""", """{a:1}""", """{"a":"\x"}""", """{"a":"\u12"}""", """{"a":"unterminated}""",
            "{\"a\":\"line\nbreak\"}", """{"a":1234567890}""",
        )) {
            assertNull(bad, FlatJson.parse(bad))
        }
        val many = (1..9).joinToString(",", "{", "}") { "\"k$it\":1" }
        assertNull(FlatJson.parse(many))
        assertFalse(FlatJson.quote("\u0001").contains('\u0001'))
        assertEquals("\u0001", FlatJson.parse("{\"a\":${FlatJson.quote("\u0001")}}")?.get("a"))
    }
}
