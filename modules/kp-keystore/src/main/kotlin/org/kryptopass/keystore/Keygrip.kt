package org.kryptopass.keystore

import java.math.BigInteger
import java.security.MessageDigest
import org.bouncycastle.bcpg.ECDHPublicBCPGKey
import org.bouncycastle.bcpg.EdDSAPublicBCPGKey
import org.bouncycastle.bcpg.PublicKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPPublicKey

/** The name that GnuPG gives to a component. */
internal fun keyGrip(key: PGPPublicKey): String {
    Curve25519Keygrip.of(key)?.let { return it }
    val bcpg = key.publicKeyPacket.key
    // libgcrypt hashes the RSA modulus as a signed MPI: a 0x00 is prepended when its top bit
    // is set. Bouncy Castle hashes the unsigned bytes, which gives another keygrip than
    // gpg-agent sends. BigInteger.toByteArray() is exactly the signed form.
    if (bcpg is org.bouncycastle.bcpg.RSAPublicBCPGKey) {
        return java.security.MessageDigest.getInstance("SHA-1").digest(bcpg.modulus.toByteArray())
            .joinToString("") { "%02X".format(it) }
    }
    val digest = org.bouncycastle.openpgp.operator.bc.BcPGPDigestCalculatorProvider()
        .get(org.bouncycastle.bcpg.HashAlgorithmTags.SHA1)
    return org.bouncycastle.gpg.KeyGripCalculator(digest).calculateKeygrip(bcpg)
        .joinToString("") { "%02X".format(it) }
}

/**
 * GnuPG keygrips for OpenPGP v4 Ed25519 (EdDSA legacy) and Cv25519 (ECDH) keys, which Bouncy
 * Castle's KeyGripCalculator does not support. Same computation as libgcrypt's ecc.c
 * `compute_keygrip`: SHA-1 over `(1:<name><len>:<bytes>)` for the curve parameters p, a, b, g, n
 * as libgcrypt stores them (magnitude only, no leading zeros; g as 0x04 || x || y) and the point q
 * without its 0x40 prefix. Checked against `gpg --with-keygrip` on real keys.
 */
private object Curve25519Keygrip {
    private const val ED25519_OID = "1.3.6.1.4.1.11591.15.1"
    private const val CURVE25519_OID = "1.3.6.1.4.1.3029.1.5.1"

    private val P = hex("7FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFED")
    private val N = hex("1000000000000000000000000000000014DEF9DEA2F79CD65812631A5CF5D3ED")

    private val ED25519 = listOf(
        P,
        hex("01"), // a = -1; libgcrypt hashes the magnitude
        hex("2DFC9311D490018C7338BF8688861767FF8FF5B2BEBE27548A14B235ECA6874A"), // b, negative
        hex(
            "04" + "216936D3CD6E53FEC0A4E231FDD6DC5C692CC7609525A7B2C9562D608F25D51A" +
                "6666666666666666666666666666666666666666666666666666666666666658",
        ),
        N,
    )

    private val CURVE25519 = listOf(
        P,
        hex("01DB41"),
        hex("01"),
        // libgcrypt keeps the pre-errata g_y here on purpose: the keygrip depends on it.
        hex(
            "04" + "0000000000000000000000000000000000000000000000000000000000000009" +
                "20AE19A1B8A086B4E01EDD2C7748D14C923D4D7E6D7C61B229E9C5A27ECED3D9",
        ),
        N,
    )

    /** The keygrip in upper-case hex, or null when the key is not Ed25519/Cv25519 v4. */
    fun of(key: PGPPublicKey): String? {
        val bcpg = key.publicKeyPacket.key
        val curve = when {
            key.algorithm == PublicKeyAlgorithmTags.EDDSA_LEGACY && bcpg is EdDSAPublicBCPGKey &&
                bcpg.curveOID.id == ED25519_OID -> ED25519
            key.algorithm == PublicKeyAlgorithmTags.ECDH && bcpg is ECDHPublicBCPGKey &&
                bcpg.curveOID.id == CURVE25519_OID -> CURVE25519
            else -> return null
        }
        val point = (if (bcpg is EdDSAPublicBCPGKey) bcpg.encodedPoint else (bcpg as ECDHPublicBCPGKey).encodedPoint)
        val q = prefixedPoint(point)
        val digest = MessageDigest.getInstance("SHA-1")
        (curve + listOf(q)).forEachIndexed { index, value ->
            digest.update("(1:${"pabgnq"[index]}${value.size}:".toByteArray(Charsets.US_ASCII))
            digest.update(value)
            digest.update(')'.code.toByte())
        }
        return digest.digest().joinToString("") { "%02X".format(it) }
    }

    /** The 32-byte point of the MPI 0x40 || point; anything else is rejected. */
    private fun prefixedPoint(mpi: BigInteger): ByteArray {
        val bytes = mpi.toByteArray()
        require(bytes.size == 33 && bytes[0] == 0x40.toByte()) { "unexpected Curve25519 point encoding" }
        return bytes.copyOfRange(1, 33)
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
