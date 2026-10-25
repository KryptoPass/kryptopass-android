package org.kryptopass.android.pairing

internal const val DURABLE_RECOVERY_MODE = "resume"

/** Selects one current durable route per advertised device ID; authorization stays with the caller. */
internal object DebugRecoveryEndpointSelection {
    fun selectByDeviceId(endpoints: Iterable<LanPeerEndpoint>): Map<String, LanPeerEndpoint> {
        // Discovery lists endpoints in the order they were first resolved. A restarted Desktop
        // advertises a new instance while the dead one may linger until its mDNS TTL expires,
        // so among equally good addresses the most recently discovered instance wins.
        val candidatesByDevice = endpoints.withIndex()
            .filter { (_, endpoint) ->
                endpoint.mode == DURABLE_RECOVERY_MODE && endpoint.deviceIdHint != null &&
                    DebugLanAddress.isAllowed(endpoint.host) && endpoint.port in 1..65535
            }
            .groupBy { checkNotNull(it.value.deviceIdHint) }

        val preference = compareByDescending<IndexedValue<LanPeerEndpoint>> { DebugLanAddress.priority(it.value.host) }
            .thenByDescending { it.index }

        return candidatesByDevice.mapValues { (_, candidates) -> candidates.minWith(preference).value }
            .toSortedMap()
    }
}
