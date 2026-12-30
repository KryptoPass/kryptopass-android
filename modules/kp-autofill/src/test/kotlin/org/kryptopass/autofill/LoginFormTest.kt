package org.kryptopass.autofill

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CHROME = "com.android.chrome"
private const val CHROME_CERTIFICATE = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83"
private const val TEXT = InputType.TYPE_CLASS_TEXT
private const val PASSWORD = TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

class LoginFormTest {
    private val chrome = Caller(CHROME, setOf(CHROME_CERTIFICATE), emptySet())
    private val app = Caller("org.app", setOf("aa"), setOf("example.com"))

    private fun view(id: String, type: Int = TEXT, entry: String = "", label: String = "", hints: List<String> = emptyList(), focused: Boolean = false) =
        FormNode(id, inputType = type, entry = entry, label = label, hints = hints, focused = focused, className = "android.widget.EditText")
    private fun input(id: String, vararg attributes: Pair<String, String>, focused: Boolean = false) = FormNode(id, tag = "input", attributes = attributes.toMap(), focused = focused)
    private fun box(vararg children: FormNode<String>, domain: String? = null, scheme: String? = "https", className: String = "") =
        FormNode(null, children.toList(), domain = domain, scheme = scheme.takeIf { domain != null }, className = className)
    private fun bar(text: String, entry: String = "url_bar", of: String = CHROME, focused: Boolean = false) = FormNode<String>(null, entry = entry, entryPackage = of, written = { text }, focused = focused)

    private fun form(caller: Caller, vararg windows: FormNode<String>) = (LoginForm.find(windows.toList(), caller) as? LoginForm.Found.Form)?.form
    private fun why(caller: Caller, vararg windows: FormNode<String>) = (LoginForm.find(windows.toList(), caller) as LoginForm.Found.None).reason
    private fun LoginForm<String>.takes(address: String) = asker.match(listOf(address)) != null

    @Test fun `user, password and code of a page`() {
        val form = form(chrome, box(input("u", "type" to "email"), input("p", "type" to "password"), input("c", "autocomplete" to "one-time-code"), domain = "example.com"))!!
        assertEquals(listOf(listOf("u"), listOf("p"), listOf("c")), listOf(form.users, form.passwords, form.codes))
        assertTrue(form.takes("example.com"))
        assertTrue(!form.takes("example.org"))
    }

    @Test fun `the text before the password is the user`() {
        val form = form(app, box(view("a"), view("b"), view("p", PASSWORD), view("z")))!!
        assertEquals(listOf("b"), form.users)
    }

    @Test fun `what is not a login`() {
        assertEquals("no_fields", why(app, box(view("card", hints = listOf("creditCardNumber")), view("sms", hints = listOf("smsOTPCode")))))
        assertEquals("no_login", why(app, box(view("q", entry = "search_account", focused = true))))
        assertEquals("no_fields", why(chrome, box(input("card", "type" to "tel", "autocomplete" to "cc-number", "name" to "account"), domain = "example.com")))
        assertEquals("new_password", why(chrome, box(input("u", "type" to "email"), input("p", "type" to "password", "autocomplete" to "new-password"), domain = "example.com")))
        // To change it, only the old one is filled in.
        assertEquals(listOf("old"), form(chrome, box(input("old", "type" to "password"), input("new", "type" to "password", "name" to "new_password"), domain = "example.com"))!!.passwords)
        // «off» does not say what it holds.
        assertEquals(listOf("p"), form(app, box(view("p", PASSWORD, hints = listOf("off"))))!!.passwords)
    }

    @Test fun `a page is only believed from the real browser`() {
        val page = box(input("p", "type" to "password"), domain = "example.com")
        assertNotNull(form(chrome, page))
        for (caller in listOf(Caller(CHROME, setOf("bb"), emptySet()), Caller(CHROME, emptySet(), emptySet()), Caller(CHROME, setOf(CHROME_CERTIFICATE, "bb"), emptySet()), Caller("org.unknown.browser", setOf(CHROME_CERTIFICATE), emptySet())))
            assertEquals("not_trusted", why(caller, page))
        // Neither with its address bar, nor a page that says nothing.
        assertEquals("not_trusted", why(Caller("org.unknown.browser", setOf("a"), emptySet()), bar("example.com", of = "org.unknown.browser"), box(input("p", "type" to "password"))))
        assertEquals("not_trusted", why(chrome, box(input("p", "type" to "password"))))
        assertEquals("not_trusted", why(chrome, box(input("p", "type" to "password"), domain = "example.com", scheme = "http")))
    }

    @Test fun `a page inside an app only for the sites of the app`() {
        fun inside(domain: String?) = box(box(view("p", PASSWORD), className = "android.webkit.WebView", domain = domain))
        assertTrue(form(app, inside("login.example.com"))!!.takes("example.com"))
        assertEquals("not_trusted", why(app, inside("bank.com")))
        assertEquals("not_trusted", why(app, inside(null)))
        assertEquals("not_trusted", why(Caller("org.other", setOf("aa"), emptySet()), inside("example.com")))
    }

    @Test fun `frames of different sites are not mixed`() {
        val bank = box(input("bank", "type" to "password"), domain = "bank.com")
        val evil = box(input("evil", "type" to "password", focused = true), bank, domain = "evil.com")
        val form = form(chrome, evil)!!
        assertEquals(listOf("evil"), form.all)
        assertTrue(!form.takes("bank.com"))
    }

    @Test fun `the address bar of the browser, and not one that a page draws`() {
        fun page(vararg more: FormNode<String>) = box(view("p", PASSWORD), *more, className = "android.webkit.WebView")
        assertTrue(form(chrome, bar("example.com"), page())!!.takes("example.com"))
        val drawn = form(chrome, bar("evil.com"), page(bar("bank.com")))!!
        assertTrue(drawn.takes("evil.com") && !drawn.takes("bank.com"))
        assertEquals("not_trusted", why(chrome, page(bar("bank.com"))))
        assertEquals("not_trusted", why(chrome, bar("bank.com", entry = "my_url_bar"), page()))
        assertEquals("not_trusted", why(chrome, bar("bank.com", of = "org.other"), page()))
        assertEquals("not_trusted", why(chrome, bar("bank.com", focused = true), page()))
        assertEquals("not_trusted", why(chrome, bar("bank.com"), bar("evil.com"), page()))
    }

    @Test fun `an app only gets what is of it`() {
        val asker = form(app, box(view("p", PASSWORD)))!!.asker
        assertEquals(Closeness.Related, asker.match(listOf("https://a.net", "androidapp://org.app"))!!.closeness)
        assertEquals(Closeness.Related, asker.match(listOf("https://accounts.example.com"))!!.closeness)
        for (saved in listOf("androidapp://org.app.evil", "androidapp://org.ap", "androidapp://Org.app", "org.app", "https://org.app", "https://app.org", "example.com.evil.net"))
            assertNull(saved, asker.match(listOf(saved)))
        // Without a site verified by Android, its name says nothing.
        assertNull(Asker.App("com.example", emptySet()).match(listOf("example.com")))
        // A browser is not the owner of the pages that it opens.
        assertNull(form(Caller(CHROME, setOf(CHROME_CERTIFICATE), setOf("google.com")), box(view("p", PASSWORD)))!!.asker.match(listOf("google.com")))
    }

    @Test fun `nothing of whom it is in what goes to the log`() {
        val form = form(chrome, box(input("p", "type" to "password"), domain = "example.com"))!!
        assertTrue("example" !in form.toString() && "example" !in (form.asker as Asker.Site).page.toString() && "example" !in form.asker.match(listOf("example.com")).toString())
    }
}
