package org.kryptopass.connection

/** The linked devices, or why they cannot be said yet. */
sealed interface Linked {
    data object Loading : Linked
    data class Known(val devices: List<LinkedDevice>) : Linked
    /** The identity or the trust of this phone cannot be read, so nobody can get in. */
    data object Unreadable : Linked
}

/** The ones there are to show: none while they are not known. */
val Linked.listed: List<LinkedDevice> get() = (this as? Linked.Known)?.devices.orEmpty()

/**
 * @param devices of the trust list; null while it has not been read.
 * @param profile how the identity and the trust of this phone were found the last time; null before that.
 */
internal fun linkedOf(devices: List<LinkedDevice>?, profile: PairingStatus?): Linked = when {
    devices != null -> Linked.Known(devices)
    profile == PairingStatus.NO_PROFILE -> Linked.Known(emptyList())
    profile == PairingStatus.PROFILE_ERROR || profile == PairingStatus.TRUST_ERROR -> Linked.Unreadable
    else -> Linked.Loading
}
