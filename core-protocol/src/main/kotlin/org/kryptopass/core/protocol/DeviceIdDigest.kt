package org.kryptopass.core.protocol

import java.security.MessageDigest

/**
 * The device id of an Ed25519 signing public key: SHA-256(`org.kryptopass.device-id.v1\0` || key).
 *
 * Only for the JVM modules that cannot load the shared core yet (`sync-core`, until it moves to
 * kp-sync). The app uses `org.kryptopass.peers.DeviceIds`, which asks the shared core.
 */
object DeviceIdDigest {
    private val domain = "org.kryptopass.device-id.v1\u0000".toByteArray(Charsets.US_ASCII)

    @JvmStatic
    fun of(signingPublicKey: ByteArray): ByteArray {
        if (signingPublicKey.size != 32) throw ProtocolException(ProtocolErrorCode.INVALID_FIELD, "signing_public_key")
        return MessageDigest.getInstance("SHA-256").run {
            update(domain)
            update(signingPublicKey)
            digest()
        }
    }
}
