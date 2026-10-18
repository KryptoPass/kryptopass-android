package org.kryptopass.android.pairing

import android.content.Context
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.core.protocol.PairingInvitation
import org.kryptopass.devicecore.DeviceId

/** Real-Android parser and isolated routing-metadata contract checks. */
@RunWith(AndroidJUnit4::class)
class InternetBootstrapTest {
    @Test
    fun internetReconnectPreservesPinnedIdentityAndRoutingFieldsAndCloseClearsOwnedBytes() {
        val result = DebugPairingBootstrapParser.parse(internetReconnectCode(), NOW_MS)
        assertTrue("valid Internet reconnect parses", result is BootstrapParseResult.Success)
        val bootstrap = (result as BootstrapParseResult.Success).value
        assertTrue("Internet reconnect creates a reconnect bootstrap", bootstrap is DebugPairingBootstrap.Reconnect)
        val reconnect = bootstrap as DebugPairingBootstrap.Reconnect

        try {
            assertEquals(DebugPairingCarrier.INTERNET_WEBRTC, reconnect.carrier)
            assertEquals(RELAY, reconnect.relayOrigin)
            assertEquals("", reconnect.host)
            assertEquals(0, reconnect.port)
            assertBytesEqual(SESSION_ID, reconnect.copySessionId())
            assertBytesEqual(ROOM_ID, checkNotNull(reconnect.copyRoomId()))
            assertBytesEqual(DEVICE_ID, reconnect.copyExpectedDeviceId())
        } finally {
            reconnect.close()
        }

        assertBytesCleared(reconnect.copySessionId())
        assertBytesCleared(checkNotNull(reconnect.copyRoomId()))
        assertBytesCleared(reconnect.copyExpectedDeviceId())
    }

    @Test
    fun internetPairInvitationParsesFromTheExistingFixedInvitationVector() {
        val inviteId = INVITE_ID.decodeHex()
        val token = INVITE_TOKEN.decodeHex()
        val invitation = try {
            PairingInvitation.create(inviteId, token, EXPIRES_AT_MS.toULong())
        } finally {
            inviteId.fill(0)
            token.fill(0)
        }
        val qrBytes = try {
            invitation.toQrBytes()
        } finally {
            invitation.close()
        }
        val encodedInvite = try {
            encodeOuterBase64(qrBytes)
        } finally {
            qrBytes.fill(0)
        }
        val result = DebugPairingBootstrapParser.parse(
            internetCode(kind = "pair", data = encodedInvite),
            NOW_MS,
        )
        assertTrue("valid fixed Internet invitation parses", result is BootstrapParseResult.Success)
        val bootstrap = (result as BootstrapParseResult.Success).value
        assertTrue("pair code creates a pairing bootstrap", bootstrap is DebugPairingBootstrap.Pairing)
        val pairing = bootstrap as DebugPairingBootstrap.Pairing

        try {
            assertEquals(DebugPairingCarrier.INTERNET_WEBRTC, pairing.carrier)
            assertEquals(RELAY, pairing.relayOrigin)
            assertEquals("", pairing.host)
            assertEquals(0, pairing.port)
            assertBytesEqual(SESSION_ID, pairing.copySessionId())
            assertBytesEqual(ROOM_ID, checkNotNull(pairing.copyRoomId()))
            assertBytesEqual(INVITE_ID, pairing.invitation.inviteId())
        } finally {
            pairing.close()
        }
        assertBytesCleared(pairing.copySessionId())
        assertBytesCleared(checkNotNull(pairing.copyRoomId()))
        assertTrue(
            "closing the bootstrap closes its bearer-token invitation",
            runCatching { pairing.invitation.tokenHash() }.exceptionOrNull() is IllegalStateException,
        )
    }

