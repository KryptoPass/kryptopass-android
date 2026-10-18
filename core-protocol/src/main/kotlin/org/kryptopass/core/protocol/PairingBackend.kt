package org.kryptopass.core.protocol

/** Runtime state exposed by a pairing backend implementation. */
enum class PairingBackendAvailability {
    AVAILABLE,
    UNAVAILABLE,
}

/**
 * Extension point for a reviewed Noise XX adapter. This module intentionally
 * ships no production handshake implementation and performs no trust changes.
 */
interface PairingBackend {
    val availability: PairingBackendAvailability
    val unavailableReason: String?
}

/** Safe default until a Noise backend has been reviewed and integrated. */
object UnavailablePairingBackend : PairingBackend {
    override val availability: PairingBackendAvailability = PairingBackendAvailability.UNAVAILABLE
    override val unavailableReason: String = "No reviewed Noise backend is installed"
}

/** Default backend selection for callers that do not inject an adapter. */
object PairingBackends {
    val default: PairingBackend = UnavailablePairingBackend
}
