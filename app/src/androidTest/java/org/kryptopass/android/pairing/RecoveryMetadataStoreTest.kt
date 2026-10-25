package org.kryptopass.android.pairing

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.MessageDigest
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.kryptopass.devicecore.DeviceId

/** Persistence regressions for routing metadata in isolated debug profiles. */
@RunWith(AndroidJUnit4::class)
class RecoveryMetadataStoreTest {
    @Test
    fun authenticatedRoutePersistsAndCanOnlyBeReadForItsLocalIdentity() =
        withIsolatedProfile { context, profileName, store ->
            val localId = fixtureId(0x11)
            val otherLocalId = fixtureId(0x21)
            val remoteId = fixtureId(0x51)
            val invalidRemoteId = fixtureId(0x71)
            try {
                val route = routeFor(remoteId, localId)
                assertTrue("save authenticated route metadata", store.save(route))

                val reopened = DebugRecoveryMetadataStore(context, profileName)
                val remote = DeviceId(remoteId)
                assertEquals(route, reopened.find(remote, localId))
                assertEquals(listOf(route), reopened.listForLocalIdentity(localId))
                assertNull("another local identity cannot read this route", reopened.find(remote, otherLocalId))
                assertTrue(reopened.listForLocalIdentity(otherLocalId).isEmpty())

                val malformed = routeFor(invalidRemoteId, localId).copy(port = 65_536)
                assertFalse("out-of-range route is not persisted", reopened.save(malformed))
                assertNull("invalid route has no stored record", reopened.find(DeviceId(invalidRemoteId), localId))
                assertEquals(listOf(route), reopened.listForLocalIdentity(localId))
            } finally {
                localId.fill(0)
                otherLocalId.fill(0)
                remoteId.fill(0)
                invalidRemoteId.fill(0)
            }
        }

    @Test
    fun disablingPeerWithoutSavedEndpointPersistsDisabledTombstone() =
        withIsolatedProfile { context, profileName, store ->
            val localId = fixtureId(0x12)
            val remoteId = fixtureId(0x52)
            try {
                val remote = DeviceId(remoteId)
                assertNull(store.find(remote, localId))
                assertTrue("record explicit disconnect without an endpoint", store.disable(remote, localId))

                val expectedTombstone = DebugRecoveryRoute(
                    remoteDeviceIdHex = remoteId.toLowerHex(),
                    localDeviceIdHex = localId.toLowerHex(),
                    host = "",
                    port = 0,
                    durableMode = false,
                    enabled = false,
                )
                val reopened = DebugRecoveryMetadataStore(context, profileName)
                assertEquals(expectedTombstone, reopened.find(remote, localId))
                assertEquals(listOf(expectedTombstone), reopened.listForLocalIdentity(localId))
                assertFalse(reopened.find(remote, localId)?.enabled ?: true)
            } finally {
                localId.fill(0)
                remoteId.fill(0)
            }
        }

    @Test
    fun authenticatedLanRouteKeepsInternetFallbackUntilForgetAndDisableStopsAutomaticResume() =
        withIsolatedProfile { context, profileName, store ->
            val localId = fixtureId(0x19)
            val remoteId = fixtureId(0x59)
            try {
                val peer = DeviceId(remoteId)
                val savedInternetRoute = DebugRecoveryRoute(
                    remoteDeviceIdHex = remoteId.toLowerHex(),
                    localDeviceIdHex = localId.toLowerHex(),
                    host = "",
                    port = 0,
                    durableMode = false,
                    relayOrigin = "wss://signal.kryptopass.org",
                    roomHex = "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899",
                )
                val discoveredTrustedLanRoute = routeFor(
                    remoteId,
                    localId,
                    host = "192.168.1.59",
                    port = 41_259,
                )
                assertTrue("save the previously authenticated Internet route", store.save(savedInternetRoute))
                assertTrue("save the new authenticated LAN route", store.save(discoveredTrustedLanRoute))

                val reopened = DebugRecoveryMetadataStore(context, profileName)
                assertEquals(discoveredTrustedLanRoute, reopened.find(peer, localId))
                assertEquals(
                    "the earlier authenticated Internet route remains available as fallback",
                    savedInternetRoute,
                    reopened.findInternet(peer, localId),
                )
                assertTrue(reopened.allowsAutomaticResume(peer, localId))

                assertTrue("explicit disconnect records local disable intent", reopened.disable(peer, localId))
                assertEquals(
                    "disable intent may retain routing metadata, but does not authorize using it",
                    savedInternetRoute.copy(enabled = false),
                    reopened.findInternet(peer, localId),
                )
                assertFalse(
                    "disable intent suppresses automatic fallback across both saved routes",
                    reopened.allowsAutomaticResume(peer, localId),
                )

                assertTrue("forget removes the current and fallback routes", reopened.remove(peer))
                assertNull(reopened.find(peer, localId))
                assertNull(reopened.findInternet(peer, localId))
            } finally {
                localId.fill(0)
                remoteId.fill(0)
            }
        }

