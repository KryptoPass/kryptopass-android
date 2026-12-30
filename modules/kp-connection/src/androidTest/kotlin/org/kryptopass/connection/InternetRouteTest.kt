package org.kryptopass.connection

import android.content.Context
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.charset.StandardCharsets
import java.util.UUID
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import okio.ByteString.Companion.toByteString
import org.kryptopass.protocol.v1.PairingInvite
import org.kryptopass.devices.DeviceId

/** Real-Android isolated routing-metadata contract checks. */
@RunWith(AndroidJUnit4::class)
class InternetRouteTest {
    @Test
    fun internetRoutePersistsReopensBoundToLocalIdentityAndRetainsDisableIntent() =
        withIsolatedStore { context, profileName, store ->
            val localId = fixtureId(0x11)
            val otherLocalId = fixtureId(0x31)
            val remoteId = fixtureId(0x51)
            try {
                val route = internetRoute(remoteId, localId)
                assertTrue("save Internet routing metadata", store.save(route))

                val reopened = RecoveryMetadataStore(context, profileName)
                val remote = DeviceId(remoteId)
                assertEquals(route, reopened.find(remote, localId))
                assertEquals(listOf(route), reopened.listForLocalIdentity(localId))
                assertNull("another local identity cannot read this route", reopened.find(remote, otherLocalId))
                assertTrue(reopened.allowsAutomaticResume(remote, localId))
                assertFalse(reopened.allowsAutomaticResume(remote, otherLocalId))

                assertTrue("persist explicit human disconnect", reopened.disable(remote, localId))
                val disabled = route.copy(enabled = false)
                val reopenedAgain = RecoveryMetadataStore(context, profileName)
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

    private fun withIsolatedStore(block: (Context, String, RecoveryMetadataStore) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val profileName = "instrumented-test-${UUID.randomUUID()}"
        val store = RecoveryMetadataStore(context, profileName)
        assertTrue("clear only the unique test profile before use", store.clear())
        try {
            block(context, profileName, store)
        } finally {
            assertTrue("clear only the unique test profile after use", store.clear())
        }
    }

    private fun internetRoute(remoteId: ByteArray, localId: ByteArray): RecoveryRoute = RecoveryRoute(
        remoteDeviceIdHex = remoteId.toLowerHex(),
        localDeviceIdHex = localId.toLowerHex(),
        host = "",
        port = 0,
        relayOrigin = RELAY,
        roomHex = ROOM_ID,
    )

    private fun fixtureId(seed: Int): ByteArray = ByteArray(32) { index -> (seed + index).toByte() }

    private fun ByteArray.toLowerHex(): String = joinToString(separator = "") { byte ->
        "%02x".format(byte.toInt() and 0xff)
    }

    private companion object {
        const val RELAY = "wss://signal.kryptopass.org"
        const val ROOM_ID = "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899"
    }
}
