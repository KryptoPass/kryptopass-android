package org.kryptopass.connection

import okio.ByteString
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.sync.KeyTrust
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** The keys of this phone as Sync sees them. It only holds private keys, so every one is accepted. */
internal class HeldKeyTrust(private val keys: HeldKeys) : KeyTrust {
    override fun verify(key: ByteString, message: ByteArray, signature: ByteString): Boolean {
        val certificate = certificate(key) ?: return false
        return answer { keys.verify(certificate, key.fingerprint(), message, signature.toByteArray()) }
    }

    override fun isRevoked(key: ByteString): Boolean {
        val certificate = certificate(key) ?: return false
        return answer { keys.isRevoked(certificate) }
    }

    override fun isAccepted(key: ByteString): Boolean = certificate(key) != null

    private fun certificate(key: ByteString): ByteArray? =
        (keys.certificates() ?: throw SyncException(SyncError.STORAGE))[key.fingerprint()]

    private fun answer(ask: () -> Boolean): Boolean = try {
        ask()
    } catch (failure: OpenPgpException) {
        android.util.Log.w("KryptoPassSync", "The keyring could not answer Sync code=${failure.code}")
        throw SyncException(SyncError.STORAGE)
    }

    override fun toString(): String = "HeldKeyTrust([redacted])"
}

internal fun ByteString.fingerprint(): String = fingerprintHex(toByteArray())