    @Test
    fun removeForgetsOnlyThatPeerAndClearOnlyResetsItsProfile() =
        withTwoIsolatedProfiles { context, profileA, storeA, profileB, storeB ->
            val localA = fixtureId(0x13)
            val localB = fixtureId(0x23)
            val sharedRemote = fixtureId(0x53)
            val otherRemote = fixtureId(0x63)
            try {
                val sharedPeer = DeviceId(sharedRemote)
                val routeA1 = routeFor(sharedRemote, localA, host = "192.168.1.51", port = 41_251)
                val routeA2 = routeFor(otherRemote, localA, host = "192.168.1.52", port = 41_252)
                val routeB = routeFor(sharedRemote, localB, host = "192.168.1.61", port = 41_261)

                assertTrue(storeA.save(routeA1))
                assertTrue(storeA.save(routeA2))
                assertTrue(storeB.save(routeB))

                val reopenedA = DebugRecoveryMetadataStore(context, profileA)
                val reopenedB = DebugRecoveryMetadataStore(context, profileB)
                assertTrue("forget one peer", reopenedA.remove(sharedPeer))
                assertNull(reopenedA.find(sharedPeer, localA))
                assertEquals(routeA2, reopenedA.find(DeviceId(otherRemote), localA))
                assertEquals(
                    "forgetting the peer in one profile leaves the other profile intact",
                    routeB,
                    reopenedB.find(sharedPeer, localB),
                )

                assertTrue("reset this profile's recovery metadata", reopenedA.clear())
                assertTrue(reopenedA.listForLocalIdentity(localA).isEmpty())
                assertEquals(
                    "profile reset leaves another profile's peer metadata intact",
                    routeB,
                    reopenedB.find(sharedPeer, localB),
                )
            } finally {
                localA.fill(0)
                localB.fill(0)
                sharedRemote.fill(0)
                otherRemote.fill(0)
            }
        }

