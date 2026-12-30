package org.kryptopass.autofill

import android.text.InputType

/**
 * A view of the screen of another app, as it says that it is. What is written in it is only asked for in an address bar.
 *
 * @param id null if it cannot be filled in: it is not a text, it is not seen or it asks not to be.
 * @param entry the name of its id in the resources, and [entryPackage] of whom they are.
 * @param label the hint and the description.
 * @param tag and [attributes], in lowercase, of an element of a page.
 */
class FormNode<Id : Any>(
    val id: Id?, val children: List<FormNode<Id>> = emptyList(), val focused: Boolean = false,
    val hints: List<String> = emptyList(), val inputType: Int = 0, val className: String = "", val label: String = "",
    val entry: String = "", val entryPackage: String = "",
    val tag: String? = null, val attributes: Map<String, String> = emptyMap(),
    val domain: String? = null, val scheme: String? = null, val written: () -> String? = { null },
)

/** The fields to fill in, and [asker], whose they are. */
class LoginForm<Id : Any>(val asker: Asker, val users: List<Id>, val passwords: List<Id>, val codes: List<Id>) {
    val all: List<Id> get() = users + passwords + codes
    override fun toString() = "LoginForm(asker=$asker, users=${users.size}, passwords=${passwords.size}, codes=${codes.size})"

    sealed interface Found<out Id : Any> {
        class Form<Id : Any>(val form: LoginForm<Id>) : Found<Id>
        /** @param reason why there is nothing to offer, for the log. */
        data class None(val reason: String) : Found<Nothing>
    }

    companion object {
        fun <Id : Any> find(windows: List<FormNode<Id>>, caller: Caller): Found<Id> {
            val read = Reading<Id>(caller.packageName)
            windows.forEach { read.visit(it, null, false) }
            // In one screen there can be frames of different sites: only the one where the person is, is filled in.
            val start = read.fields.firstOrNull { it.focused } ?: read.fields.firstOrNull { it.role == Role.Password } ?: read.fields.firstOrNull { it.role != Role.Text }
                ?: return Found.None("no_fields")
            val asker = asker(start, read, caller) ?: return Found.None("not_trusted")
            val fields = read.fields.filter { it.web == start.web && it.origin == start.origin }
            fun ids(role: Role) = fields.filter { it.role == role }.map { it.id }
            val passwords = ids(Role.Password)
            // Somebody who chooses a password now has none to be filled in with.
            if (passwords.isEmpty() && fields.any { it.role == Role.NewPassword }) return Found.None("new_password")
            val users = ids(Role.User).ifEmpty {
                // Many label it badly: it is the text just before the password.
                fields.take(fields.indexOfFirst { it.role == Role.Password }.coerceAtLeast(0)).lastOrNull { it.role == Role.Text }?.let { listOf(it.id) }.orEmpty()
            }
            val form = LoginForm(asker, users, passwords, ids(Role.Code))
            return if (form.all.isEmpty()) Found.None("no_login") else Found.Form(form)
        }

        private fun asker(start: Field<*>, read: Reading<*>, caller: Caller): Asker? {
            val trusted = Browsers.trusts(caller)
            if (!start.web) return Asker.App(caller.packageName, if (trusted) emptySet() else caller.hosts)
            if (trusted) return (if (start.origin != null) Page.of(start.origin.host, start.origin.scheme) else read.bar.singleOrNull()?.let(Page::shown))?.let { Asker.Site(it) }
            // A page inside an app is believed only for the sites that are of that app.
            val page = start.origin?.let { Page.of(it.host, it.scheme) } ?: return null
            return if (caller.hosts.any { page.compare("https://$it") != null }) Asker.Site(page) else null
        }
    }
}

private enum class Role { User, Password, NewPassword, Code, Text }

private data class Origin(val host: String, val scheme: String?)

private class Field<Id : Any>(val id: Id, val role: Role, val focused: Boolean, val web: Boolean, val origin: Origin?)

private class Reading<Id : Any>(private val packageName: String) {
    val fields = ArrayList<Field<Id>>()
    /** What the address bars say. With two different, none is believed. */
    val bar = LinkedHashSet<String>()

