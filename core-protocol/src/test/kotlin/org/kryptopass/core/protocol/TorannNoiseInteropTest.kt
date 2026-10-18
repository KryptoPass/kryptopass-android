package org.kryptopass.core.protocol

import com.stonygrey.torann.NoiseProtocol
import com.stonygrey.torann.TorannTestApi
import com.stonygrey.torann.Transport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Runs the Rust Snow 0.10 golden XX transcript through Torann 0.3.1 on the JVM. */
class TorannNoiseInteropTest {
    @OptIn(TorannTestApi::class)
    @Test
    fun torannNoiseXxMatchesSnowMessageAndTranscriptHashLiterals() {
        val fixture = loadFixture("pairing_v1.json")
        val expected = fixture.getAsJsonObject("expected")
        val vector = fixture.getAsJsonObject("noise_xx_test_vector")
        val prologue = expected.get("noise_prologue_hex").asString.decodeHex()
        val staticInitiator = vector.get("static_i_private_hex").asString.decodeHex()
        val staticResponder = vector.get("static_r_private_hex").asString.decodeHex()
        val ephemeralInitiator = vector.get("ephemeral_i_private_hex").asString.decodeHex()
        val ephemeralResponder = vector.get("ephemeral_r_private_hex").asString.decodeHex()
        val payloadInitiator = vector.get("initiator_payload_hex").asString.decodeHex()
        val payloadResponder = vector.get("responder_payload_hex").asString.decodeHex()
        val protocol = NoiseProtocol.parse("Noise_XX_25519_AESGCM_SHA256")
        val staticKeyInitiator = protocol.createKeyPair(staticInitiator)
        val staticKeyResponder = protocol.createKeyPair(staticResponder)
        val initiator = protocol.createHandshake(
            initiator = true,
            localStatic = staticKeyInitiator,
            prologue = prologue,
        )
        val responder = protocol.createHandshake(
            initiator = false,
            localStatic = staticKeyResponder,
            prologue = prologue,
        )
        initiator.setFixedEphemeral(ephemeralInitiator)
        responder.setFixedEphemeral(ephemeralResponder)
        var initiatorTransport: Transport? = null
        var responderTransport: Transport? = null

        try {
            val message1 = initiator.writeMessage().message
            assertArrayEquals(vector.get("message_1_hex").asString.decodeHex(), message1)
            assertArrayEquals(ByteArray(0), responder.readMessage(message1).payload)

            val message2 = responder.writeMessage(payloadResponder).message
            assertArrayEquals(vector.get("message_2_hex").asString.decodeHex(), message2)
            assertArrayEquals(payloadResponder, initiator.readMessage(message2).payload)

            val finalWrite = initiator.writeMessage(payloadInitiator)
            initiatorTransport = finalWrite.transport
            assertArrayEquals(vector.get("message_3_hex").asString.decodeHex(), finalWrite.message)
            assertArrayEquals(vector.get("final_noise_hash_hex").asString.decodeHex(), finalWrite.handshakeHash)
            val finalRead = responder.readMessage(finalWrite.message)
            responderTransport = finalRead.transport
            assertArrayEquals(payloadInitiator, finalRead.payload)
            assertArrayEquals(vector.get("final_noise_hash_hex").asString.decodeHex(), finalRead.handshakeHash)
            assertEquals(
                vector.get("final_noise_hash_hex").asString,
                checkNotNull(finalRead.handshakeHash).toHex(),
            )
        } finally {
            initiatorTransport?.close()
            responderTransport?.close()
            initiator.close()
            responder.close()
            staticKeyInitiator.close()
            staticKeyResponder.close()
            prologue.fill(0)
            staticInitiator.fill(0)
            staticResponder.fill(0)
            ephemeralInitiator.fill(0)
            ephemeralResponder.fill(0)
            payloadInitiator.fill(0)
            payloadResponder.fill(0)
        }
    }
}
