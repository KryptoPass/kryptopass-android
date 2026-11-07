package org.kryptopass.android.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Draft to content mapping and validation. */
class EntryDraftTest {
    private fun login(title: String = "t", username: String = "ada", password: String = "pw",
        urls: List<String> = emptyList(), totp: String = "", notes: String = "") =
        EntryDraft(LocalEntryKind.LOGIN, title, username, password, urls, notes = notes, totpInput = totp)

    @Test fun aPlainSecretMakesADefaultTotp() {
        val content = EntryDraftRules.check(login(totp = " jbswy3dpehpk3pxp ")).content as EntryContent.Login
        val totp = content.totp!!
        assertEquals("JBSWY3DPEHPK3PXP", totp.secret)
        assertEquals(6L, totp.digits)
        assertEquals(30L, totp.period)
        assertEquals("sha1", totp.algorithm)
    }

    @Test fun aNoteKeepsItsBody() {
        val check = EntryDraftRules.check(EntryDraft(LocalEntryKind.NOTE, "n", body = "# hi", notes = "x"))
        assertTrue(check.valid)
    }

    @Test fun otpauthUriIsParsedLikeDesktop() {
        val config = TotpInput.parse("otpauth://totp/Example:ada%40example.invalid?secret=JBSWY3DPEHPK3PXP&issuer=Example&digits=8&period=60&algorithm=SHA256")!!
        assertEquals("sha256", config.algorithm)
        assertEquals(8L, config.digits)
        assertEquals("Example", config.issuer)
        assertEquals("ada@example.invalid", config.account)
        assertEquals("Example:ada%40example.invalid", config.originalLabel)
        assertEquals(config, TotpInput.parse(TotpInput.format(config)))
    }

    @Test fun badTotpIsRejected() {
        listOf("not base32!!", "otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP", "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=7",
            "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&period=0", "otpauth://totp/x", "JBS").forEach {
            assertTrue(it, EntryDraftRules.check(login(totp = it)).errors.containsKey("totp"))
        }
    }

    @Test fun titleAndSizeRules() {
        assertTrue(EntryDraftRules.check(login(title = "  ")).errors.containsKey("title"))
        assertTrue(EntryDraftRules.check(login(title = "a".repeat(513))).errors.containsKey("title"))
        assertTrue(EntryDraftRules.check(login(title = "a".repeat(512))).valid)
        assertTrue(EntryDraftRules.check(login(username = "a".repeat(16 * 1024 + 1))).errors.containsKey("username"))
        assertTrue(EntryDraftRules.check(login(urls = listOf("h".repeat(8 * 1024 + 1)))).errors.containsKey("urls"))
        assertTrue(EntryDraftRules.check(login(urls = List(101) { "https://e.test/$it" })).errors.containsKey("urls"))
        assertTrue(EntryDraftRules.check(EntryDraft(LocalEntryKind.NOTE, "n", body = "a".repeat(256 * 1024 + 1))).errors.containsKey("body"))
    }

    @Test fun blankUrlRowsAreDroppedAndOrderIsKept() {
        val content = EntryDraftRules.check(login(urls = listOf(" https://b.test ", "", "https://a.test"))).content as EntryContent.Login
        assertEquals(listOf("https://b.test", "https://a.test"), content.urls)
    }

    @Test fun editingKeepsAnUnchangedTotpAndCanRemoveIt() {
        val base = EntryDraftRules.check(login(password = "secret", totp = "JBSWY3DPEHPK3PXP")).content as EntryContent.Login
        val draft = EntryDraft(
            LocalEntryKind.LOGIN, "t", "new-user", base.password, base.urls, notes = base.notes,
            totpInput = TotpInput.format(base.totp!!), base = base,
        )
        val saved = EntryDraftRules.check(draft).content as EntryContent.Login
        assertEquals("new-user", saved.username)
        assertEquals(base.totp, saved.totp)
        assertNull((EntryDraftRules.check(draft.copy(totpInput = "")).content as EntryContent.Login).totp)
        assertFalse(draft.differsFrom(draft))
        assertNotNull(saved.notes)
    }
}
