package org.kryptopass.connection

import java.security.MessageDigest
import org.kryptopass.peers.DeviceIdentity
import org.kryptopass.peers.PairingErrorCode
import org.kryptopass.peers.PairingException
import org.kryptopass.peers.PublicIdentity
import org.kryptopass.peers.TrustRepository

// Whether who answered is who is trusted.

internal fun Controller.trustMatchesExact(
    identity: DeviceIdentity,
    trust: TrustRepository,
    expectedPeer: PublicIdentity,
): Boolean {
    val localId = identity.publicIdentity().deviceId()
    return try {
        trust.localDeviceId().let { persistedLocalId ->
            try { MessageDigest.isEqual(localId, persistedLocalId) } finally { persistedLocalId.fill(0) }
        } && runCatching {
            expectedPeer.validate()
            val peerId = expectedPeer.deviceId()
            try { trust.lookupTrustedPeer(peerId)?.let { samePublicIdentity(expectedPeer, it) } == true }
            finally { peerId.fill(0) }
        }.getOrDefault(false)
    } finally {
        localId.fill(0)
    }
}

internal fun Controller.ensurePersistedTrustMatches(trust: TrustRepository, expected: PublicIdentity) {
    val id = expected.deviceId()
    val persisted = try {
        trust.lookupTrustedPeer(id)
    } finally {
        id.fill(0)
    } ?: throw PairingException(PairingErrorCode.TRUST_FAILURE)
    if (!samePublicIdentity(expected, persisted)) {
        throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
    }
    try {
        persisted.validate()
    } catch (_: Exception) {
        throw PairingException(PairingErrorCode.IDENTITY_MISMATCH)
    }
}

internal fun samePublicIdentity(left: PublicIdentity, right: PublicIdentity): Boolean {
    val leftId = left.deviceId()
    val rightId = right.deviceId()
    val leftSigning = left.signingPublicKey()
    val rightSigning = right.signingPublicKey()
    val leftStatic = left.staticPublicKey()
    val rightStatic = right.staticPublicKey()
    return try {
        MessageDigest.isEqual(leftId, rightId) &&
            MessageDigest.isEqual(leftSigning, rightSigning) &&
            MessageDigest.isEqual(leftStatic, rightStatic)
    } finally {
        leftId.fill(0)
        rightId.fill(0)
        leftSigning.fill(0)
        rightSigning.fill(0)
        leftStatic.fill(0)
        rightStatic.fill(0)
    }
}
