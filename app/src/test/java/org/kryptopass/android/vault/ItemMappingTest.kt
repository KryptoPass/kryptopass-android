package org.kryptopass.android.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.kryptopass.vault.ItemDocument

/** The phone's fixed mapping between screens and the templates Desktop writes. */
class ItemMappingTest {
    private val totp = TotpInput.parse("otpauth://totp/Example:ada?secret=JBSWY3DPEHPK3PXP&issuer=Example")

    private fun roundTrip(kind: LocalEntryKind, content: EntryContent): EntryContent {
        val document = ItemMapping.document(kind, content, null)
        assertEquals(ItemMapping.templateOf(kind), document.template)
        // It has to survive the bytes other devices read.
        return ItemMapping.contentOf(ItemDocument.decode(document.encode()))
    }

    @Test
    fun aLoginKeepsEveryField() {
        val login = EntryContent.Login("ada", "s3cret", "nota", listOf("https://a.test", "https://b.test"), totp)
        assertEquals(login, roundTrip(LocalEntryKind.LOGIN, login))
    }

    @Test
    fun aPlainTotpSecretKeepsGeneratingTheSameCodes() {
        val plain = TotpInput.parse("JBSWY3DPEHPK3PXP")
        val back = (roundTrip(LocalEntryKind.LOGIN, EntryContent.Login("a", "p", "", emptyList(), plain)) as EntryContent.Login).totp!!
        assertEquals(plain!!.secret, back.secret)
        assertEquals(plain.digits, back.digits)
        assertEquals(plain.period, back.period)
        assertEquals(plain.algorithm, back.algorithm)
    }

    @Test
    fun aLoginWithoutTotpReadsBackWithoutOne() {
        val login = EntryContent.Login("ada", "s3cret", "", emptyList(), null)
        assertNull((roundTrip(LocalEntryKind.LOGIN, login) as EntryContent.Login).totp)
    }

    @Test
    fun aNoteFoldsItsNotesIntoTheBodyDesktopHas() {
        assertEquals(EntryContent.Note("hola", ""), roundTrip(LocalEntryKind.NOTE, EntryContent.Note("hola", "")))
        assertEquals(EntryContent.Note("hola\n\nx", ""), roundTrip(LocalEntryKind.NOTE, EntryContent.Note("hola", "x")))
    }

    @Test
    fun anEmailOnlyLoginShowsItAsUsernameWithoutMovingIt() {
        val desktop = ItemDocument.empty("login").withText("email", "ada@example.invalid").withText("password", "p")
        val shown = ItemMapping.contentOf(desktop) as EntryContent.Login
        assertEquals("ada@example.invalid", shown.username)

        val saved = ItemMapping.document(LocalEntryKind.LOGIN, shown, desktop)
        assertEquals("", saved.text("username"))
        assertEquals("ada@example.invalid", saved.text("email"))

        val renamed = ItemMapping.document(LocalEntryKind.LOGIN, shown.copy(username = "ada"), desktop)
        assertEquals("ada", renamed.text("username"))
    }

    @Test
    fun editingKeepsFieldsThisScreenDoesNotKnow() {
        val desktop = ItemDocument.empty("login").withText("username", "ada").withText("recovery-code", "abc")
        val shown = ItemMapping.contentOf(desktop) as EntryContent.Login
        val saved = ItemMapping.document(LocalEntryKind.LOGIN, shown.copy(password = "nueva"), desktop)
        assertEquals("abc", saved.text("recovery-code"))
        assertEquals("nueva", saved.text("password"))
    }

    @Test
    fun aMalformedTotpFieldDoesNotBreakTheItem() {
        val desktop = ItemDocument.empty("login").withText("username", "ada").withText("totp", "not base32!!")
        val shown = ItemMapping.contentOf(desktop) as EntryContent.Login
        assertNull(shown.totp)
        assertEquals("ada", shown.username)
    }

    @Test
    fun anUnknownTemplateStillShowsItsContent() {
        assertNotNull(ItemMapping.contentOf(ItemDocument.empty("something-new").withText("field", "value")))
    }
}
