package org.kryptopass.android.vault.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer

data class PassphraseComputer(val deviceId: String, val name: String, val consent: String)

/** Owned secret bytes inside the biometric-sealed keyring. Never included in UI state. */
class RememberedPassphrase(
    val bytes: ByteArray,
    val useForVault: Boolean,
    val verifiedGrips: Set<String>,
    val computers: List<PassphraseComputer>,
) {
    init {
        require(bytes.size in 1..1024 && verifiedGrips.size in 1..64 && computers.size <= 32)
        require(verifiedGrips.all { it.matches(Regex("[0-9A-F]{40}")) })
        require(computers.map { it.deviceId }.toSet().size == computers.size)
        require(computers.all {
            it.deviceId.matches(Regex("[0-9a-f]{64}")) && it.name.length <= 128 && it.consent.length in 1..128
        })
    }

    fun copyOwned() = RememberedPassphrase(bytes.copyOf(), useForVault, verifiedGrips, computers)
    fun wipe() = bytes.fill(0)
    override fun toString() = "RememberedPassphrase(<redacted>)"
}

/** Bounded local payload extension. It is encrypted with the key blocks, never sent over Sync. */
internal object RememberedPassphraseCodec {
    fun encode(values: List<RememberedPassphrase?>): ByteArray {
        val buffer = WipingOutput()
        try {
            DataOutputStream(buffer).use { out ->
                out.writeByte(1)
                values.forEach { value ->
                    out.writeBoolean(value != null)
                    if (value != null) {
                        out.writeInt(value.bytes.size)
                        out.write(value.bytes)
                        out.writeBoolean(value.useForVault)
                        out.writeInt(value.verifiedGrips.size)
                        value.verifiedGrips.sorted().forEach(out::writeUTF)
                        out.writeInt(value.computers.size)
                        value.computers.forEach {
                            out.writeUTF(it.deviceId)
                            out.writeUTF(it.name)
                            out.writeUTF(it.consent)
                        }
                    }
                }
            }
            return buffer.toByteArray()
        } finally { buffer.wipe() }
    }

    fun decode(payload: ByteArray, offset: Int, blocks: List<ProtectedKeyBlock>): Boolean = try {
        DataInputStream(ByteArrayInputStream(payload, offset, payload.size - offset)).use { input ->
            require(input.readUnsignedByte() == 1)
            blocks.forEach { block ->
                if (input.readBoolean()) {
                    val size = input.readInt().also { require(it in 1..1024) }
                    val secret = ByteArray(size)
                    var owned = false
                    try {
                        input.readFully(secret)
                        val local = input.readBoolean()
                        val grips = List(input.readInt().also { require(it in 1..64) }) { input.readUTF() }
                        require(grips.toSet().size == grips.size)
                        val peers = List(input.readInt().also { require(it in 0..32) }) {
                            PassphraseComputer(input.readUTF(), input.readUTF(), input.readUTF())
                        }
                        block.remembered = RememberedPassphrase(secret, local, grips.toSet(), peers)
                        owned = true
                    } finally { if (!owned) secret.fill(0) }
                }
            }
            require(input.available() == 0)
            true
        }
    } catch (_: Exception) { false }

    private class WipingOutput : ByteArrayOutputStream() {
        fun wipe() { buf.fill(0); reset() }
    }
}

/** Encoding helpers avoid making immutable Strings containing a passphrase. */
object PassphraseEncoding {
    fun bytes(chars: CharArray): ByteArray {
        val buffer = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(chars))
        return try { ByteArray(buffer.remaining()).also(buffer::get) }
        finally { if (buffer.hasArray()) buffer.array().fill(0) }
    }

    fun chars(bytes: ByteArray): CharArray {
        val buffer = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes))
        return try { CharArray(buffer.remaining()).also(buffer::get) }
        finally { if (buffer.hasArray()) buffer.array().fill('\u0000') }
    }
}
