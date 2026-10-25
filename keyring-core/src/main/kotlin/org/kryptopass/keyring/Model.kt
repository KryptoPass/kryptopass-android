package org.kryptopass.keyring

import java.util.Date

/** Public metadata read from a key or certificate. Nothing here holds secret bytes. */
data class KeyInfo(
    val fingerprint: Fingerprint,
    val userIds: List<UserIdInfo>,
    /** The primary key first, then its subkeys. */
    val subkeys: List<SubkeyInfo>,
    val hasSecret: Boolean,
    val canEncrypt: Boolean,
    val canSign: Boolean,
    val canCertify: Boolean,
    val canAuthenticate: Boolean,
    val revoked: Boolean,
    val expired: Boolean,
    val createdAt: Date?,
    val expiresAt: Date?,
) {
    /** Revoked and expired keys cannot be used. */
    val isUsable: Boolean get() = !(revoked || expired)
    val primaryUserId: UserIdInfo? get() = userIds.firstOrNull { it.primary } ?: userIds.firstOrNull()

    override fun toString() = "KeyInfo(fingerprint=${fingerprint.value}, userIds=${userIds.size}, subkeys=${subkeys.size})"
}

data class UserIdInfo(
    /** The complete user ID as stored in the key. */
    val id: String,
    val name: String?,
    val email: String?,
    val primary: Boolean,
    val revoked: Boolean,
) {
    override fun toString() = "UserIdInfo(<redacted>, primary=$primary, revoked=$revoked)"
}

data class SubkeyInfo(
    val fingerprint: Fingerprint,
    val primary: Boolean,
    /** Display name such as "Ed25519", "Cv25519" or "RSA 3072". */
    val algorithm: String,
    val createdAt: Date?,
    val expiresAt: Date?,
    val canEncrypt: Boolean,
    val canSign: Boolean,
    val canCertify: Boolean,
    val canAuthenticate: Boolean,
    val revoked: Boolean,
    val expired: Boolean,
)
