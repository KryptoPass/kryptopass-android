package org.kryptopass.template

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled XML is Desktop's; these check it reads and validates the way Desktop does. */
class TemplateLibraryTest {
    private val library = TemplateLibrary.builtin()

    private fun item(template: Template, vararg values: Pair<String, String>) = ItemValues(
        template.id, template.version, values.map { (id, text) -> FieldEntry(id, listOf(text), false) }, emptyList(),
    )

    @Test
    fun readsEveryBuiltinTemplate() {
        assertEquals(19, library.templates.size)
        assertTrue(library.languages.containsAll(setOf("es", "en", "fr", "pt-BR")))
        assertEquals(setOf("password", "pin"), library.generators.keys)
        assertEquals(listOf(CrossCheck("wifi-password", listOf("security", "password"))), library.template("wifi")!!.checks)
    }

    @Test
    fun loginRequiresItsPasswordAsDesktopDoes() {
        val login = library.template("login")!!
        assertEquals("Inicio de sesión", library.name(login, "es"))
        assertEquals(
            listOf(Issue(Issue.REQUIRED, IssueTarget.Field("password"))),
            ItemValidation.validate(login, item(login, "username" to "ana")),
        )
        assertEquals(emptyList<Issue>(), ItemValidation.validate(login, item(login, "password" to "x")))
    }

    @Test
    fun formatsFollowDesktopRules() {
        val card = library.template("card")!!
        val normalized = Normalizer.normalize(card, item(card, "number" to "4111 1111-1111 1111", "expiry" to " 2030-02 "))
        assertEquals(emptyList<Issue>(), ItemValidation.validate(card, normalized))
        assertEquals(
            listOf(Issue(Issue.INVALID_DATE, IssueTarget.Field("expiry"))),
            ItemValidation.validate(card, item(card, "number" to "4111111111111111", "expiry" to "2030-13")),
        )
        val wifi = library.template("wifi")!!
        assertEquals(
            listOf(Issue(Issue.INVALID_WIFI_PASSWORD, IssueTarget.Field("password"))),
            ItemValidation.validate(wifi, item(wifi, "ssid" to "casa", "security" to "wpa", "password" to "corta")),
        )
    }

    @Test
    fun labelsFallBackAcrossLanguages() {
        val urls = library.template("login")!!.field("urls")!!
        assertEquals(100, urls.multipleMax)
        // pt-BR has its own catalog; a language without one falls back to English, as on Desktop.
        assertEquals("Sites", library.label(urls, "pt-BR"))
        assertEquals("Websites", library.label(urls, "de"))
    }
}
