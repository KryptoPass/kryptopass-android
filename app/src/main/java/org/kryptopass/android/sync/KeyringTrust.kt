package org.kryptopass.android.sync

import java.util.Locale
import okio.ByteString
import org.kryptopass.openpgp.OpenPgpEngine
import org.kryptopass.openpgp.OpenPgpException
import org.kryptopass.sync.KeyTrust
import org.kryptopass.sync.SyncError
import org.kryptopass.sync.SyncException

/** The keys of this phone as Sync sees them. It only holds private keys, so every one is accepted. */
class KeyringTrust(
    /** Fingerprint and public certificate of each held key, or null when they cannot be read. */
    private val held: () -> Map<String, ByteArray>?,
    private val engine: OpenPgpEngine = OpenPgpEngine(),
) : KeyTrust {
    override fun verify(key: ByteString, message: ByteArray, signature: ByteString): Boolean {
        val certificate = certificate(key) ?: return false
        return answer { engine.verifyStatement(certificate, key.fingerprint(), message, signature.toByteArray()) }
    }

    override fun isRevoked(key: ByteString): Boolean {
        val certificate = certificate(key) ?: return false
        return answer { engine.isRevoked(certificate) }
    }

    override fun isAccepted(key: ByteString): Boolean = certificate(key) != null

    private fun certificate(key: ByteString): ByteArray? =
        (held() ?: throw SyncException(SyncError.STORAGE))[key.fingerprint()]

    private fun answer(ask: () -> Boolean): Boolean = try {
        ask()
    } catch (failure: OpenPgpException) {
        android.util.Log.w("KryptoPassSync", "The keyring could not answer Sync code=${failure.code}")
        throw SyncException(SyncError.STORAGE)
    }

    override fun toString(): String = "KeyringTrust([redacted])"
}

internal fun ByteString.fingerprint(): String = hex().uppercase(Locale.ROOT)
