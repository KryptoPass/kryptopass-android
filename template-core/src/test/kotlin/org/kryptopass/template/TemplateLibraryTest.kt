package org.kryptopass.template

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bundled XML is Desktop's; these check it reads the way Desktop's parser reads it. */
class TemplateLibraryTest {
    private val library = TemplateLibrary.builtin()

    @Test
    fun readsEveryBuiltinTemplate() {
        assertEquals(19, library.templates.size)
        assertTrue(library.languages.containsAll(setOf("es", "en", "fr", "pt-BR")))
        assertEquals(setOf("password", "pin"), library.generators.keys)
    }

    @Test
    fun loginRequiresItsPasswordAsDesktopDoes() {
        val login = library.template("login")!!
        assertTrue(login.field("password")!!.required)
        assertEquals("Inicio de sesión", library.name(login, "es"))
        assertEquals(listOf(Issue(Issue.REQUIRED, "password")), TemplateCheck.issues(login, mapOf("username" to listOf("ana"))))
        assertEquals(emptyList<Issue>(), TemplateCheck.issues(login, mapOf("password" to listOf("x"))))
    }

    @Test
    fun labelsFallBackAcrossLanguages() {
        val login = library.template("login")!!
        val urls = login.field("urls")!!
        assertEquals(100, urls.multipleMax)
        assertTrue(library.label(urls, "es").isNotBlank())
        // pt-BR has its own catalog; a language without one falls back to English, as on Desktop.
        assertEquals("Sites", library.label(urls, "pt-BR"))
        assertEquals("Websites", library.label(urls, "de"))
    }
}
