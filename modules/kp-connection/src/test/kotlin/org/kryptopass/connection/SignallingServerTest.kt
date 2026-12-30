package org.kryptopass.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignallingServerTest {
    @Test fun whatThePersonWritesBecomesAnEncryptedOrigin() {
        assertEquals(SignallingServer.DEFAULT, SignallingServer.origin("  "))
        for (written in listOf("example.org", "https://example.org", "wss://example.org/", " WSS://Example.org ")) {
            assertEquals(written, "wss://example.org", SignallingServer.origin(written))
        }
        assertEquals("wss://example.org:8443", SignallingServer.origin("example.org:8443"))
    }

    @Test fun nothingElseIsAServer() {
        for (written in listOf("http://example.org", "ws://example.org", "ftp://example.org", "wss://user@example.org", "example.org/path", "example.org?a=b", "wss://", "a b")) {
            assertNull(written, SignallingServer.origin(written, debug = true))
        }
    }

    @Test fun withoutTlsOnlyInThisPhoneAndInDebug() {
        assertNull(SignallingServer.origin("ws://127.0.0.1:8080"))
        assertEquals("ws://127.0.0.1:8080", SignallingServer.origin("ws://127.0.0.1:8080", debug = true))
    }
}
