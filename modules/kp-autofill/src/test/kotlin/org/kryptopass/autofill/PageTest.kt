package org.kryptopass.autofill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PageTest {
    private fun page(host: String, scheme: String? = "https", port: Int? = null) = checkNotNull(Page.of(host, scheme, port))

    @Test fun `the same site`() {
        val page = page("example.com")
        for (saved in listOf("example.com", "https://example.com", "http://example.com", "https://EXAMPLE.com./login?next=/a", "example.com:443"))
            assertEquals(saved, Closeness.Exact, page.compare(saved))
        for (saved in listOf("www.example.com", "https://accounts.example.com", "https://example.com:8443"))
            assertEquals(saved, Closeness.Related, page.compare(saved))
        // Without knowing how it was loaded, nothing is certain.
        assertEquals(Closeness.Related, page("example.com", null).compare("example.com"))
    }

    @Test fun `one that only looks like it`() {
        val page = page("example.com")
        for (saved in listOf(
            "examp1e.com", "example.com.evil.net", "evil-example.com", "notexample.com", "example.co", "example.org", "com", "",
            "https://example.com@evil.net", "https://evil.net/example.com", "https://evil.net?example.com", "https://evil.net#example.com",
            "https://evil.net\\@example.com", "https://example.com\\.evil.net", "https://exam ple.com", "https://ex%61mple.com",
            "ftp://example.com", "javascript://example.com", "androidapp://example.com",
            // Letters of another alphabet.
            "https://ex\u0430mple.com",
        )) assertNull(saved, page.compare(saved))
        assertNull(page("ex\u0430mple.com").compare("example.com"))
        // Not the same domain, and java.net.IDN says that it is.
        assertNull(Page.of("fa\u00df.de", "https"))
        assertNull(page("fass.de").compare("https://fa\u00df.de"))
    }

    @Test fun `two people under one suffix`() {
        for ((one, other) in listOf("ana.github.io" to "eva.github.io", "uno.co.uk" to "dos.co.uk", "a.foo.ck" to "b.bar.ck", "github.io" to "eva.github.io", "co.uk" to "uno.co.uk"))
            assertNull("$one $other", page(one).compare(other))
        assertEquals(Closeness.Related, page("a.uno.co.uk").compare("b.uno.co.uk"))
        assertEquals("www.ck", PublicSuffixes.registrable("a.www.ck"))
        assertEquals("a.foo.ck", PublicSuffixes.registrable("b.a.foo.ck"))
        assertNull(PublicSuffixes.registrable("printer.lan"))
    }

    @Test fun `names and numbers of a private network only match themselves`() {
        assertEquals(Closeness.Exact, page("192.168.1.1").compare("192.168.1.1"))
        assertNull(page("192.168.1.1").compare("192.168.1.2"))
        assertNull(page("1.168.1.1").compare("192.168.1.1"))
        assertEquals(Closeness.Exact, page("nas.lan").compare("nas.lan"))
        assertNull(page("nas.lan").compare("evil.lan"))
        // Other ways of writing an address, that a browser does read.
        for (host in listOf("0x7f.0.0.1", "127.1", "0177.0.0.1", "2130706433", "1.2.3.4.5", "1.2.3.256")) assertNull(host, Page.of(host, "https"))
    }

    @Test fun `over http only this phone`() {
        assertNull(Page.of("example.com", "http"))
        assertNull(Page.of("192.168.1.1", "http"))
        assertNull(Page.of("example.com", "file"))
        val local = page("localhost", "http")
        assertEquals(Closeness.Exact, local.compare("localhost"))
        assertNull(local.compare("https://localhost"))
    }

    @Test fun `what an address bar shows`() {
        assertEquals(Closeness.Related, Page.shown("example.com/login")!!.compare("example.com"))
        assertEquals(Closeness.Exact, Page.shown("https://example.com")!!.compare("example.com"))
        for (text in listOf("example", "how to log in example.com", "http://example.com", "", "about:blank", "file:///example.com")) assertNull(text, Page.shown(text))
    }

    @Test fun `it comes back the same from an Intent`() {
        val asker = Asker.Site(page("example.com", "https", 8443))
        val back = Asker.unpack(asker.pack()) as Asker.Site
        assertEquals("example.com:8443", back.page.address)
        assertEquals(Closeness.Exact, back.match(listOf("https://example.com:8443"))!!.closeness)
        assertNotNull(Asker.unpack(Asker.App("org.app", setOf("example.com")).pack())!!.match(listOf("example.com")))
        for (bad in listOf(emptyArray(), arrayOf("site"), arrayOf("site", "example.com"), arrayOf("site", "example.com false "), arrayOf("other", "a"))) assertNull(Asker.unpack(bad))
    }
}