    @Test
    fun internetParserRejectsDuplicateAndExtraFieldsNoncanonicalBase64AndPublicWs() {
        val reconnectJson = internetReconnectJson()
        assertMalformed(encodeInternetJson(reconnectJson.replaceFirst("\"v\":1", "\"v\":1,\"v\":1")))
        assertMalformed(encodeInternetJson(reconnectJson.dropLast(1) + ",\"extra\":true}"))
        assertMalformed(paddedInternetCode(reconnectJson))
        assertMalformed(internetCode(relay = "ws://signal.kryptopass.org"))
    }

    @Test
    fun internetParserRejectsZeroRoomSessionAndPinnedDeviceIds() {
        assertMalformed(internetCode(room = ZERO_ROOM_ID))
        assertMalformed(internetCode(session = ZERO_SESSION_ID))
        assertMalformed(internetCode(data = ZERO_DEVICE_ID))
    }

    @Test
    fun internetRouteV2PersistsReopensBoundToLocalIdentityAndRetainsDisableIntent() =
        withIsolatedStore { context, profileName, store ->
            val localId = fixtureId(0x11)
            val otherLocalId = fixtureId(0x31)
            val remoteId = fixtureId(0x51)
            try {
                val route = internetRoute(remoteId, localId)
                assertTrue("save Internet routing metadata", store.save(route))

                val reopened = DebugRecoveryMetadataStore(context, profileName)
                val remote = DeviceId(remoteId)
                assertEquals(route, reopened.find(remote, localId))
                assertEquals(listOf(route), reopened.listForLocalIdentity(localId))
                assertNull("another local identity cannot read this route", reopened.find(remote, otherLocalId))
                assertTrue(reopened.allowsAutomaticResume(remote, localId))
                assertFalse(reopened.allowsAutomaticResume(remote, otherLocalId))

                assertTrue("persist explicit human disconnect", reopened.disable(remote, localId))
                val disabled = route.copy(enabled = false)
                val reopenedAgain = DebugRecoveryMetadataStore(context, profileName)
                assertEquals(disabled, reopenedAgain.find(remote, localId))
                assertEquals(listOf(disabled), reopenedAgain.listForLocalIdentity(localId))
                assertNull(reopenedAgain.find(remote, otherLocalId))
                assertFalse(reopenedAgain.allowsAutomaticResume(remote, localId))
            } finally {
                localId.fill(0)
                otherLocalId.fill(0)
                remoteId.fill(0)
            }
        }

    @Test
    fun legacyV1LanRouteRemainsReadableAndResumableAfterStoreReopen() =
        withIsolatedStore { context, profileName, _ ->
            val localId = fixtureId(0x21)
            val otherLocalId = fixtureId(0x41)
            val remoteId = fixtureId(0x61)
            try {
                val remoteHex = remoteId.toLowerHex()
                val localHex = localId.toLowerHex()
                val rawLegacyRoute =
                    """{"v":1,"remote":"$remoteHex","local":"$localHex","host":"192.168.1.44","port":41234,"durable":true,"enabled":true}"""
                assertTrue(
                    "write a v1 record only into the unique instrumented-test profile",
                    recoveryPreferences(context, profileName)
                        .edit()
                        .putString("peer_$remoteHex", rawLegacyRoute)
                        .commit(),
                )

                val expected = DebugRecoveryRoute(
                    remoteDeviceIdHex = remoteHex,
                    localDeviceIdHex = localHex,
                    host = "192.168.1.44",
                    port = 41_234,
                    durableMode = true,
                )
                val reopened = DebugRecoveryMetadataStore(context, profileName)
                val remote = DeviceId(remoteId)
                assertEquals(expected, reopened.find(remote, localId))
                assertTrue(reopened.allowsAutomaticResume(remote, localId))
                assertNull("legacy route stays bound to its local identity", reopened.find(remote, otherLocalId))
                assertEquals(listOf(expected), reopened.listForLocalIdentity(localId))
            } finally {
                localId.fill(0)
                otherLocalId.fill(0)
                remoteId.fill(0)
            }
        }

