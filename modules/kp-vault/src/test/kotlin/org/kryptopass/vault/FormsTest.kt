package org.kryptopass.vault

import java.util.Base64
import java.util.UUID
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kryptopass.core.CustomField
import org.kryptopass.core.ItemDocument
import org.kryptopass.core.ItemState
import org.kryptopass.core.OpenedItem
import org.kryptopass.template.Issue

/** From the form to the document that the other devices read. */
class FormsTest {
    private val uri = "otpauth://totp/Example:ada?secret=JBSWY3DPEHPK3PXP&issuer=Example"

    private fun login(vararg values: Pair<String, String>, title: String = "t") = formOf(null, "login", "", null, null).with("password" to "p", *values, title = title)
    private fun stored(form: EntryForm, base: ItemDocument? = null) = filled(form, base?.let(::opened)).second
    private fun opened(document: ItemDocument) =
        OpenedItem(UUID.randomUUID(), emptyList(), okio.ByteString.EMPTY, ItemState("t", null, false, false, document.template, null), document, emptyList(), 0)
    private fun edit(document: ItemDocument, vararg values: Pair<String, String>) = stored(formOf(UUID.randomUUID(), document.template, "t", null, document).with(*values), document)
    private fun problem(form: EntryForm, field: String) = Templates.problems(stored(form)).fields[field]?.code

    @Test fun aLoginKeepsEveryFieldInTheBytesOthersRead() {
        val back = ItemDocument.decode(stored(login("username" to "ada", "totp" to uri, "urls" to "https://a.test", "urls" to " https://b.test ", "urls" to "", "notes" to "nota")).encode())
        assertEquals("ada", back.text("username"))
        assertEquals(TotpInput.parse(uri), TotpInput.parse(back.text("totp")))
        assertEquals(listOf("https://a.test", "https://b.test"), back.list("urls"))
        assertEquals("nota", back.text("notes"))
    }

    @Test fun aPlainSecretMakesTheUsualTotp() {
        val totp = TotpInput.parse(stored(login("totp" to " jbswy3dpehpk3pxp ")).text("totp"))!!
        assertEquals(listOf("JBSWY3DPEHPK3PXP", 6L, 30L, "sha1"), listOf(totp.secret, totp.digits, totp.period, totp.algorithm))
    }

    @Test fun otpauthUriIsReadLikeDesktop() {
        val config = TotpInput.parse("otpauth://totp/Example:ada%40example.invalid?secret=JBSWY3DPEHPK3PXP&issuer=Example&digits=8&period=60&algorithm=SHA256")!!
        assertEquals("sha256", config.algorithm)
        assertEquals(8L, config.digits)
        assertEquals("ada@example.invalid", config.account)
        assertEquals("Example:ada%40example.invalid", config.originalLabel)
        assertEquals(config, TotpInput.parse(TotpInput.format(config)))
    }

    /** RFC 6238, appendix B. */
    @Test fun theCodesAreThoseOfTheStandard() {
        val config = TotpInput.parse("otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ&digits=8")!!
        assertEquals("94287082", TotpGenerator.generate(config, 59)!!.current)
        assertEquals("07081804", TotpGenerator.generate(config, 1111111109)!!.current)
        assertEquals("14050471", TotpGenerator.generate(config, 1111111109)!!.next)
    }

    @Test fun badTotpIsRefused() {
        listOf("not base32!!", "otpauth://hotp/x?secret=JBSWY3DPEHPK3PXP", "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&digits=7",
            "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP&period=0", "otpauth://totp/x", "JBS").forEach {
            assertEquals(it, Issue.INVALID_TOTP, problem(login("totp" to it), "totp"))
        }
    }

    @Test fun titleAndSizeRules() {
        assertEquals(Issue.REQUIRED, titleProblem("  ")!!.code)
        assertEquals(Issue.TOO_LONG, titleProblem("a".repeat(513))!!.code)
        assertNull(titleProblem("a".repeat(512)))
        assertEquals(Issue.TOO_LONG, problem(login("username" to "a".repeat(16 * 1024 + 1)), "username"))
        assertEquals(Issue.TOO_MANY, problem(login(*Array(101) { "urls" to "https://e.test/$it" }), "urls"))
    }

