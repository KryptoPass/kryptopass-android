package org.kryptopass.android.autofill

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.kryptopass.autofill.Asker
import org.kryptopass.autofill.Page
import org.kryptopass.vault.Unreadable
import org.kryptopass.vault.VaultContent
import org.kryptopass.vault.VaultEntry

class LoginsTest {
    private fun entry(title: String, vararg origins: String, template: String? = "login", trashed: Boolean = false, favorite: Boolean = false, unreadable: Unreadable? = null) =
        VaultEntry(UUID.randomUUID(), title, template, null, null, favorite, trashed, 0, emptyList(), null, null, false, unreadable, null, origins.toList())

    @Test fun `only the accounts of the site, the surest first`() {
        val content = VaultContent(listOf(
            entry("Otra", "https://examp1e.com"), entry("Sub", "https://accounts.example.com", favorite = true), entry("B", "https://example.com"), entry("A", "https://a.net", "example.com"),
            entry("Papelera", "https://example.com", trashed = true), entry("Nota", "https://example.com", template = "note"), entry("", "https://example.com", unreadable = Unreadable.Foreign),
        ), emptyList(), emptyList())
        val fitting = content.logins().fitting(Asker.Site(Page.of("example.com", "https")!!))
        assertEquals(listOf("A", "B", "Sub"), fitting.map { it.entry.title })
        // Of another host, its address is said.
        assertEquals(listOf(null, null, "accounts.example.com"), fitting.map { it.address })
    }

    @Test fun `where an account is for`() {
        assertEquals("org.app", entry("a", "androidapp://org.app").place)
        assertEquals("example.com:8443", entry("a", "https://example.com:8443").place)
        assertNull(entry("a").place)
    }
}
