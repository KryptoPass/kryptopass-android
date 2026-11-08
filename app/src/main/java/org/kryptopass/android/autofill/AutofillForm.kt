package org.kryptopass.android.autofill

import android.app.assist.AssistStructure
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import java.util.Locale

/**
 * The login fields of a screen another app shows, found from the [AssistStructure] the system
 * hands the autofill service. Holds only view ids and the declared origin: never field values.
 */
class AutofillForm(
    val usernameIds: List<AutofillId>,
    val passwordIds: List<AutofillId>,
    /** Package of the app that shows the form (the browser, for web pages). */
    val packageName: String,
    /** Web domain the form declares; set by browsers, but any app can claim one. */
    val webDomain: String?,
) {
    val allIds: List<AutofillId> get() = usernameIds + passwordIds

    override fun toString() =
        "AutofillForm(package=$packageName domain=$webDomain usernames=${usernameIds.size} passwords=${passwordIds.size})"

    companion object {
        /** Returns null when the screen has no username or password field to fill. */
        fun parse(structure: AssistStructure): AutofillForm? {
            val fields = ArrayList<Field>()
            var domain: String? = null
            var urlBar: String? = null
            for (index in 0 until structure.windowNodeCount) {
                visit(structure.getWindowNodeAt(index).rootViewNode, fields, onDomain = { found ->
                    if (domain == null) domain = found
                }, onUrlBar = { found -> if (urlBar == null) urlBar = found })
            }
            // Samsung Internet and some compat-mode browsers leave webDomain empty: read the address bar,
            // but only for a browser package, so a plain app cannot claim a site with a label.
            val browser = structure.activityComponent.packageName
            if (domain == null && browser in BROWSER_PACKAGES) domain = urlBar?.let(AutofillMatching::hostOf)
            val passwords = fields.filter { it.role == Role.PASSWORD }.map { it.id }
            val usernames = fields.filter { it.role == Role.USERNAME }.map { it.id }.toMutableList()
            // Many login forms label the username field poorly: take the text field just before the password.
            if (usernames.isEmpty() && passwords.isNotEmpty()) {
                val firstPassword = fields.indexOfFirst { it.role == Role.PASSWORD }
                fields.subList(0, firstPassword).lastOrNull { it.role == Role.TEXT }?.let { usernames += it.id }
            }
            if (usernames.isEmpty() && passwords.isEmpty()) return null
            return AutofillForm(
                usernameIds = usernames,
                passwordIds = passwords,
                packageName = structure.activityComponent.packageName,
                webDomain = domain?.lowercase(Locale.ROOT)?.trimEnd('.')?.takeIf { it.isNotBlank() },
            )
        }

        /** Shape of the tree without any value: ids, classes, hints and input types, to debug other apps. */
        fun describe(structure: AssistStructure): String = buildString {
            append("package=").append(structure.activityComponent.packageName).append('\n')
            fun walk(node: AssistStructure.ViewNode, depth: Int) {
                val interesting = node.autofillId != null && (node.autofillType == View.AUTOFILL_TYPE_TEXT || node.webDomain != null ||
                    URL_BAR_IDS.any { it in node.idEntry.orEmpty().lowercase(Locale.ROOT) })
                if (interesting) {
                    append("  ".repeat(depth)).append(node.className).append(" id=").append(node.idEntry)
                        .append(" hints=").append(node.autofillHints?.joinToString("|"))
                        .append(" inputType=").append(node.inputType).append(" domain=").append(node.webDomain)
                        .append(" html=").append(node.htmlInfo?.tag).append(':').append(node.htmlInfo?.attributes?.firstOrNull { it.first == "type" }?.second)
                        .append(" auto=").append(node.importantForAutofill).append('\n')
                }
                for (child in 0 until node.childCount) walk(node.getChildAt(child), depth + 1)
            }
            for (index in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(index).rootViewNode, 0)
        }

        private enum class Role { USERNAME, PASSWORD, TEXT }
        private class Field(val id: AutofillId, val role: Role)

        private fun visit(
            node: AssistStructure.ViewNode, out: MutableList<Field>,
            onDomain: (String) -> Unit, onUrlBar: (String) -> Unit,
        ) {
            node.webDomain?.let(onDomain)
            val entry = node.idEntry.orEmpty().lowercase(Locale.ROOT)
            if (URL_BAR_IDS.any { it in entry }) {
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(onUrlBar)
            }
            val id = node.autofillId
            if (id != null && node.autofillType == View.AUTOFILL_TYPE_TEXT &&
                node.visibility == View.VISIBLE && node.importantForAutofill != View.IMPORTANT_FOR_AUTOFILL_NO &&
                node.importantForAutofill != View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            ) {
                classify(node)?.let { out += Field(id, it) }
            }
            if (node.importantForAutofill == View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS) return
            for (child in 0 until node.childCount) visit(node.getChildAt(child), out, onDomain, onUrlBar)
        }

        private fun classify(node: AssistStructure.ViewNode): Role? {
            // `autocomplete="off"` reaches us as a hint ("off"): it says the site dislikes autofill, not what the field holds.
            val hints = node.autofillHints.orEmpty().map { it.lowercase(Locale.ROOT) }.filter { it !in NON_HINTS }
            if (hints.any { "password" in it }) return Role.PASSWORD
            if (hints.any { it == View.AUTOFILL_HINT_USERNAME.lowercase(Locale.ROOT) || it == "email" || "emailaddress" in it }) return Role.USERNAME
            // Explicit hints for other data (OTP, address, card…) are respected: not a login field.
            if (hints.isNotEmpty()) return null

            val html = node.htmlInfo
            if (html != null) {
                if (!html.tag.equals("input", ignoreCase = true)) return null
                val attributes = html.attributes.orEmpty().associate { it.first.lowercase(Locale.ROOT) to it.second.orEmpty().lowercase(Locale.ROOT) }
                val type = attributes["type"].orEmpty()
                val autocomplete = attributes["autocomplete"].orEmpty()
                if (type == "password" || "password" in autocomplete) return Role.PASSWORD
                if (type == "hidden" || type == "submit" || type == "button" || type == "checkbox" || type == "radio") return null
                if (type == "email" || "username" in autocomplete || "email" in autocomplete) return Role.USERNAME
                val label = listOf(attributes["name"], attributes["id"], node.hint, node.idEntry).joinToString(" ")
                if (looksLikeUsername(label)) return Role.USERNAME
                return if (type.isEmpty() || type == "text" || type == "tel") Role.TEXT else null
            }

            val inputType = node.inputType
            val inputClass = inputType and InputType.TYPE_MASK_CLASS
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            if (inputClass == InputType.TYPE_CLASS_TEXT && variation in TEXT_PASSWORD_VARIATIONS) return Role.PASSWORD
            if (inputClass == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return Role.PASSWORD
            if (inputClass == InputType.TYPE_CLASS_TEXT && variation in TEXT_EMAIL_VARIATIONS) return Role.USERNAME
            val label = listOf(node.idEntry, node.hint, node.contentDescription?.toString()).joinToString(" ")
            if (looksLikeUsername(label)) return Role.USERNAME
            return if (inputClass == InputType.TYPE_CLASS_TEXT || inputType == InputType.TYPE_NULL && node.className?.endsWith("EditText") == true) Role.TEXT else null
        }

        private fun looksLikeUsername(label: String): Boolean {
            val text = label.lowercase(Locale.ROOT)
            return USERNAME_WORDS.any { it in text }
        }

        private val TEXT_PASSWORD_VARIATIONS = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
        )
        private val TEXT_EMAIL_VARIATIONS = setOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
        )
        private val NON_HINTS = setOf("off", "on", "no", "nope", "false", "disabled")
        private val URL_BAR_IDS = listOf("url_bar", "location_bar_edit_text", "url_edit", "mozac_browser_toolbar_url_view", "urlbar", "url_field")
        val BROWSER_PACKAGES = setOf(
            "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta", "com.android.chrome", "com.chrome.beta",
            "com.brave.browser", "com.microsoft.emmx", "com.opera.browser", "com.vivaldi.browser",
            "com.duckduckgo.mobile.android", "org.mozilla.firefox", "org.mozilla.fenix", "org.chromium.chrome",
        )
        private val USERNAME_WORDS = listOf("user", "login", "email", "e-mail", "correo", "usuario", "account", "cuenta", "identifier")
    }
}
