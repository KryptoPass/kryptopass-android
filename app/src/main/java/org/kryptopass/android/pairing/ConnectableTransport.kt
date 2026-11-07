package org.kryptopass.android.pairing

import org.kryptopass.peers.PairingTransport

/** A pairing carrier whose blocking connection setup is performed by its caller. */
interface ConnectableTransport : PairingTransport {
    fun connect()
}
