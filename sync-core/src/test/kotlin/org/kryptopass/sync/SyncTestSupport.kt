package org.kryptopass.sync

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import okio.ByteString
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.math.ec.rfc7748.X25519
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.kryptopass.core.protocol.PairingCrypto

internal fun loadSyncFixture(name: String): JsonObject {
    val fixtureRoot = checkNotNull(System.getProperty("kp.sync.fixtureDir")) {
        "Gradle must provide kp.sync.fixtureDir"
    }
    return JsonParser.parseString(File(fixtureRoot, name).readText()).asJsonObject
}

internal fun JsonObject.hex(name: String): ByteArray = get(name).asString.decodeHex()

internal fun String.decodeHex(): ByteArray {
    require(length % 2 == 0) { "hex value has odd length" }
    return ByteArray(length / 2) { index ->
        substring(index * 2, index * 2 + 2).toInt(16).toByte()
    }
}

internal fun ByteArray.toByteString(): ByteString = ByteString.of(*this)

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal data class SyntheticSigner(
    val identity: SyncIdentity,
    val privateKey: Ed25519PrivateKeyParameters,
)

internal fun signerFromFixture(fixture: JsonObject): SyntheticSigner {
    val staticSeed = fixture.hex("static_seed_hex")
    val signingPrivateKey = Ed25519PrivateKeyParameters(fixture.hex("signing_seed_hex"), 0)
    val staticPublicKey = ByteArray(32)
    X25519.scalarMultBase(staticSeed, 0, staticPublicKey, 0)
    staticSeed.fill(0)
    val signingPublicKey = signingPrivateKey.generatePublicKey().encoded
    val publicIdentity = SyncPublicIdentity(
        deviceId = PairingCrypto.deviceId(signingPublicKey).toByteString(),
        signingPublicKey = signingPublicKey.toByteString(),
        staticPublicKey = staticPublicKey.toByteString(),
    )
    return SyntheticSigner(
        identity = object : SyncIdentity {
            override val publicIdentity: SyncPublicIdentity = publicIdentity

            override fun sign(message: ByteArray): ByteArray {
                val signer = Ed25519Signer()
                signer.init(true, signingPrivateKey)
                signer.update(message, 0, message.size)
                return signer.generateSignature()
            }
        },
        privateKey = signingPrivateKey,
    )
}

internal fun rawBatch(vaultId: ByteArray, revision: ByteArray): ByteArray =
    ProtoWriter().bytesField(1, vaultId).bytesField(2, revision).toByteArray()

internal class ProtoWriter {
    private val bytes = ArrayList<Byte>()

    fun bytesField(number: Int, value: ByteArray): ProtoWriter {
        varint((number shl 3) or 2)
        varint(value.size.toLong())
        value.forEach(bytes::add)
        return this
    }

    fun varintField(number: Int, value: Long): ProtoWriter {
        varint(number shl 3)
        varint(value)
        return this
    }

    fun raw(value: ByteArray): ProtoWriter {
        value.forEach(bytes::add)
        return this
    }

    fun toByteArray(): ByteArray = ByteArray(bytes.size) { bytes[it] }

    private fun varint(input: Int) = varint(input.toLong())

    private fun varint(input: Long) {
        var value = input
        while (value and -128L != 0L) {
            bytes.add(((value.toInt() and 0x7f) or 0x80).toByte())
            value = value ushr 7
        }
        bytes.add(value.toByte())
    }
}

internal fun expectSyncError(expected: SyncError, block: () -> Unit) {
    try {
        block()
        fail("expected SyncException($expected)")
    } catch (failure: SyncException) {
        assertEquals(expected, failure.code)
    }
}
