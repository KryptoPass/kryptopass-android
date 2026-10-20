package org.kryptopass.android.pairing

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.charset.StandardCharsets
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the TURN wire contract with Android's real JsonReader and no network or identity state. */
@RunWith(AndroidJUnit4::class)
class TurnCredentialClientTest {
    @Test
    fun signingMessageMatchesTheFixedV1ByteVector() {
        val origin = ORIGIN.toByteArray(StandardCharsets.US_ASCII)
        val device = ByteArray(32) { it.toByte() }
        val nonce = ByteArray(32) { (0xa0 + it).toByte() }
        val message = DebugTurnCredentialClient.makeSigningMessage(origin, device, 1_792_340_000L, nonce)
        try {
            assertEquals(SIGNING_MESSAGE_HEX, message.toLowerHex())
        } finally {
            origin.fill(0)
            device.fill(0)
            nonce.fill(0)
            message.fill(0)
        }
    }

    @Test
    fun canonicalOriginRequiresAnExactHttpsOriginAndOnlyExplicitLoopbackHttpForTests() {
        val acceptedHttps = listOf(
            ORIGIN,
            "https://example.org",
            "https://example.org:8443",
            "https://127.0.0.1",
        )
        for (origin in acceptedHttps) {
            assertTrue("canonical HTTPS origin is accepted", DebugTurnBrokerConfig.isCanonicalOrigin(origin))
        }

        val rejected = listOf(
            "",
            "http://127.0.0.1:8080",
            "https://signal.kryptopass.org/",
            "https://signal.kryptopass.org/path",
            "https://signal.kryptopass.org?x=1",
            "https://signal.kryptopass.org#fragment",
            "https://user@signal.kryptopass.org",
            "https://SIGNAL.kryptopass.org",
            "https://signal.kryptopass.org:443",
            "https://signal.kryptopass.org:0",
            "https://signal.kryptopass.org:65536",
            "https://signal.kryptopass.org.",
        )
        for (origin in rejected) {
            assertFalse("noncanonical or insecure origin is rejected", DebugTurnBrokerConfig.isCanonicalOrigin(origin))
        }

        assertTrue(
            "explicit test mode accepts HTTP on a loopback host with a non-default port",
            DebugTurnBrokerConfig.isCanonicalOrigin("http://127.0.0.1:8080", allowLocalHttpForTests = true),
        )
        assertTrue(
            "explicit test mode accepts HTTP localhost with a port",
            DebugTurnBrokerConfig.isCanonicalOrigin("http://localhost:8080", allowLocalHttpForTests = true),
        )
        assertFalse(
            "test-only HTTP still rejects non-loopback hosts",
            DebugTurnBrokerConfig.isCanonicalOrigin("http://example.org:8080", allowLocalHttpForTests = true),
        )
        assertFalse(
            "test-only HTTP still rejects the default port",
            DebugTurnBrokerConfig.isCanonicalOrigin("http://127.0.0.1:80", allowLocalHttpForTests = true),
        )
    }

    @Test
    fun parserAcceptsValidResponseAndAllOfficialTurnUrls() {
        val parsed = DebugTurnCredentialClient.parseResponse(
            response(
                expiresAt = NOW + 3_600,
                servers = listOf(server(OFFICIAL_URLS)),
            ),
            NOW,
        )
        assertTrue("valid credential response parses", parsed != null)
        val result = parsed ?: return
        assertTrue("one server is returned", result.servers.size == 1)
        assertTrue("official URLs are preserved in order", result.servers[0].urls == OFFICIAL_URLS)
        assertTrue("expiry is retained", result.expiresAt == NOW + 3_600)
    }

    @Test
    fun parserEnforcesStrictExpiryWindow() {
        assertAccepted(NOW + 31, "expiry just above the minimum is accepted")
        assertRejected(response(NOW + 30), "expiry at the minimum boundary is rejected")
        assertAccepted(NOW + 3_660, "expiry at the maximum boundary is accepted")
        assertRejected(response(NOW + 3_661), "expiry beyond the maximum is rejected")
        assertRejected(response(NOW), "already-expired credentials are rejected")
        assertRejected(response(-1), "negative expiry is rejected")
    }

    @Test
    fun parserRejectsUnknownAndDuplicateResponseOrServerFields() {
        val validServer = server(listOf(OFFICIAL_URLS[0]))
        assertRejected(
            """{"v":1,"expires_at":${NOW + 3_600},"ice_servers":[$validServer],"extra":true}""",
            "unknown response field is rejected",
        )
        assertRejected(
            """{"v":1,"v":1,"expires_at":${NOW + 3_600},"ice_servers":[$validServer]}""",
            "duplicate response field is rejected",
        )
        assertRejected(
            response(NOW + 3_600, listOf("""{"urls":["${OFFICIAL_URLS[0]}"],"urls":["${OFFICIAL_URLS[0]}"],"username":"$USERNAME","credential":"$PASSWORD"}""")),
            "duplicate server field is rejected",
        )
        assertRejected(
            response(NOW + 3_600, listOf("""{"urls":["${OFFICIAL_URLS[0]}"],"username":"$USERNAME","credential":"$PASSWORD","extra":0}""")),
            "unknown server field is rejected",
        )
        assertRejected(
            """{"v":1,"expires_at":${NOW + 3_600},"ice_servers":[$validServer]} false""",
            "trailing JSON data is rejected",
        )
    }

