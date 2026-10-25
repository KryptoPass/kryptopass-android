package org.kryptopass.android.vault

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Draft to content mapping and validation, checked against the shared Desktop vectors. */
class EntryDraftTest {
    private fun envelope(name: String): JsonObject {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val file = File(dir, "fixtures/content-vectors-v1.json")
            if (file.isFile) {
                val root = JsonTree.parse(file.readText(Charsets.UTF_8)) as JsonObject
                val vector = (root.fields.getValue("vectors") as JsonArray).items
                    .map { it as JsonObject }.first { (it.fields.getValue("name") as JsonString).value == name }
                return vector.fields.getValue("envelope") as JsonObject
            }
            dir = dir.parentFile
        }
        error("fixtures not found")
    }

    private fun shape(value: JsonValue): Any = when (value) {
        is JsonObject -> value.fields.mapValues { shape(it.value) }
        is JsonArray -> "array"
        else -> value::class.simpleName.orEmpty()
    }

    private fun login(title: String = "t", username: String = "ada", password: String = "pw",
        urls: List<String> = emptyList(), totp: String = "", notes: String = "") =
        EntryDraft(LocalEntryKind.LOGIN, title, username, password, urls, notes = notes, totpInput = totp)

    @Test fun createdLoginHasTheVectorShape() {
        val check = EntryDraftRules.check(login())
        assertTrue(check.valid)
        assertEquals(shape(envelope("login-minimal")), shape(EntryContentCodec.encode(check.content!!)))
    }

    @Test fun createdNoteHasTheVectorShape() {
        val check = EntryDraftRules.check(EntryDraft(LocalEntryKind.NOTE, "n", body = "# hi", notes = "x"))
        assertTrue(check.valid)
        assertEquals(shape(envelope("note")), shape(EntryContentCodec.encode(check.content!!)))
    }

    @Test fun plainSecretMakesADefaultTotpWithTheVectorShape() {
        val check = EntryDraftRules.check(login(totp = " jbswy3dpehpk3pxp "))
        assertTrue(check.valid)
        val encoded = EntryContentCodec.encode(check.content!!)
        val totp = ((encoded.fields.getValue("fields") as JsonObject).fields.getValue("totp")) as JsonObject
        val expected = ((envelope("login-complete").fields.getValue("fields") as JsonObject).fields.getValue("totp")) as JsonObject
        assertEquals(expected.fields.keys, totp.fields.keys)
        assertEquals(JsonString("JBSWY3DPEHPK3PXP"), totp.fields["secret"])
        assertEquals(JsonNumber("6"), totp.fields["digits"])
        assertEquals(JsonNumber("30"), totp.fields["period"])
        assertEquals(JsonString("sha1"), totp.fields["algorithm"])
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

    @Test fun editingKeepsHistoryAndUnchangedTotp() {
        val base = EntryContentCodec.decode(envelope("login-complete")) as EntryContent.Login
        val draft = EntryDraft(
            LocalEntryKind.LOGIN, "t", "new-user", base.password, base.urls, notes = base.notes,
            totpInput = TotpInput.format(base.totp!!), base = base,
        )
        val saved = EntryDraftRules.check(draft).content as EntryContent.Login
        assertEquals("new-user", saved.username)
        assertEquals(base.totp, saved.totp)
        assertEquals(base.history, saved.history)
        val removed = EntryDraftRules.check(draft.copy(totpInput = "")).content as EntryContent.Login
        assertNull(removed.totp)
        assertEquals(base.history, removed.history)
        assertFalse(draft.differsFrom(draft))
        assertNotNull(saved.notes)
    }
}
