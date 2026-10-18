package org.kryptopass.pairinglab

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import org.bouncycastle.math.ec.rfc7748.X25519
import org.bouncycastle.math.ec.rfc8032.Ed25519
import org.kryptopass.core.protocol.PairingCrypto

/** Bouncy Castle-backed identity operations shared with the Desktop record contract. */
internal object IdentityCrypto {
    private const val SEED_SIZE = 32
    private const val SEED_MATERIAL_SIZE = 64
    private const val IDENTITY_RECORD_SIZE = 102
    private const val IDENTITY_PAYLOAD_SIZE = 70

    private val recordDomain =
        "org.kryptopass.device-identity-record.v1\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val recordMagic = byteArrayOf('K'.code.toByte(), 'P'.code.toByte(), 'I'.code.toByte(), 'D'.code.toByte())
    private val secureRandom = SecureRandom()

    fun generate(): LabIdentity {
        val seedMaterial = ByteArray(SEED_MATERIAL_SIZE)
        synchronized(secureRandom) { secureRandom.nextBytes(seedMaterial) }
        try {
            val public = publicIdentity(seedMaterial)
            validatePublicIdentity(public)
            return LabIdentity.takeOwnership(seedMaterial)
        } catch (_: Exception) {
            seedMaterial.fill(0)
            throw PairingLabException(PairingLabErrorCode.CRYPTO)
        }
    }

    fun decodeRecord(record: ByteArray): LabIdentity {
        if (record.size != IDENTITY_RECORD_SIZE) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        }
        val snapshot = record.copyOf()
        var seedMaterial: ByteArray? = null
        try {
            if (!snapshot.copyOfRange(0, 4).contentEquals(recordMagic)) {
                throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
            }
            val version = ByteBuffer.wrap(snapshot, 4, 2).order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xffff
            if (version != 1) throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)

            val expectedChecksum = recordChecksum(snapshot, 0, IDENTITY_PAYLOAD_SIZE)
            val actualChecksum = snapshot.copyOfRange(IDENTITY_PAYLOAD_SIZE, IDENTITY_RECORD_SIZE)
            val valid = MessageDigest.isEqual(expectedChecksum, actualChecksum)
            expectedChecksum.fill(0)
            actualChecksum.fill(0)
            if (!valid) throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)

            seedMaterial = snapshot.copyOfRange(6, IDENTITY_PAYLOAD_SIZE)
            val public = publicIdentity(seedMaterial)
            validatePublicIdentity(public)
            return LabIdentity.takeOwnership(seedMaterial).also { seedMaterial = null }
        } catch (error: PairingLabException) {
            throw error
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.INVALID_INPUT)
        } finally {
            seedMaterial?.fill(0)
            snapshot.fill(0)
        }
    }

    fun encodeRecord(seedMaterial: ByteArray): ByteArray {
        if (seedMaterial.size != SEED_MATERIAL_SIZE) throw PairingLabException(PairingLabErrorCode.CLOSED)
        val record = ByteArray(IDENTITY_RECORD_SIZE)
        recordMagic.copyInto(record, 0)
        ByteBuffer.wrap(record, 4, 2).order(ByteOrder.BIG_ENDIAN).putShort(1.toShort())
        seedMaterial.copyInto(record, 6)
        val checksum = recordChecksum(record, 0, IDENTITY_PAYLOAD_SIZE)
        checksum.copyInto(record, IDENTITY_PAYLOAD_SIZE)
        checksum.fill(0)
        return record
    }

    fun publicIdentity(seedMaterial: ByteArray): LabPublicIdentity {
        if (seedMaterial.size != SEED_MATERIAL_SIZE) throw PairingLabException(PairingLabErrorCode.CLOSED)
        val staticPublic = ByteArray(SEED_SIZE)
        val signingPublic = ByteArray(SEED_SIZE)
        try {
            X25519.scalarMultBase(seedMaterial, 0, staticPublic, 0)
            Ed25519.generatePublicKey(seedMaterial, SEED_SIZE, signingPublic, 0)
            return LabPublicIdentity.create(signingPublic, staticPublic)
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.CRYPTO)
        } finally {
            staticPublic.fill(0)
            signingPublic.fill(0)
        }
    }

    fun sign(signingSeed: ByteArray, message: ByteArray): ByteArray {
        if (signingSeed.size != SEED_SIZE) throw PairingLabException(PairingLabErrorCode.CLOSED)
        val signature = ByteArray(64)
        try {
            Ed25519.sign(signingSeed, 0, message, 0, message.size, signature, 0)
            return signature
        } catch (_: Exception) {
            signature.fill(0)
            throw PairingLabException(PairingLabErrorCode.CRYPTO)
        }
    }

    fun verify(signingPublicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (signingPublicKey.size != SEED_SIZE || signature.size != 64) return false
        return try {
            Ed25519.validatePublicKeyFull(signingPublicKey, 0) &&
                Ed25519.verify(signature, 0, signingPublicKey, 0, message, 0, message.size)
        } catch (_: Exception) {
            false
        }
    }
    fun deviceId(signingPublicKey: ByteArray): ByteArray =
        PairingCrypto.deviceId(signingPublicKey)

    fun validatePublicIdentity(identity: LabPublicIdentity) {
        val signing = identity.signingPublicKey()
        val static = identity.staticPublicKey()
        val deviceId = identity.deviceId()
        val probe = ByteArray(SEED_SIZE) { 0x5a }
        val agreement = ByteArray(SEED_SIZE)
        var derivedId: ByteArray? = null
        try {
            if (!Ed25519.validatePublicKeyFull(signing, 0)) {
                throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            }
            if (!X25519.calculateAgreement(probe, 0, static, 0, agreement, 0) || agreement.all { it == 0.toByte() }) {
                throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            }
            val calculatedId = PairingCrypto.deviceId(signing)
            derivedId = calculatedId
            if (!MessageDigest.isEqual(deviceId, calculatedId)) {
                throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
            }
        } catch (error: PairingLabException) {
            throw error
        } catch (_: Exception) {
            throw PairingLabException(PairingLabErrorCode.IDENTITY_MISMATCH)
        } finally {
            signing.fill(0)
            static.fill(0)
            deviceId.fill(0)
            probe.fill(0)
            agreement.fill(0)
            derivedId?.fill(0)
        }
    }

    private fun recordChecksum(bytes: ByteArray, offset: Int, length: Int): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(recordDomain)
        digest.update(bytes, offset, length)
        return digest.digest()
    }
}