    @Test fun anEmailOnlyLoginKeepsItsEmailWhenEdited() {
        val saved = edit(ItemDocument.empty("login").withText("email", "ada@example.invalid").withText("password", "p"), "password" to "nueva")
        assertEquals(listOf("", "ada@example.invalid", "nueva"), listOf("username", "email", "password").map(saved::text))
    }

    @Test fun editingKeepsWhatTheFormDoesNotKnow() {
        val saved = edit(ItemDocument.empty("login").withText("username", "ada").withText("recovery-code", "abc"), "password" to "nueva")
        assertEquals("abc", saved.text("recovery-code"))
        assertEquals("nueva", saved.text("password"))
    }

    @Test fun anAddedFieldKeepsItsPlaceAndItsName() {
        val field = CustomField(UUID.randomUUID(), "extra", "Pregunta", "uno", false, true)
        val document = ItemDocument("login", 1, emptyMap(), listOf(field)).withText("password", "p")
        assertEquals(ValueKind.Hidden, formOf(null, "login", "", null, document).fields.last().kind)
        assertEquals(field.copy(value = "dos"), edit(document, "custom:${field.id}" to "dos").custom.single())
        assertTrue(edit(document, "custom:${field.id}" to "").custom.isEmpty())
    }

    @Test fun anUnknownTemplateStillShowsItsContentAndHidesIt() {
        val value = ItemDocument.empty("something-new").withText("field", "value").eachValue().single()
        assertEquals(ValueKind.Hidden, value.first.kind)
        assertEquals("value", value.second)
        assertEquals("value", edit(ItemDocument.empty("something-new").withText("field", "value")).text("field"))
    }

    @Test fun everyTemplateHasAForm() = Templates.all.forEach { template ->
        assertTrue(template.id, formOf(null, template.id, "", null, null).fields.any { !it.waits })
    }

    @Test fun aPrivateKeySaysItsPublicPart() {
        // Both as ssh-keygen writes them. The private part is not one: only what goes around it is read.
        val public = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIM8Ssq23g4qN7gjY8V8B8UMzueYkD2o+U5uAEbgsUs18"
        val fingerprint = "SHA256:XDBgeXJoLNEzc7Q27bHvZs5pbCkPzSjMs0M6HVmdN6M"
        val blob = Base64.getDecoder().decode(public.substringAfter(' '))
        val file = Buffer().writeUtf8("openssh-key-v1\u0000")
        listOf("aes256-ctr".toByteArray(), "bcrypt".toByteArray(), ByteArray(24)).forEach { file.writeInt(it.size).write(it) }
        file.writeInt(1).writeInt(blob.size).write(blob).writeInt(160).write(ByteArray(160))
        val pair = "-----BEGIN OPENSSH PRIVATE KEY-----\n" + Base64.getMimeEncoder(70, "\n".toByteArray()).encodeToString(file.readByteArray()) + "\n-----END OPENSSH PRIVATE KEY-----\n"
        val saved = stored(formOf(null, "ssh-key", "", null, null).with("private-key" to pair, title = "t"))
        assertEquals(public, saved.text("public-key"))
        assertEquals(fingerprint, saved.text("fingerprint"))
        assertTrue(Templates.problems(saved).none)
        val broken = stored(formOf(null, "ssh-key", "", null, null).with("private-key" to pair.take(80), title = "t"))
        assertEquals(Issue.INVALID_SSH_KEY, Templates.problems(broken).fields["private-key"]!!.code)
    }

    @Test fun whoUndidAChangeOfTwoOthersAlsoSaidSomething() {
        val verdict = judge(listOf("base", "new", "third"), listOf("base"), listOf(listOf("new"), listOf("new"), emptyList()))
        assertEquals(3, (verdict as Verdict.Clash).options.size)
        assertTrue(judge(listOf("base", "new"), listOf("base")) is Verdict.Joined)
        assertTrue("without a base nobody knows", judge(listOf("base", "new"), null) is Verdict.Clash)
        assertTrue("bases that do not agree", judge(listOf("a", "b"), listOf("a", "b")) is Verdict.Clash)
    }
}
