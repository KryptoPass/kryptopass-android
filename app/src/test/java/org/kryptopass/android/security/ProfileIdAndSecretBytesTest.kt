package org.kryptopass.android.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileIdAndSecretBytesTest {
    @Test
    fun profileIdsAcceptOnlyBoundedPathIndependentAscii() {
        assertTrue(ProfileId.parse("primary_01") is SecurityResult.Success)
        assertTrue(ProfileId.parse("A-${"x".repeat(126)}") is SecurityResult.Success)

        listOf(
            "",
            "x".repeat(129),
            "../profile",
            "profile/name",
            "profile\\name",
            "profile with spaces",
            "café",
        ).forEach { candidate ->
            assertEquals(candidate, SecurityResult.Failure(SecurityError.INVALID_PROFILE_ID), ProfileId.parse(candidate))
        }
    }

    @Test
    fun secretBytesOwnsCopyAndWipesBorrowedBufferOnClose() {
        val source = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val secret = (SecretBytes.copyOf(source) as SecurityResult.Success).value

        source.fill(0)
        assertEquals(4, secret.size)

        var borrowed: ByteArray? = null
        val borrowedResult = secret.useBorrowed { bytes ->
            borrowed = bytes
            bytes.contentToString()
        }
        assertEquals(SecurityResult.Success("[17, 34, 51, 68]"), borrowedResult)

        secret.close()
        secret.close()

        assertArrayEquals(byteArrayOf(0, 0, 0, 0), borrowed!!)
        assertEquals(0, secret.size)
        assertEquals(SecurityResult.Failure(SecurityError.CLOSED), secret.useBorrowed { it.size })
    }

    @Test
    fun secretBytesRejectsEmptyAndOversizedMaterialAndRedactsText() {
        assertEquals(
            SecurityResult.Failure(SecurityError.SIZE_LIMIT_EXCEEDED),
            SecretBytes.copyOf(byteArrayOf()),
        )
        assertEquals(
            SecurityResult.Failure(SecurityError.SIZE_LIMIT_EXCEEDED),
            SecretBytes.copyOf(ByteArray(EncryptedProfileStore.MAX_PLAINTEXT_BYTES + 1) { 0x5a }),
        )

        val marker = "private-material-marker".toByteArray(Charsets.UTF_8)
        val secret = (SecretBytes.copyOf(marker) as SecurityResult.Success).value
        assertFalse(secret.toString().contains("private"))
        assertFalse(secret.toString().contains("marker"))
        secret.close()
    }
}
