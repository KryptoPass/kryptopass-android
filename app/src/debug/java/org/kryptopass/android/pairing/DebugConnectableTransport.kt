package org.kryptopass.android.pairing

import org.kryptopass.pairinglab.PairingLabTransport

/** A pairing carrier whose blocking connection setup is performed by its caller. */
interface DebugConnectableTransport : PairingLabTransport {
    fun connect()
}
