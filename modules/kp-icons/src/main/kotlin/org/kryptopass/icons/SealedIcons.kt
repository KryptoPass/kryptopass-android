package org.kryptopass.icons

/** An OpenPGP message with icons, or asking for them. @param key the fingerprint of the one that it is for. */
class SealedIcons(val key: String, val message: ByteArray) {
    override fun toString() = "SealedIcons(<redacted>)"
}
