package org.kryptopass.core.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingVectorsTest {
    @Test
    fun pairingCanonicalBytesProofHashAndSasMatchRustLiterals() {
        val fixture = loadFixture("pairing_v1.json")
        val inputs = fixture.getAsJsonObject("inputs")
        val expected = fixture.getAsJsonObject("expected")
        val inviteId = inputs.get("invite_id_hex").asString.decodeHex()
        val token = inputs.get("raw_token_hex").asString.decodeHex()
        val invitation = PairingInvitation.create(
            inviteId,
            token,
            inputs.get("expires_at_ms").asLong.toULong(),
        )
        val session = inputs.get("session_id_hex").asString.decodeHex()
        val finalHash = inputs.get("final_noise_hash_hex").asString.decodeHex()
        val staticI = inputs.get("static_i_hex").asString.decodeHex()
        val staticR = inputs.get("static_r_hex").asString.decodeHex()
        val signingI = inputs.get("ed_i_hex").asString.decodeHex()
        val signingR = inputs.get("ed_r_hex").asString.decodeHex()

        assertArrayEquals(
            expected.get("invitation_token_hash_hex").asString.decodeHex(),
            PairingCrypto.invitationTokenHash(token).copyBytes(),
        )

        val prologue = PairingCrypto.buildPrologue(PairingMode.PAIRING, session, invitation)
        val prologueBytes = prologue.copyForProtocolUse()
        assertArrayEquals(expected.get("noise_prologue_hex").asString.decodeHex(), prologueBytes)
        assertFalse(prologue.toString().contains(token.toHex()))
        prologueBytes.fill(0)
        prologue.close()

        val context = PairingCrypto.canonicalContext(
            PairingMode.PAIRING,
            session,
            invitation,
            finalHash,
            staticI,
            staticR,
            signingI,
            signingR,
        )
        assertArrayEquals(expected.get("canonical_context_hex").asString.decodeHex(), context.encode())
        assertArrayEquals(
            expected.get("initiator_proof_message_hex").asString.decodeHex(),
            context.proofMessage(PairingRole.INITIATOR),
        )
        assertArrayEquals(
            expected.get("responder_proof_message_hex").asString.decodeHex(),
            context.proofMessage(PairingRole.RESPONDER),
        )
        assertArrayEquals(
            expected.getAsJsonArray("sas_indices").map { it.asInt }.toIntArray(),
            PairingCrypto.deriveSasIndices(context),
        )

        val sas = PairingCrypto.deriveSas(context)
        assertEquals(7, sas.size)
        val noiseVector = fixture.getAsJsonObject("noise_xx_test_vector")
        val expectedDisplay = noiseVector.getAsJsonArray("sas_emojis")
        sas.forEachIndexed { index, emoji ->
            val literal = expectedDisplay[index].asJsonObject
            assertEquals(literal.get("index").asInt, emoji.index)
            assertEquals(literal.get("emoji").asString, emoji.emoji)
            assertEquals(literal.get("name").asString, emoji.name)
        }

        assertFalse(context.toString().contains(token.toHex()))
        assertFalse(invitation.toString().contains(token.toHex()))
        invitation.close()
    }

    @Test
    fun deviceIdMatchesIndependentRfc8032PublicKeyLiteral() {
        val signingPublicKey = "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a".decodeHex()
        val expectedDeviceId = "d2b4b7adfdb0633ea90962c4595baf0f16e74e44ba651142baf16377550b732f".decodeHex()
        assertArrayEquals(expectedDeviceId, PairingCrypto.deviceId(signingPublicKey))
    }

    @Test
    fun contextDefensivelyCopiesInputsBeforeProofAndSasDerivation() {
        val fixture = loadFixture("pairing_v1.json")
        val inputs = fixture.getAsJsonObject("inputs")
        val expected = fixture.getAsJsonObject("expected")
        val inviteId = inputs.get("invite_id_hex").asString.decodeHex()
        val token = inputs.get("raw_token_hex").asString.decodeHex()
        val invitation = PairingInvitation.create(
            inviteId,
            token,
            inputs.get("expires_at_ms").asLong.toULong(),
        )
        val session = inputs.get("session_id_hex").asString.decodeHex()
        val finalHash = inputs.get("final_noise_hash_hex").asString.decodeHex()
        val staticI = inputs.get("static_i_hex").asString.decodeHex()
        val staticR = inputs.get("static_r_hex").asString.decodeHex()
        val signingI = inputs.get("ed_i_hex").asString.decodeHex()
        val signingR = inputs.get("ed_r_hex").asString.decodeHex()
        val context = PairingCrypto.canonicalContext(
            PairingMode.PAIRING,
            session,
            invitation,
            finalHash,
            staticI,
            staticR,
            signingI,
            signingR,
        )

        val canonical = context.encode()
        listOf(session, finalHash, staticI, staticR, signingI, signingR, inviteId, token).forEach { it.fill(0) }

        assertArrayEquals(expected.get("canonical_context_hex").asString.decodeHex(), canonical)
        assertArrayEquals(
            expected.getAsJsonArray("sas_indices").map { it.asInt }.toIntArray(),
            PairingCrypto.deriveSasIndices(context),
        )
        invitation.close()
    }

    @Test
    fun matrixCatalogMatchesEveryEntryInPinnedV116Json() {
        val fixture = loadFixture("matrix_sas_emoji_v1_16.json")
        val expected = fixture.getAsJsonArray("emojis")

        assertEquals(64, MatrixSasCatalog.entries.size)
        assertEquals(64, expected.size())
        expected.forEachIndexed { index, jsonElement ->
            val literal = jsonElement.asJsonObject
            val actual = MatrixSasCatalog.at(index)
            assertEquals(index, actual.index)
            assertEquals(literal.get("index").asInt, actual.index)
            assertEquals(literal.get("emoji").asString, actual.emoji)
            assertEquals(literal.get("name").asString, actual.name)
        }
    }
}
