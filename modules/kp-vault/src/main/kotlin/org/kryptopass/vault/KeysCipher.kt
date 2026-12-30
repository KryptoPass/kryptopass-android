package org.kryptopass.vault

import org.kryptopass.core.VaultCipher
import org.kryptopass.core.VaultException
import org.kryptopass.keystore.OpenPgpErrorCode
import org.kryptopass.keystore.OpenPgpException
import org.kryptopass.openpgp.OpenPgp
import org.kryptopass.openpgp.OpenPgpRecipient
import org.kryptopass.openpgp.Reader

/** Reads with whichever key it is for, and writes for the certificates that are here. */
internal class KeysCipher(
    private val openPgp: OpenPgp, private val readers: List<Reader>, private val certificates: Map<String, ByteArray>,
) : VaultCipher {
    override fun encrypt(plaintext: ByteArray, recipients: List<String>): ByteArray = openPgp.encrypt(plaintext, recipients.map { fingerprint ->
        OpenPgpRecipient(certificates[fingerprint] ?: throw VaultException(VaultException.Code.MISSING_CERTIFICATE), fingerprint)
    })

    override fun decrypt(ciphertext: ByteArray): ByteArray? {
        for (reader in readers) try {
            return reader.decrypt(ciphertext)
        } catch (failure: OpenPgpException) {
            // For another key, or for an old part of this one that has another password.
            if (failure.code != OpenPgpErrorCode.WRONG_RECIPIENT && failure.code != OpenPgpErrorCode.SUBKEY_LOCKED) throw failure
        }
        return null
    }
}