    fun visit(node: FormNode<Id>, above: Origin?, inPage: Boolean) {
        if (!inPage && node.tag == null && node.entry in BARS && node.entryPackage == packageName) {
            // While it is being written it does not say where the person is.
            if (!node.focused) (node.written() ?: node.domain)?.trim()?.takeIf { it.isNotEmpty() }?.let(bar::add)
            return
        }
        val origin = node.domain?.takeIf { it.isNotBlank() }?.let { Origin(it, node.scheme) } ?: above
        val page = inPage || origin != null || node.tag != null || node.className in WEB_VIEWS
        if (node.id != null) roleOf(node)?.let { fields += Field(node.id, it, node.focused, page, origin) }
        node.children.forEach { visit(it, origin, page) }
    }
}

private fun roleOf(node: FormNode<*>): Role? {
    // «off» only says that the site does not like to be filled in.
    val hints = node.hints.map { it.lowercase() }.filter { it !in NO_HINTS }
    if (node.tag != null) return elementRole(node, hints)
    if (hints.isNotEmpty()) return hints.firstNotNullOfOrNull(::hinted)
    val kind = node.inputType and InputType.TYPE_MASK_CLASS
    val variation = node.inputType and InputType.TYPE_MASK_VARIATION
    val label = "${node.entry} ${node.label}".lowercase()
    return when {
        kind == InputType.TYPE_CLASS_TEXT && variation in PASSWORDS || kind == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD -> secret(label)
        kind == InputType.TYPE_CLASS_TEXT && variation in EMAILS -> Role.User
        isCode(label) -> Role.Code
        isUser(label) -> Role.User
        kind == InputType.TYPE_CLASS_TEXT || node.inputType == InputType.TYPE_NULL && node.className.endsWith("EditText") -> Role.Text
        else -> null
    }
}

private fun elementRole(node: FormNode<*>, hints: List<String>): Role? {
    val type = node.attributes["type"].orEmpty()
    if (node.tag != "input" || type !in WRITTEN) return null
    val said = hints + node.attributes["autocomplete"].orEmpty().lowercase().split(' ').filter { it !in NO_HINTS }
    said.firstNotNullOfOrNull(::hinted)?.let { return it }
    val label = listOfNotNull(node.attributes["name"], node.attributes["id"], node.label, node.entry).joinToString(" ").lowercase()
    return when {
        type == "password" -> secret(label)
        // It says what it is, and it is nothing of a login: a card, an address.
        said.isNotEmpty() -> null
        isCode(label) -> Role.Code
        type == "email" || isUser(label) -> Role.User
        type == "number" -> null
        else -> Role.Text
    }
}

/** What a view says of itself, or the `autocomplete` of a page. Null for the rest, also for a code that comes by message. */
private fun hinted(hint: String): Role? = when (hint) {
    "username", "email", "emailaddress" -> Role.User
    "password", "current-password" -> Role.Password
    "newpassword", "new-password" -> Role.NewPassword
    "2faappotpcode", "one-time-code" -> Role.Code
    else -> null
}

private fun secret(label: String) = if (isCode(label)) Role.Code else if (NEWS.containsMatchIn(label)) Role.NewPassword else Role.Password
private fun isUser(label: String) = "search" !in label && "buscar" !in label && USERS.any { it in label }
private fun isCode(label: String) = CODES.containsMatchIn(label)

private val NO_HINTS = setOf("", "off", "on", "no", "nope", "false", "disabled")
private val WRITTEN = setOf("", "text", "email", "tel", "password", "number")
private val PASSWORDS = setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
private val EMAILS = setOf(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)
private val USERS = listOf("user", "login", "email", "e-mail", "correo", "usuario", "account", "cuenta", "identifier")
private val CODES = Regex("(^|[^a-z])((t?otp|2fa|mfa)([ _-]?code)?|one[ _-]?time[ _-]?(code|password))([^a-z]|$)")
private val NEWS = Regex("(^|[^a-z])(new|nueva)[ _-]?(password|contraseña)")
private val WEB_VIEWS = setOf("android.webkit.WebView", "org.mozilla.geckoview.GeckoView")
/** How the browsers call their address bar. Only the whole name, of the browser itself and outside the page. */
private val BARS = setOf("url_bar", "location_bar_edit_text", "url_field", "omnibarTextInput", "mozac_browser_toolbar_url_view")
