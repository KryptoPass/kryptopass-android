package org.kryptopass.android.sync

import okio.ByteString

/** Signs a statement with a key whose passphrase was typed for it; returns the detached signature. */
typealias StatementSigner = (message: ByteArray) -> ByteArray

/** What an OpenPGP key says about devices: this one writes in its name, or another no longer does. */
interface DeviceAuthority {
    /** Certifies this device with a held key. Does nothing if the key certified it before. */
    fun certify(fingerprint: String, sign: StatementSigner)

    /** The held keys that certify [device]. */
    fun certifying(device: ByteString): List<String>

    /**
     * Takes back, for good, what a held key certified about [device]. What this vault already has from it
     * stays, signed again by this device.
     */
    fun revoke(device: ByteString, fingerprint: String, sign: StatementSigner)
}

/** The key took back this device's certificate: only a new device identity can be certified again. */
class DeviceRevokedException : Exception("device_revoked")
