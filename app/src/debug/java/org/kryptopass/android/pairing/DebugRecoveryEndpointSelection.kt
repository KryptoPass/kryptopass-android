package org.kryptopass.android.pairing

internal const val DURABLE_RECOVERY_MODE = "resume"

/** Selects one current durable route per advertised device ID; authorization stays with the caller. */
internal object DebugRecoveryEndpointSelection {
    fun selectByDeviceId(endpoints: Iterable<LanPeerEndpoint>): Map<String, LanPeerEndpoint> {
        val candidatesByDevice = endpoints.asSequence()
            .filter { endpoint ->
                endpoint.mode == DURABLE_RECOVERY_MODE && endpoint.deviceIdHint != null &&
                    DebugLanAddress.isAllowed(endpoint.host) && endpoint.port in 1..65535
            }
            .groupBy { checkNotNull(it.deviceIdHint) }

        val preference = compareByDescending<LanPeerEndpoint> { DebugLanAddress.priority(it.host) }
            .thenBy { it.host }
            .thenBy { it.port }
            .thenBy { it.serviceName }

        return candidatesByDevice.mapValues { (_, candidates) -> candidates.minWith(preference) }
            .toSortedMap()
    }
}
