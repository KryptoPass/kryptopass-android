package org.kryptopass.vault

import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** The JSON Desktop's serde writes must decode here, and what is written here must look the same. */
class FormatsTest {
    private val folder = UUID.fromString("11111111-2222-4333-8444-555555555555")

    @Test
    fun aDocumentFromDesktopDecodesAndEncodesIdentically() {
        val json = """{"schemaVersion":1,"template":"login","templateVersion":1,""" +
            """"values":[{"id":"username","value":"ada"},{"id":"urls","value":["https://a.example","https://b.example"]}],""" +
            """"custom":[{"id":"$folder","section":"extra","key":"PIN","value":"1\"2\n3","multiline":false,"concealed":true}]}"""
        val document = ItemDocument.decode(json.toByteArray())
        assertEquals("ada", document.text("username"))
        assertEquals(2, document.list("urls").size)
        assertEquals("1\"2\n3", document.custom.single().value)
        assertEquals(json, String(document.encode()))
    }

    @Test
    fun fieldsThisVersionDoesNotKnowSurviveAnEdit() {
        val document = ItemDocument.decode(
            """{"schemaVersion":1,"template":"bank-account","templateVersion":1,"values":[{"id":"iban","value":"ES00"}]}""".toByteArray(),
        ).withText("notes", "hola")
        val back = ItemDocument.decode(document.encode())
        assertEquals("ES00", back.text("iban"))
        assertEquals("hola", back.text("notes"))
    }

    @Test
    fun clearingAFieldRemovesIt() {
        val document = ItemDocument.empty("login").withText("password", "x").withText("password", "")
        assertEquals(emptyMap<String, FieldValue>(), document.values)
        assertEquals(emptyMap<String, FieldValue>(), ItemDocument.empty("login").withList("urls", listOf("", "")).values)
    }

    @Test
    fun malformedDocumentsAreRefused() {
        for (json in listOf(
            "no json",
            "[]",
            """{"schemaVersion":2,"template":"login","templateVersion":1,"values":[]}""",
            """{"schemaVersion":1,"template":"login","templateVersion":1,"values":[],"extra":1}""",
            """{"schemaVersion":1,"template":"login","templateVersion":1,"values":[{"id":"a","value":1}]}""",
            """{"schemaVersion":1,"templateVersion":1,"values":[]}""",
        )) {
            assertThrows(json, VaultFormatException::class.java) { ItemDocument.decode(json.toByteArray()) }
        }
        assertThrows(VaultFormatException::class.java) { ItemDocument.decode(ByteArray(ItemDocument.MAX_BYTES + 1)) }
    }

    @Test
    fun anItemStateMatchesDesktopForEveryIcon() {
        val cases = mapOf(
            null to "null",
            ItemIcon.Theme("dialog-password") to """{"theme":"dialog-password"}""",
            ItemIcon.Image(folder) to """{"image":"$folder"}""",
            ItemIcon.Favicon("example.org") to """{"favicon":"example.org"}""",
        )
        for ((icon, json) in cases) {
            val state = ItemState("Título", folder, true, false, "login", icon)
            val expected = """{"schemaVersion":1,"title":"Título","folder":"$folder","favorite":true,""" +
                """"trashed":false,"template":"login","icon":$json}"""
            assertEquals(expected, String(state.encode()))
            assertEquals(state, ItemState.decode(expected.toByteArray()))
        }
    }

    @Test
    fun aFolderStateMatchesDesktop() {
        val json = """{"schemaVersion":1,"name":"Trabajo","parent":null,"icon":"folder","color":"transparent","defaultRecipients":["AB"]}"""
        val state = FolderState.decode(json.toByteArray())
        assertEquals(FolderState("Trabajo", null, "folder", "transparent", listOf("AB")), state)
        assertEquals(json, String(state.encode()))
    }

    @Test
    fun malformedStatesAreRefused() {
        for (json in listOf(
            """{"schemaVersion":1}""",
            """{"schemaVersion":9,"title":"a","folder":null,"favorite":false,"trashed":false,"template":"t","icon":null}""",
            """{"schemaVersion":1,"title":"a","folder":"no-uuid","favorite":false,"trashed":false,"template":"t","icon":null}""",
            """{"schemaVersion":1,"title":"a","folder":null,"favorite":false,"trashed":false,"template":"t","icon":{"other":"x"}}""",
        )) {
            assertThrows(json, VaultFormatException::class.java) { ItemState.decode(json.toByteArray()) }
        }
    }
}