    @Test
    fun parserEnforcesServerUrlAndCredentialSizeLimits() {
        val fourServers = OFFICIAL_URLS.map { server(listOf(it)) }
        assertAccepted(
            response(NOW + 3_600, fourServers),
            "four servers with distinct official URLs are accepted",
        )
        assertRejected(
            response(NOW + 3_600, fourServers + server(listOf(OFFICIAL_URLS[0]))),
            "more than four servers is rejected",
        )

        assertRejected(response(NOW + 3_600, listOf(server(listOf("turn:attacker.example:3478?transport=udp")))), "arbitrary TURN host is rejected")
        assertRejected(response(NOW + 3_600, listOf(server(listOf("turn:turn.cloudflare.com:3478")))), "URL without the required transport is rejected")
        assertRejected(response(NOW + 3_600, listOf(server(listOf(OFFICIAL_URLS[0], OFFICIAL_URLS[0])))), "duplicate URL is rejected")

        val maxCredentialBytes = server(listOf(OFFICIAL_URLS[0]), username = "u".repeat(512), credential = "p".repeat(512))
        assertAccepted(response(NOW + 3_600, listOf(maxCredentialBytes)), "1024 combined credential bytes are accepted")
        val oversizedCredential = server(listOf(OFFICIAL_URLS[0]), username = "u".repeat(513), credential = "p".repeat(512))
        assertRejected(response(NOW + 3_600, listOf(oversizedCredential)), "more than 1024 combined credential bytes is rejected")
        val multibyteOversized = server(listOf(OFFICIAL_URLS[0]), username = "é".repeat(513), credential = "p")
        assertRejected(response(NOW + 3_600, listOf(multibyteOversized)), "credential size is measured as UTF-8 bytes")

        val base = response(NOW + 3_600)
        val atLimit = base + " ".repeat(MAX_RESPONSE_BYTES - base.length)
        assertAccepted(atLimit, "a response exactly at 16 KiB is accepted")
        assertRejected(atLimit + " ", "a response over 16 KiB is rejected")
    }

    @Test
    fun parserRejectsControlCharactersAndCredentialDebugStringsStayRedacted() {
        val control = 1.toChar().toString()
        assertRejected(
            response(NOW + 3_600, listOf(server(listOf(OFFICIAL_URLS[0]), username = "bad${control}value"))),
            "username control character is rejected",
        )
        assertRejected(
            response(NOW + 3_600, listOf(server(listOf(OFFICIAL_URLS[0]), credential = "bad${control}value"))),
            "credential control character is rejected",
        )

        val username = "fixture-user-token-do-not-print"
        val password = "fixture-password-token-do-not-print"
        val parsed = DebugTurnCredentialClient.parseResponse(
            response(NOW + 3_600, listOf(server(listOf(OFFICIAL_URLS[0]), username, password))),
            NOW,
        )
        assertTrue("redaction fixture parses", parsed != null)
        val result = parsed ?: return
        val bundle = DebugInternetIceBundle.credentials(
            result.servers,
            relayOnly = false,
            expiresAtEpochSeconds = result.expiresAt,
        )
        for (text in listOf(result.servers[0].toString(), bundle.toString())) {
            assertFalse("debug representation omits the username", text.contains(username))
            assertFalse("debug representation omits the credential", text.contains(password))
        }
    }

    private fun assertAccepted(expiresAt: Long, message: String) =
        assertTrue(message, DebugTurnCredentialClient.parseResponse(response(expiresAt), NOW) != null)

    private fun assertAccepted(json: String, message: String) =
        assertTrue(message, DebugTurnCredentialClient.parseResponse(json, NOW) != null)

    private fun assertRejected(json: String, message: String) =
        assertFalse(message, DebugTurnCredentialClient.parseResponse(json, NOW) != null)

    private fun response(
        expiresAt: Long,
        servers: List<String> = listOf(server(listOf(OFFICIAL_URLS[0]))),
    ): String =
        """{"v":1,"expires_at":$expiresAt,"ice_servers":[${servers.joinToString(",")}] }"""

    private fun server(
        urls: List<String>,
        username: String = USERNAME,
        credential: String = PASSWORD,
    ): String =
        """{"urls":[${urls.joinToString(",") { JSONObject.quote(it) }}],"username":${JSONObject.quote(username)},"credential":${JSONObject.quote(credential)}}"""

    private fun ByteArray.toLowerHex(): String = buildString(size * 2) {
        for (byte in this@toLowerHex) {
            val value = byte.toInt() and 0xff
            append(LOWER_HEX[value ushr 4])
            append(LOWER_HEX[value and 0x0f])
        }
    }

    private companion object {
        const val ORIGIN = "https://signal.kryptopass.org"
        const val NOW = 1_792_340_000L
        const val MAX_RESPONSE_BYTES = 16 * 1_024
        const val USERNAME = "fixture-user"
        const val PASSWORD = "fixture-password"
        const val LOWER_HEX = "0123456789abcdef"
        const val SIGNING_MESSAGE_HEX = "4b727970746f50617373205455524e2063726564656e7469616c73207631000000001d68747470733a2f2f7369676e616c2e6b727970746f706173732e6f7267000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f000000006ad4f020a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf"
        val OFFICIAL_URLS = listOf(
            "turn:turn.cloudflare.com:3478?transport=udp",
            "turn:turn.cloudflare.com:443?transport=udp",
            "turn:turn.cloudflare.com:3478?transport=tcp",
            "turns:turn.cloudflare.com:443?transport=tcp",
        )
    }
}
