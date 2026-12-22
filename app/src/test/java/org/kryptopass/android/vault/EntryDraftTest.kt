package org.kryptopass.android.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Draft to content mapping and validation. */
class EntryDraftTest {
    private fun login(title: String = "t", username: String = "ada", password: String = "pw",
        urls: List<String> = emptyList(), totp: String = "", notes: String = "") =
        EntryDraft(LocalEntryKind.LOGIN, title, notes = notes, details = EntryContent.Templated("login",
            mapOf("username" to listOf(username), "password" to listOf(password), "urls" to urls, "totp" to listOf(totp)),
            emptyList(), ""))

    private fun saved(draft: EntryDraft) =
        TemplateRules.prepare(ItemMapping.document(draft.kind, EntryDraftRules.check(draft).content!!, null))

    @Test fun aPlainSecretMakesADefaultTotp() {
        val totp = TotpInput.parse(saved(login(totp = " jbswy3dpehpk3pxp ")).text("totp"))!!
        assertEquals("JBSWY3DPEHPK3PXP", totp.secret)
        assertEquals(6L, totp.digits)
        assertEquals(30L, totp.period)
        assertEquals("sha1", totp.algorithm)
    }

    @Test fun aNoteKeepsItsBody() {
        val check = EntryDraftRules.check(EntryDraft(LocalEntryKind.NOTE, "n", body = "# hi"))
        assertEquals(EntryContent.Note("# hi"), check.content)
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
            assertTrue(it, EntryDraftRules.check(login(totp = it)).errors.containsKey("field:totp"))
        }
    }

    @Test fun titleAndSizeRules() {
        assertTrue(EntryDraftRules.check(login(title = "  ")).errors.containsKey("title"))
        assertTrue(EntryDraftRules.check(login(title = "a".repeat(513))).errors.containsKey("title"))
        assertTrue(EntryDraftRules.check(login(title = "a".repeat(512))).valid)
        assertTrue(EntryDraftRules.check(login(username = "a".repeat(16 * 1024 + 1))).errors.containsKey("field:username"))
        assertTrue(EntryDraftRules.check(login(urls = listOf("h".repeat(8 * 1024 + 1)))).errors.containsKey("field:urls"))
        assertTrue(EntryDraftRules.check(login(urls = List(101) { "https://e.test/$it" })).errors.containsKey("field:urls"))
        assertTrue(EntryDraftRules.check(EntryDraft(LocalEntryKind.NOTE, "n", body = "a".repeat(256 * 1024 + 1))).errors.containsKey("body"))
    }

    @Test fun blankUrlRowsAreDroppedAndOrderIsKept() {
        val document = saved(login(urls = listOf(" https://b.test ", "", "https://a.test")))
        assertEquals(listOf("https://b.test", "https://a.test"), document.values["urls"]!!.texts)
    }

    @Test fun editingKeepsAnUnchangedTotpAndCanRemoveIt() {
        val uri = TotpInput.format(TotpInput.parse("JBSWY3DPEHPK3PXP")!!)
        val draft = login(username = "ada", totp = uri, notes = "nota")
        val details = draft.details as EntryContent.Templated
        val renamed = draft.copy(details = details.with("username", listOf("new-user")))
        assertEquals("new-user", saved(renamed).text("username"))
        assertEquals(uri, saved(renamed).text("totp"))
        assertEquals("nota", saved(renamed).text("notes"))
        assertEquals("", saved(draft.copy(details = details.with("totp", listOf("")))).text("totp"))
        assertFalse(draft.differsFrom(draft))
        assertTrue(renamed.differsFrom(draft))
    }
}
