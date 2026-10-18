package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Test

class DebugRecoveryEndpointSelectionTest {
    @Test
    fun prefersPrivateIpv4ToUlaRegardlessOfDiscoveryOrder() {
        val ipv4 = endpoint("desktop-v4", "192.168.1.23", port = 41_000, deviceId = DEVICE_A)
        val ula = endpoint("desktop-ula", "fd12:3456::23", port = 41_000, deviceId = DEVICE_A)

        val forward = DebugRecoveryEndpointSelection.selectByDeviceId(listOf(ula, ipv4))
        val reversed = DebugRecoveryEndpointSelection.selectByDeviceId(listOf(ipv4, ula))

        assertEquals(mapOf(DEVICE_A to ipv4), forward)
        assertEquals(forward, reversed)
    }

    @Test
    fun keepsSeparatePreferredEndpointsForDistinctDeviceIds() {
        val deviceAIpv4 = endpoint("a-v4", "192.168.1.23", 41_000, DEVICE_A)
        val deviceAUla = endpoint("a-ula", "fd12:3456::23", 41_000, DEVICE_A)
        val deviceBIpv4 = endpoint("b-v4", "192.168.1.24", 41_001, DEVICE_B)
        val deviceBUla = endpoint("b-ula", "fd12:3456::24", 41_001, DEVICE_B)

        val selected = DebugRecoveryEndpointSelection.selectByDeviceId(
            listOf(deviceAUla, deviceBIpv4, deviceBUla, deviceAIpv4),
        )

        assertEquals(setOf(DEVICE_A, DEVICE_B), selected.keys)
        assertEquals(deviceAIpv4, selected[DEVICE_A])
        assertEquals(deviceBIpv4, selected[DEVICE_B])
    }

    @Test
    fun resolvesEqualPriorityByHostThenNumericPortThenServiceNameIndependentOfOrder() {
        val expected = endpoint("a-service", "192.168.1.2", 80, DEVICE_A)
        val candidates = listOf(
            endpoint("z-service", "192.168.1.2", 80, DEVICE_A),
            endpoint("a-service", "192.168.1.2", 100, DEVICE_A),
            endpoint("z-host", "192.168.1.9", 1, DEVICE_A),
            expected,
        )

        val forward = DebugRecoveryEndpointSelection.selectByDeviceId(candidates)
        val reversed = DebugRecoveryEndpointSelection.selectByDeviceId(candidates.reversed())

        assertEquals(expected, forward[DEVICE_A])
        assertEquals(forward, reversed)
    }

    @Test
    fun rejectsNonDurableOrInvalidRecoveryEndpoints() {
        val valid = endpoint("valid", "192.168.1.23", 41_000, DEVICE_A)
        val rejected = listOf(
            valid.copy(mode = "manual"),
            valid.copy(deviceIdHint = null),
            valid.copy(host = "8.8.8.8"),
            valid.copy(port = 0),
            valid.copy(port = 65_536),
        )

        assertEquals(
            mapOf(DEVICE_A to valid),
            DebugRecoveryEndpointSelection.selectByDeviceId(rejected + valid),
        )
    }

    private fun endpoint(
        serviceName: String,
        host: String,
        port: Int,
        deviceId: String,
    ) = LanPeerEndpoint(
        serviceName = serviceName,
        host = host,
        port = port,
        mode = "resume",
        deviceIdHint = deviceId,
    )

    private companion object {
        val DEVICE_A = "a".repeat(64)
        val DEVICE_B = "b".repeat(64)
    }
}
