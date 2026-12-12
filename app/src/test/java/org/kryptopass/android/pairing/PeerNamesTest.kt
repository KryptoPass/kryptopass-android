package org.kryptopass.android.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerNamesTest {
    @Test
    fun namesAreCleanedForDisplay() {
        assertEquals("work pc", PeerNames.clean("  work \n pc "))
        assertNull(PeerNames.clean(" \t​ "))
        // A right-to-left override could make the name read as something else.
        assertEquals("work pc", PeerNames.clean("work‮pc\u0007"))
        val long = PeerNames.clean("é".repeat(40))!!
        assertTrue(long.toByteArray(Charsets.UTF_8).size <= PeerNames.MAX_BYTES)
        assertEquals("é".repeat(32), long)
    }

    @Test
    fun aNameIsKeptPerDeviceAndClearedWhenEmpty() {
        PeerNames.record("abcd", "Laptop")
        assertEquals("Laptop", PeerNames.get("ABCD"))
        PeerNames.record("ABCD", "")
        assertNull(PeerNames.get("abcd"))
    }
}
