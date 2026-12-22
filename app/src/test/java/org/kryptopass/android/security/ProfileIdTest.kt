package org.kryptopass.android.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileIdTest {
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
}
