package org.kryptopass.keystore

/**
 * A component of a key: the primary or a subkey. OpenPGP protects each one apart, so in one key some can have a
 * passphrase, others another one and others none. It is all public data.
 *
 * @param decrypts messages of any time, also with a subkey that is no longer used.
 * @param encrypts whether new messages go to it.
 * @param signs whether it is the one that signs: the newest that can.
 */
class KeyPart(
    val keygrip: String, val keyId: Long, val primary: Boolean,
    val decrypts: Boolean, val encrypts: Boolean, val signs: Boolean, val protection: Protection,
) {
    enum class Protection {
        Passphrase,
        /** Whoever has the bytes has the secret. */
        None,
        /** Its secret is not here: it was left out when exporting, or is in a card. */
        Missing,
    }

    override fun toString() = "KeyPart(primary=$primary, protection=$protection)"
}