    private fun assertMalformed(code: String) {
        assertEquals(
            BootstrapParseResult.Failure(BootstrapFailure.MALFORMED),
            DebugPairingBootstrapParser.parse(code, NOW_MS),
        )
    }

    private fun internetReconnectCode(): String = internetCode()

    private fun internetCode(
        relay: String = RELAY,
        room: String = ROOM_ID,
        session: String = SESSION_ID,
        kind: String = "reconnect",
        data: String = DEVICE_ID,
    ): String = encodeInternetJson(
        """{"v":1,"relay":"$relay","room":"$room","session":"$session","kind":"$kind","data":"$data"}""",
    )

    private fun internetReconnectJson(): String =
        """{"v":1,"relay":"$RELAY","room":"$ROOM_ID","session":"$SESSION_ID","kind":"reconnect","data":"$DEVICE_ID"}"""

    private fun paddedInternetCode(json: String): String {
        var value = json
        while (value.toByteArray(StandardCharsets.UTF_8).size % 3 == 0) value += " "
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        return try {
            val padded = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP)
            assertTrue("fixture should have Base64 padding", padded.endsWith('='))
            "kpnet1:$padded"
        } finally {
            bytes.fill(0)
        }
    }

    private fun encodeInternetJson(json: String): String {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        return try {
            "kpnet1:${encodeOuterBase64(bytes)}"
        } finally {
            bytes.fill(0)
        }
    }

    private fun encodeOuterBase64(bytes: ByteArray): String = Base64.encodeToString(
        bytes,
        Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
    )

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

    private fun withIsolatedStore(block: (Context, String, DebugRecoveryMetadataStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val profileName = "instrumented-test-${UUID.randomUUID()}"
        val store = DebugRecoveryMetadataStore(context, profileName)
        assertTrue("clear only the unique test profile before use", store.clear())
        try {
            block(context, profileName, store)
        } finally {
            assertTrue("clear only the unique test profile after use", store.clear())
        }
    }

    private fun recoveryPreferences(context: Context, profileName: String) =
        context.getSharedPreferences("kp_debug_recovery_${profileName.sha256Hex()}", Context.MODE_PRIVATE)

    private fun internetRoute(remoteId: ByteArray, localId: ByteArray): DebugRecoveryRoute = DebugRecoveryRoute(
        remoteDeviceIdHex = remoteId.toLowerHex(),
        localDeviceIdHex = localId.toLowerHex(),
        host = "",
        port = 0,
        durableMode = false,
        relayOrigin = RELAY,
        roomHex = ROOM_ID,
    )

    private fun fixtureId(seed: Int): ByteArray = ByteArray(32) { index -> (seed + index).toByte() }

    private fun ByteArray.toLowerHex(): String = joinToString(separator = "") { byte ->
        "%02x".format(byte.toInt() and 0xff)
    }

    private fun String.decodeHex(): ByteArray = ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }

    private fun String.sha256Hex(): String =
        MessageDigest.getInstance("SHA-256")
            .digest(toByteArray(Charsets.UTF_8))
            .let { digest ->
                try {
                    digest.toLowerHex()
                } finally {
                    digest.fill(0)
                }
            }

    private companion object {
        const val NOW_MS = 1_800_000_000_000L
        const val EXPIRES_AT_MS = 1_800_000_123_456L
        const val RELAY = "wss://signal.kryptopass.org"
        const val ROOM_ID = "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899"
        const val SESSION_ID = "0102030405060708090a0b0c0d0e0f10"
        const val DEVICE_ID = "d2b4b7adfdb0633ea90962c4595baf0f16e74e44ba651142baf16377550b732f"
        val ZERO_ROOM_ID = "0".repeat(64)
        val ZERO_SESSION_ID = "0".repeat(32)
        val ZERO_DEVICE_ID = "0".repeat(64)
        const val INVITE_ID = "202122232425262728292a2b2c2d2e2f"
        const val INVITE_TOKEN = "404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f"
    }
}
