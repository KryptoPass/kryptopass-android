package org.kryptopass.keystore

import org.bouncycastle.bcpg.PublicSubkeyPacket
import org.bouncycastle.bcpg.SecretKeyPacket
import org.bouncycastle.bcpg.SecretSubkeyPacket
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.api.OpenPGPKey

/** A key that kp-openpgp can use without a passphrase. It shows no secret. */
sealed class OpenKey {
    /** Canonical uppercase fingerprint of the key; public metadata. */
    abstract val fingerprint: String
    abstract val parts: List<KeyPart>
    /** The keygrips of the [parts] that are open. */
    abstract val openKeygrips: Set<String>

    @KeyMaterial abstract fun locked(): List<PGPPublicKey>
    @KeyMaterial abstract fun <T> withOpenKey(operation: (OpenPGPKey, String) -> T): T
}

/** An [UnlockedOpenPgpKey] for a while: closing it leaves whoever has it without the key, which stays open. */
class LentOpenPgpKey internal constructor(key: UnlockedOpenPgpKey) : OpenKey(), AutoCloseable {
    @Volatile private var key: UnlockedOpenPgpKey? = key
    override val fingerprint = key.fingerprint
    override val parts = key.parts
    override val openKeygrips get() = lent().openKeygrips

    @KeyMaterial override fun locked() = lent().locked()
    @KeyMaterial override fun <T> withOpenKey(operation: (OpenPGPKey, String) -> T): T = lent().withOpenKey(operation)
    override fun close() { key = null }

    private fun lent() = key ?: throw OpenPgpException(OpenPgpErrorCode.KEY_CLOSED)
    override fun toString() = "LentOpenPgpKey(redacted)"
}

/** Sensitive session for the selected key. It exposes no key material and redacts toString(). */
class UnlockedOpenPgpKey internal constructor(
    ring: PGPSecretKeyRing,
    components: List<OpenPGPKey.OpenPGPSecretKey>,
    override val parts: List<KeyPart>,
    override val fingerprint: String,
    private val assemble: (PGPSecretKeyRing) -> OpenPGPKey,
) : OpenKey(), AutoCloseable {
    private val lock = Any()
    // Every component, the opened ones without protection. Never serialized or written.
    private var ring: PGPSecretKeyRing? = ring
    private var waiting = components
    private var key: OpenPGPKey? = null
    // The bytes that the opened components of [ring] read, so that closing wipes them.
    private val secrets = ArrayList<ByteArray>()

    /** @param unlock opens a component, or null if it stays locked. @return the ones opened now. */
    internal fun open(unlock: (OpenPGPKey.OpenPGPSecretKey) -> OpenPGPKey.OpenPGPPrivateKey?): List<PGPPublicKey> = synchronized(lock) {
        var full = ring ?: throw OpenPgpException(OpenPgpErrorCode.KEY_CLOSED)
        val opened = waiting.filter { component ->
            unlock(component)?.also { full = PGPSecretKeyRing.insertSecretKey(full, unprotected(it)) } != null
        }
        if (opened.isNotEmpty()) {
            ring = full
            waiting = waiting - opened.toSet()
            // The library stops at a locked component even if another one decrypts: it must not see them.
            key = assemble(waiting.map { it.pgpSecretKey }.filter { !it.isMasterKey }.fold(full, PGPSecretKeyRing::removeSecretKey))
        }
        opened.map { it.pgpSecretKey.publicKey }
    }

    /** The library's own form of a key without passphrase (RFC 9580, 5.5.3), over bytes that this session owns. */
    private fun unprotected(opened: OpenPGPKey.OpenPGPPrivateKey): PGPSecretKey {
        val pair = opened.keyPair
        val material = pair.privateKey.privateKeyDataPacket.encoded
        val secret = ByteArray(material.size + 2)
        try {
            material.copyInto(secret)
            val checksum = material.sumOf { it.toInt() and 0xff }
            secret[material.size] = (checksum ushr 8).toByte()
            secret[material.size + 1] = checksum.toByte()
        } finally {
            material.fill(0)
        }
        secrets += secret
        val public = opened.secretKey.pgpSecretKey.publicKey
        val packet = public.publicKeyPacket
        return PGPSecretKey(
            if (packet is PublicSubkeyPacket) SecretSubkeyPacket(packet, SymmetricKeyAlgorithmTags.NULL, null, null, secret)
            else SecretKeyPacket(packet, SymmetricKeyAlgorithmTags.NULL, null, null, secret),
            public,
        )
    }

    /** Whether anything of it is open. */
    val isOpen: Boolean get() = synchronized(lock) { key != null }

    @KeyMaterial override fun locked() = synchronized(lock) { waiting.map { it.pgpSecretKey.publicKey } }

    override val openKeygrips: Set<String> get() = synchronized(lock) {
        if (ring == null) return emptySet()
        val closed = waiting.map { it.pgpSecretKey.keyID }.toSet()
        parts.filter { it.protection != KeyPart.Protection.Missing && it.keyId !in closed }.map { it.keygrip }.toSet()
    }

    fun lend() = LentOpenPgpKey(this)

    @KeyMaterial override fun <T> withOpenKey(
        operation: (OpenPGPKey, String) -> T,
    ): T = synchronized(lock) {
        val openKey = key ?: throw OpenPgpException(if (ring == null) OpenPgpErrorCode.KEY_CLOSED else OpenPgpErrorCode.SUBKEY_LOCKED)
        operation(openKey, fingerprint)
    }

    /** Wipes what was open. What the library copied while decrypting goes with the garbage collector. */
    override fun close() {
        synchronized(lock) {
            secrets.forEach { it.fill(0) }
            secrets.clear()
            key = null
            ring = null
            waiting = emptyList()
        }
    }

    override fun toString(): String = "UnlockedOpenPgpKey(redacted)"
}
