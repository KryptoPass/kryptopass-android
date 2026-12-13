package org.kryptopass.android.pairing

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import okio.ByteString.Companion.toByteString
import org.kryptopass.protocol.v1.PairingInvite

/** Parser-only regression coverage; these tests do not open or mutate a profile. */
@RunWith(AndroidJUnit4::class)
class BootstrapInputTest {
    @Test
    fun lanPairInvitationParsesAndCloseClearsSessionAndBearerToken() {
        val code = lanPairCode(EXPIRES_AT_MS.toULong())
        assertTrue("the fixed pairing vector fits the public input bound", code.length <= MAX_BOOTSTRAP_CHARS)

        val result = PairingBootstrapParser.parse(code, NOW_MS)
        assertTrue("valid LAN invitation parses", result is BootstrapParseResult.Success)
        val bootstrap = (result as BootstrapParseResult.Success).value
        assertTrue("pair code creates a pairing bootstrap", bootstrap is PairingBootstrap.Pairing)
        val pairing = bootstrap as PairingBootstrap.Pairing

        try {
            assertEquals(PairingCarrier.LAN_WEBRTC, pairing.carrier)
            assertEquals(HOST, pairing.host)
            assertEquals(PORT, pairing.port)
            assertBytesEqual(SESSION_ID, pairing.copySessionId())
            assertBytesEqual(INVITE_ID, PairingInvite.ADAPTER.decode(pairing.invitation.toQrBytes()).invite_id.toByteArray())
        } finally {
            pairing.close()
        }
        assertBytesCleared(pairing.copySessionId())
        assertTrue(
            "closing the bootstrap closes its bearer-token invitation",
            runCatching { pairing.invitation.toQrBytes() }.exceptionOrNull() is IllegalStateException,
        )
    }

    @Test
    fun lanReconnectParsesStrictJsonAndCloseClearsSessionAndExpectedDeviceId() {
        val code = lanReconnectCode()
        val result = PairingBootstrapParser.parse(code, NOW_MS)
        assertTrue("valid LAN reconnect parses", result is BootstrapParseResult.Success)
        val bootstrap = (result as BootstrapParseResult.Success).value
        assertTrue("reconnect code creates a reconnect bootstrap", bootstrap is PairingBootstrap.Reconnect)
        val reconnect = bootstrap as PairingBootstrap.Reconnect

        try {
            assertEquals(PairingCarrier.LAN_WEBRTC, reconnect.carrier)
            assertEquals(HOST, reconnect.host)
            assertEquals(PORT, reconnect.port)
            assertBytesEqual(SESSION_ID, reconnect.copySessionId())
            assertBytesEqual(DEVICE_ID, reconnect.copyExpectedDeviceId())
        } finally {
            reconnect.close()
        }
        assertBytesCleared(reconnect.copySessionId())
        assertBytesCleared(reconnect.copyExpectedDeviceId())

        var strictJson = reconnectJson()
        while (strictJson.length % 3 == 0) strictJson += " "
        val strictJsonBytes = strictJson.toByteArray(StandardCharsets.UTF_8)
        try {
            val padded = Base64.encodeToString(strictJsonBytes, Base64.URL_SAFE or Base64.NO_WRAP)
            assertTrue("standard padded Base64 is outside the canonical QR form", padded.contains('='))
            assertMalformed("kplan1:$padded")
        } finally {
            strictJsonBytes.fill(0)
        }

        assertMalformed(encodeLanJson(reconnectJson(includeDuplicateKind = true)))
        assertMalformed(encodeLanJson(reconnectJson(includeUnknownField = true)))
    }

    @Test
    fun malformedExpiredArbitraryQrAndOverLimitInputsAreRejected() {
        val arbitraryQr = encodeOuterBase64(byteArrayOf(0x7f, 0x01, 0x55, 0x00))
        assertMalformed(lanCode(kind = "pair", data = arbitraryQr))
        assertMalformed("https://example.invalid/kplan1:arbitrary")
        val overLimit = "kplan1:" + "A".repeat(MAX_BOOTSTRAP_CHARS - "kplan1:".length + 1)
        assertEquals(MAX_BOOTSTRAP_CHARS + 1, overLimit.length)
        assertMalformed(overLimit)

        val expired = lanPairCode(EXPIRES_AT_MS.toULong())
        assertEquals(
            BootstrapParseResult.Failure(BootstrapFailure.EXPIRED),
            PairingBootstrapParser.parse(expired, EXPIRES_AT_MS),
        )
    }

    private fun assertMalformed(code: String) {
        assertEquals(
            BootstrapParseResult.Failure(BootstrapFailure.MALFORMED),
            PairingBootstrapParser.parse(code, NOW_MS),
        )
    }

    private fun assertBytesEqual(expectedHex: String, actual: ByteArray) {
        val expected = expectedHex.decodeHex()
        try {
            assertArrayEquals(expected, actual)
        } finally {
            expected.fill(0)
            actual.fill(0)
        }
    }

    private fun assertBytesCleared(actual: ByteArray) {
        try {
            assertArrayEquals(ByteArray(actual.size), actual)
        } finally {
            actual.fill(0)
        }
    }

    private fun lanPairCode(expiryMs: ULong): String {
        // The QR carries a PairingInvite exactly as the shared core encodes it.
        val qrBytes = PairingInvite(
            invite_id = INVITE_ID.decodeHex().toByteString(),
            single_use_token = INVITE_TOKEN.decodeHex().toByteString(),
            expires_at_unix_ms = (expiryMs).toLong(),
            protocol_version = 1,
        ).encode()
        val encodedInvitation = try {
            encodeOuterBase64(qrBytes)
        } finally {
            qrBytes.fill(0)
        }
        return lanCode(kind = "pair", data = encodedInvitation)
    }

    private fun lanReconnectCode(): String = lanCode(kind = "reconnect", data = DEVICE_ID)

    private fun lanCode(kind: String, data: String): String = encodeLanJson(
        """{"v":1,"host":"$HOST","port":$PORT,"session":"$SESSION_ID","kind":"$kind","data":"$data"}""",
    )

    private fun reconnectJson(
        includeDuplicateKind: Boolean = false,
        includeUnknownField: Boolean = false,
    ): String {
        val duplicateKind = if (includeDuplicateKind) ",\"kind\":\"reconnect\"" else ""
        val unknownField = if (includeUnknownField) ",\"extra\":true" else ""
        return """{"v":1,"host":"$HOST","port":$PORT,"session":"$SESSION_ID","kind":"reconnect"$duplicateKind,"data":"$DEVICE_ID"$unknownField}"""
    }

    private fun encodeLanJson(json: String): String {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        return try {
            "kplan1:${encodeOuterBase64(bytes)}"
        } finally {
            bytes.fill(0)
        }
    }

    private fun encodeOuterBase64(bytes: ByteArray): String = Base64.encodeToString(
        bytes,
        Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
    )

    private fun String.decodeHex(): ByteArray = ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private companion object {
        const val MAX_BOOTSTRAP_CHARS = 4096
        const val NOW_MS = 1_800_000_000_000L
        const val EXPIRES_AT_MS = 1_800_000_123_456L
        const val HOST = "192.168.1.44"
        const val PORT = 41234
        const val SESSION_ID = "0102030405060708090a0b0c0d0e0f10"
        const val INVITE_ID = "202122232425262728292a2b2c2d2e2f"
        const val INVITE_TOKEN = "404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f"
        const val DEVICE_ID = "d2b4b7adfdb0633ea90962c4595baf0f16e74e44ba651142baf16377550b732f"
    }
}
