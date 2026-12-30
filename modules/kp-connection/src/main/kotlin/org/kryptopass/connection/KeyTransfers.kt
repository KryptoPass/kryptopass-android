package org.kryptopass.connection

import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import okio.ByteString
import okio.ByteString.Companion.decodeHex
import org.kryptopass.keystore.KeyAnswer
import org.kryptopass.keystore.then

// The key of the person, to and from another device.

/** Offers a held key, locked as it is kept, to the connected device. [Controller.outgoingKey] tells the rest. */
internal suspend fun Controller.sendKey(runtime: SessionRuntime, fingerprint: String): KeyAnswer<Boolean> {
    // The format of the offer only has room for a fingerprint of version 4.
    if (fingerprint.length != 40) return KeyAnswer.Failed(IllegalStateException("key_version"))
    val certificate = keys.certificates()?.get(fingerprint) ?: return KeyAnswer.Failed(IllegalStateException("key_not_held"))
    return keys.locked(fingerprint).then { locked ->
        val challenge = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            KeyAnswer.Done(
                runtime.keySenderEnabled && runtime.keySender.start(
                    fingerprint20 = fingerprint.decodeHex().toByteArray(),
                    protectedKey = locked,
                    // Only who can read with this key can answer it, and that is the receipt.
                    encryptedChallenge = keys.encrypt(challenge, certificate, fingerprint),
                    challengeSha256 = MessageDigest.getInstance("SHA-256").digest(challenge),
                    transferId = ByteArray(16).also(SecureRandom()::nextBytes),
                ),
            )
        } catch (failure: Exception) {
            Log.w("KryptoPassKeySend", "Key send preparation failed error=${failure.javaClass.simpleName}")
            KeyAnswer.Failed(failure)
        } finally {
            challenge.fill(0)
            locked.fill(0)
        }
    }
}

/** Raw fingerprints of every private key held here. Empty means this phone holds none. */
internal fun Controller.heldPrivateKeyFingerprints(): List<ByteString> =
    keys.fingerprints().map { runCatching { it.decodeHex() }.getOrNull()?.takeIf { raw -> raw.size == 20 || raw.size == 32 } ?: return emptyList() }
        .take(MAX_VAULT_KEYS)

internal fun Controller.canSendVaultKey(): Boolean = keys.fingerprints().isNotEmpty()

/** Another key can always be kept, unless the ones that are here cannot be read. Repeated ones are refused per offer. */
internal fun Controller.keyTransferReceiverReady(): Boolean = keys.certificates() != null

/** Why this phone cannot take part, announced to the peer so it can say so. */
internal fun Controller.keyTransferUnavailableReason(): Int =
    if (keyTransferReceiverReady()) 0 else KEY_TRANSFER_UNAVAILABLE_OTHER

internal fun Controller.publishIncomingKey(runtime: SessionRuntime, transfer: KeyReceiver, value: IncomingKey?) =
    synchronized(operationLock) {
        // How it ended is told even if the session is already going away: somebody may be waiting for it.
        val last = value?.phase?.finished == true && incomingKey.value?.transferId == value.transferId
        if (last || activeSession === runtime && runtime.generation > 0L && runtime.ownsKeyReceiver(transfer)) incomingKey.value = value
    }

/** What ended stays to be read until another session starts. */
internal fun Controller.clearIncomingKey(runtime: SessionRuntime) =
    synchronized(operationLock) { if (activeSession === runtime) incomingKey.value = null }

internal fun Controller.currentKeyReceiver(): KeyReceiver? = synchronized(operationLock) {
    val runtime = activeSession ?: return@synchronized null
    runtime.keyReceiver?.takeIf(runtime::ownsKeyReceiver)
}
