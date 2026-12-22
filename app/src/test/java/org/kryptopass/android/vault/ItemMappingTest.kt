package org.kryptopass.android.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.vault.ItemDocument

/** The phone's fixed mapping between screens and the templates Desktop writes. */
class ItemMappingTest {
    private val uri = "otpauth://totp/Example:ada?secret=JBSWY3DPEHPK3PXP&issuer=Example"

    private fun login(vararg fields: Pair<String, String>, urls: List<String> = emptyList(), notes: String = "") =
        EntryContent.Templated(
            "login",
            fields.associate { (id, value) -> id to listOf(value) } + if (urls.isEmpty()) emptyMap() else mapOf("urls" to urls),
            emptyList(),
            notes,
        )

    private fun roundTrip(kind: LocalEntryKind, content: EntryContent): EntryContent {
        val document = ItemMapping.document(kind, content, null)
        assertEquals(ItemMapping.templateOf(kind), document.template)
        // It has to survive the bytes other devices read.
        return ItemMapping.contentOf(ItemDocument.decode(document.encode()))
    }

    @Test
    fun aLoginKeepsEveryField() {
        val login = login("username" to "ada", "password" to "s3cret", "totp" to uri,
            urls = listOf("https://a.test", "https://b.test"), notes = "nota")
        val back = roundTrip(LocalEntryKind.LOGIN, login) as EntryContent.Templated
        assertEquals("ada", back.text("username"))
        assertEquals("s3cret", back.text("password"))
        assertEquals(uri, back.text("totp"))
        assertEquals(listOf("https://a.test", "https://b.test"), back.list("urls"))
        assertEquals("nota", back.notes)
    }

    @Test
    fun aPlainTotpSecretKeepsGeneratingTheSameCodes() {
        val plain = TotpInput.parse("JBSWY3DPEHPK3PXP")!!
        val stored = TemplateRules.prepare(ItemMapping.document(LocalEntryKind.LOGIN,
            login("username" to "a", "password" to "p", "totp" to "JBSWY3DPEHPK3PXP"), null)).text("totp")
        assertTrue(stored, stored.startsWith("otpauth://totp/"))
        val back = TotpInput.parse(stored)!!
        assertEquals(plain.secret, back.secret)
        assertEquals(plain.digits, back.digits)
        assertEquals(plain.period, back.period)
        assertEquals(plain.algorithm, back.algorithm)
    }

    @Test
    fun aLoginWithoutTotpReadsBackWithoutOne() {
        val back = roundTrip(LocalEntryKind.LOGIN, login("username" to "ada", "password" to "s3cret"))
        assertEquals("", (back as EntryContent.Templated).text("totp"))
    }

    @Test
    fun aNoteIsItsBody() {
        assertEquals(EntryContent.Note("hola"), roundTrip(LocalEntryKind.NOTE, EntryContent.Note("hola")))
    }

    @Test
    fun anEmailOnlyLoginKeepsItsEmailWhenEdited() {
        val desktop = ItemDocument.empty("login").withText("email", "ada@example.invalid").withText("password", "p")
        val shown = ItemMapping.contentOf(desktop) as EntryContent.Templated
        val saved = ItemMapping.document(LocalEntryKind.LOGIN, shown.with("password", listOf("nueva")), desktop)
        assertEquals("", saved.text("username"))
        assertEquals("ada@example.invalid", saved.text("email"))
        assertEquals("nueva", saved.text("password"))
    }

    @Test
    fun editingKeepsFieldsThisScreenDoesNotKnow() {
        val desktop = ItemDocument.empty("login").withText("username", "ada").withText("recovery-code", "abc")
        val edited = login("username" to "ada", "password" to "nueva")
        val saved = ItemMapping.document(LocalEntryKind.LOGIN, edited, desktop)
        assertEquals("abc", saved.text("recovery-code"))
        assertEquals("nueva", saved.text("password"))
    }

    @Test
    fun aMalformedTotpFieldDoesNotBreakTheItem() {
        val desktop = ItemDocument.empty("login").withText("username", "ada").withText("totp", "not base32!!")
        val shown = ItemMapping.contentOf(desktop) as EntryContent.Templated
        assertEquals("not base32!!", shown.text("totp"))
        assertEquals("ada", shown.text("username"))
    }

    @Test
    fun anUnknownTemplateStillShowsItsContent() {
        assertNotNull(ItemMapping.contentOf(ItemDocument.empty("something-new").withText("field", "value")))
    }
}
