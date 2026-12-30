package org.kryptopass.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceNotesTest {
    @Test
    fun namesAreCleanedForDisplay() {
        assertEquals("work pc", DeviceNotes.clean("  work \n pc "))
        assertNull(DeviceNotes.clean(" \t​ "))
        // A right-to-left override could make the name read as something else.
        assertEquals("work pc", DeviceNotes.clean("work‮pc\u0007"))
        val long = DeviceNotes.clean("é".repeat(40))!!
        assertTrue(long.toByteArray(Charsets.UTF_8).size <= DeviceNotes.MAX_BYTES)
        assertEquals("é".repeat(32), long)
    }
}
