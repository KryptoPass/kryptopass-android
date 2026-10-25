package org.kryptopass.android.vault

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared Desktop/Android vectors: decode, re-encode and compare the JSON trees. */
class EntryContentVectorsTest {
    private fun fixture(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "fixtures/content-vectors-v1.json")
            if (candidate.isFile) return candidate
            dir = dir.parentFile
        }
        error("fixtures/content-vectors-v1.json not found")
    }

    private fun vectors(): List<Triple<String, JsonObject, JsonValue>> {
        val root = JsonTree.parse(fixture().readText(Charsets.UTF_8)) as JsonObject
        return (root.fields.getValue("vectors") as JsonArray).items.map {
            val v = it as JsonObject
            Triple((v.fields.getValue("name") as JsonString).value, v, v.fields.getValue("envelope"))
        }
    }

    @Test fun everyVectorRoundTripsToTheSameTree() {
        val all = vectors()
        assertEquals(10, all.size)
        for ((name, _, envelope) in all) {
            val content = EntryContentCodec.decode(envelope)
            assertNotNull("decode $name", content)
            assertEquals("round trip $name", envelope, EntryContentCodec.encode(content!!))
            // The serialized text parses back to the same tree too.
            assertEquals(name, envelope, JsonTree.parse(JsonTree.write(EntryContentCodec.encode(content))))
        }
    }

    @Test fun kindsMatchTheVectorKinds() {
        for ((name, vector, envelope) in vectors()) {
            val kind = (vector.fields.getValue("kind") as JsonString).value
            assertEquals(name, kind, EntryContentCodec.decode(envelope)!!.kindName)
        }
    }

    @Test fun unknownFieldInAKnownKindIsRejected() {
        for ((name, _, envelope) in vectors()) {
            val root = envelope as JsonObject
            val fields = root.fields.getValue("fields") as JsonObject
            val extra = JsonObject(LinkedHashMap(fields.fields).also { it["unexpected"] = JsonString("x") })
            val changed = JsonObject(LinkedHashMap(root.fields).also { it["fields"] = extra })
            assertNull("extra field $name", EntryContentCodec.decode(changed))
            val missing = JsonObject(LinkedHashMap(fields.fields).also { it.remove("notes") })
            if (fields.fields.containsKey("notes")) {
                assertNull("missing field $name", EntryContentCodec.decode(JsonObject(LinkedHashMap(root.fields).also { it["fields"] = missing })))
            }
        }
    }

    @Test fun unknownKindOrVersionIsReadOnly() {
        val note = vectors().first { it.first == "note" }.third as JsonObject
        val otherKind = JsonObject(LinkedHashMap(note.fields).also { it["kind"] = JsonString("hologram") })
        assertNull(EntryContentCodec.decode(otherKind))
        val otherVersion = JsonObject(LinkedHashMap(note.fields).also { it["schemaVersion"] = JsonNumber("2") })
        assertNull(EntryContentCodec.decode(otherVersion))
    }

    @Test fun textIsKeptExactAndLoginExtrasArePreserved() {
        val login = EntryContentCodec.decode(vectors().first { it.first == "login-complete" }.third) as EntryContent.Login
        assertEquals("  spaces and ünïcödé 🔑  ", login.password)
        assertEquals("line one\nline two", login.notes)
        assertEquals("sha256", login.totp!!.algorithm)
        assertEquals(8L, login.totp!!.digits)
        assertTrue(login.history.fields.containsKey("events"))
    }
}