    @Test
    fun automaticResumeAllowsOnlyAbsentOrEnabledMetadataBoundToTheSameIdentity() =
        withIsolatedProfile { context, profileName, store ->
            val localId = fixtureId(0x14)
            val otherLocalId = fixtureId(0x24)
            val corruptJsonPeer = fixtureId(0x34)
            val wrongTypePeer = fixtureId(0x44)
            val missingPeer = fixtureId(0x54)
            val enabledPeer = fixtureId(0x64)
            val disabledPeer = fixtureId(0x74)
            try {
                val preferences = recoveryPreferences(context, profileName)
                assertTrue(
                    "inject malformed JSON only into this isolated test profile",
                    preferences.edit()
                        .putString("peer_${corruptJsonPeer.toLowerHex()}", "{")
                        .commit(),
                )
                val wrongTypeRecord =
                    """{"v":1,"remote":"${wrongTypePeer.toLowerHex()}","local":"${localId.toLowerHex()}","host":"192.168.1.44","port":"41234","durable":true,"enabled":true}"""
                assertTrue(
                    "inject a wrong JSON value type only into this isolated test profile",
                    preferences.edit()
                        .putString("peer_${wrongTypePeer.toLowerHex()}", wrongTypeRecord)
                        .commit(),
                )

                val reopened = DebugRecoveryMetadataStore(context, profileName)
                val corruptJsonId = DeviceId(corruptJsonPeer)
                assertNull(reopened.find(corruptJsonId, localId))
                assertFalse(reopened.allowsAutomaticResume(corruptJsonId, localId))

                val wrongTypeId = DeviceId(wrongTypePeer)
                assertNull(reopened.find(wrongTypeId, localId))
                assertFalse(reopened.allowsAutomaticResume(wrongTypeId, localId))

                val missingId = DeviceId(missingPeer)
                assertFalse(preferences.contains("peer_${missingPeer.toLowerHex()}"))
                assertNull(reopened.find(missingId, localId))
                assertTrue("an absent legacy metadata key may be migrated", reopened.allowsAutomaticResume(missingId, localId))

                val enabledRoute = routeFor(enabledPeer, localId)
                assertTrue(reopened.save(enabledRoute))
                val enabledId = DeviceId(enabledPeer)
                assertEquals(enabledRoute, reopened.find(enabledId, localId))
                assertTrue(reopened.allowsAutomaticResume(enabledId, localId))
                assertFalse("enabled metadata for another identity is not reusable", reopened.allowsAutomaticResume(enabledId, otherLocalId))

                val disabledId = DeviceId(disabledPeer)
                assertTrue(reopened.disable(disabledId, localId))
                assertFalse("an explicit disconnect disables automatic resume", reopened.allowsAutomaticResume(disabledId, localId))
                assertFalse("a disabled peer is not enabled for another identity", reopened.allowsAutomaticResume(disabledId, otherLocalId))
            } finally {
                localId.fill(0)
                otherLocalId.fill(0)
                corruptJsonPeer.fill(0)
                wrongTypePeer.fill(0)
                missingPeer.fill(0)
                enabledPeer.fill(0)
                disabledPeer.fill(0)
            }
        }

    private fun withIsolatedProfile(block: (Context, String, DebugRecoveryMetadataStore) -> Unit) {
        val context = targetContext()
        val profileName = newTestProfileName()
        val store = DebugRecoveryMetadataStore(context, profileName)
        assertTrue("clear only the unique test profile before use", store.clear())
        try {
            block(context, profileName, store)
        } finally {
            assertTrue("clear only the unique test profile after use", store.clear())
        }
    }

    private fun withTwoIsolatedProfiles(
        block: (Context, String, DebugRecoveryMetadataStore, String, DebugRecoveryMetadataStore) -> Unit,
    ) {
        val context = targetContext()
        val profileA = newTestProfileName()
        val profileB = newTestProfileName()
        val storeA = DebugRecoveryMetadataStore(context, profileA)
        val storeB = DebugRecoveryMetadataStore(context, profileB)
        assertTrue("clear only the first unique test profile before use", storeA.clear())
        assertTrue("clear only the second unique test profile before use", storeB.clear())
        try {
            block(context, profileA, storeA, profileB, storeB)
        } finally {
            assertTrue("clear only the first unique test profile after use", storeA.clear())
            assertTrue("clear only the second unique test profile after use", storeB.clear())
        }
    }

    private fun targetContext(): Context =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext

    private fun recoveryPreferences(context: Context, profileName: String) =
        context.getSharedPreferences("kp_debug_recovery_${profileName.sha256Hex()}", Context.MODE_PRIVATE)

    private fun newTestProfileName(): String = "instrumented-test-${UUID.randomUUID()}"

    private fun fixtureId(seed: Int): ByteArray = ByteArray(32) { index -> (seed + index).toByte() }

    private fun routeFor(
        remoteId: ByteArray,
        localId: ByteArray,
        host: String = "192.168.1.44",
        port: Int = 41_234,
    ): DebugRecoveryRoute = DebugRecoveryRoute(
        remoteDeviceIdHex = remoteId.toLowerHex(),
        localDeviceIdHex = localId.toLowerHex(),
        host = host,
        port = port,
        durableMode = true,
    )

    private fun ByteArray.toLowerHex(): String =
        joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }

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
}
