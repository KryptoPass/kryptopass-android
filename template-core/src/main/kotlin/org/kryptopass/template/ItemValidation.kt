package org.kryptopass.template

import java.net.URI

/**
 * Normalization and validation of an item's values against its template: a port of Desktop's
 * `kp-core` (`normalize.rs`, `validate.rs`, `format.rs`, `checks.rs`) with the same order, rules
 * and issue codes, so both apps store the same canonical values and refuse the same items.
 */

/** What an issue is about; Desktop's `IssueTarget`. */
sealed interface IssueTarget {
    data object Item : IssueTarget
    data class Field(val id: String) : IssueTarget
    /** An entry of the values by position, when its id is unknown or repeated. */
    data class Value(val index: Int) : IssueTarget
    /** A field the person added, by position. */
    data class Custom(val index: Int) : IssueTarget
    data class Section(val id: String) : IssueTarget
}

/**
 * One problem as a code, never a sentence: the UI words it. Ids and limits only, so it is safe to
 * log. The codes are Desktop's `IssueCode`.
 */
data class Issue(val code: String, val target: IssueTarget, val limit: Int? = null) {
    val field: String? get() = (target as? IssueTarget.Field)?.id

    companion object {
        const val TEMPLATE_MISMATCH = "template-mismatch"
        const val UNKNOWN_FIELD = "unknown-field"
        const val DUPLICATE_FIELD = "duplicate-field"
        const val WRONG_SHAPE = "wrong-shape"
        const val REQUIRED = "required"
        const val TOO_LONG = "too-long"
        const val TOO_MANY = "too-many"
        const val INVALID_CHARACTERS = "invalid-characters"
        const val INVALID_URL = "invalid-url"
        const val INVALID_EMAIL = "invalid-email"
        const val INVALID_PHONE = "invalid-phone"
        const val INVALID_NUMBER = "invalid-number"
        const val INVALID_DATE = "invalid-date"
        const val INVALID_TOTP = "invalid-totp"
        const val INVALID_CARD_NUMBER = "invalid-card-number"
        const val INVALID_DIGITS = "invalid-digits"
        const val INVALID_CHOICE = "invalid-choice"
        const val INVALID_BOOLEAN = "invalid-boolean"
        const val INVALID_SSH_KEY = "invalid-ssh-key"
        const val INVALID_WIFI_PASSWORD = "invalid-wifi-password"
        const val INVALID_CUSTOM_ID = "invalid-custom-id"
        const val DUPLICATE_CUSTOM_ID = "duplicate-custom-id"
        const val INVALID_CUSTOM_KEY = "invalid-custom-key"
        const val UNKNOWN_SECTION = "unknown-section"
    }
}

/** One stored value: one text, or a list for a field that holds several. */
data class FieldEntry(val id: String, val texts: List<String>, val many: Boolean)

/** A field the person added. [id] is a UUID string; the nil UUID is invalid. */
data class CustomEntry(
    val id: String,
    val section: String,
    val key: String,
    val value: String,
    val multiline: Boolean,
)

/** An item's content as validation sees it, independent of how the app stores it. */
data class ItemValues(
    val template: String,
    val templateVersion: Int,
    val values: List<FieldEntry>,
    val custom: List<CustomEntry>,
)

/** A rule for the values of one field type; [value] is never empty. Returns a code or null. */
fun interface FormatCheck {
    fun check(field: Field, value: String): String?
}

/**
 * The rules in force, one per field type; types without one accept any text. The app replaces a
 * rule with [with], as Desktop's `FormatRules::with` does, for parsers it owns (TOTP, SSH).
 */
class FormatRules private constructor(private val rules: Map<String, FormatCheck>) {
    fun with(type: String, check: FormatCheck): FormatRules = FormatRules(rules + (type to check))
    fun check(field: Field, value: String): String? = rules[field.type]?.check(field, value)

    companion object {
        /** The rules Desktop ships, ported; TOTP and SSH are structural until the app replaces them. */
        fun standard(): FormatRules = FormatRules(
            mapOf(
                "url" to FormatCheck { _, v -> if (validUrl(v)) null else Issue.INVALID_URL },
                "email" to FormatCheck { _, v -> if (validEmail(v)) null else Issue.INVALID_EMAIL },
                "phone" to FormatCheck { _, v -> if (validPhone(v)) null else Issue.INVALID_PHONE },
                "number" to FormatCheck { _, v -> if (validNumber(v)) null else Issue.INVALID_NUMBER },
                "date" to FormatCheck { f, v -> if (validDate(f, v)) null else Issue.INVALID_DATE },
                "totp" to FormatCheck { _, v ->
                    if (v.length >= 10 && v.substring(0, 10).equals("otpauth://", ignoreCase = true)) null
                    else Issue.INVALID_TOTP
                },
                "card-number" to FormatCheck { _, v ->
                    if (allDigits(v) && v.length in 12..19) null else Issue.INVALID_CARD_NUMBER
                },
                "digits" to FormatCheck { f, v ->
                    val fits = v.length in (f.digitsMin ?: 1)..(f.digitsMax ?: 64)
                    if (allDigits(v) && fits) null else Issue.INVALID_DIGITS
                },
                "choice" to FormatCheck { f, v -> if (v in f.choices) null else Issue.INVALID_CHOICE },
                "boolean" to FormatCheck { _, v -> if (v == "true" || v == "false") null else Issue.INVALID_BOOLEAN },
                "ssh-private-key" to FormatCheck { _, v ->
                    if (v.trimStart().startsWith("-----BEGIN OPENSSH PRIVATE KEY-----")) null else Issue.INVALID_SSH_KEY
                },
                "ssh-public-key" to FormatCheck { _, v ->
                    if (Regex("^(ssh|ecdsa|sk)-[A-Za-z0-9@.-]+ [A-Za-z0-9+/=]+( .*)?$").matches(v)) null
                    else Issue.INVALID_SSH_KEY
                },
                "ssh-fingerprint" to FormatCheck { _, v ->
                    if (Regex("^SHA256:[A-Za-z0-9+/]{43}=?$").matches(v)) null else Issue.INVALID_SSH_KEY
                },
            ),
        )

        /** Schemes that run code or reach local data when opened, never a site. */
        private val BLOCKED_URL_SCHEMES = setOf("javascript", "vbscript", "data", "file", "blob")

        private fun validUrl(value: String): Boolean = try {
            val uri = URI(value)
            val scheme = uri.scheme?.lowercase()
            uri.isAbsolute && scheme != null && scheme !in BLOCKED_URL_SCHEMES
        } catch (_: Exception) {
            false
        }

        private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private fun validEmail(value: String): Boolean = value.length <= 254 && EMAIL.matches(value)

        /** Digits with the separators people type; a `+` only at the start; 3 to 20 digits. */
        private fun validPhone(value: String): Boolean {
            val allowed = value.withIndex().all { (index, c) ->
                c.isAsciiDigit() || c in " -()." || (c == '+' && index == 0)
            }
            return allowed && value.count { it.isAsciiDigit() } in 3..20
        }

        /** Plain decimal: optional `-`, digits, optional `.` and digits. */
        private fun validNumber(value: String): Boolean {
            val unsigned = value.removePrefix("-")
            val whole = unsigned.substringBefore('.')
            val fraction = if ('.' in unsigned) unsigned.substringAfter('.') else "0"
            fun digits(part: String) = part.isNotEmpty() && part.all { it.isAsciiDigit() }
            return value.length <= 64 && digits(whole) && digits(fraction)
        }

        /** `YYYY-MM-DD`, or `YYYY-MM` for month precision, naming a real calendar date. */
        private fun validDate(field: Field, value: String): Boolean {
            val parts = value.split('-')
            val month = field.precision == "month"
            if (parts.size != (if (month) 2 else 3)) return false
            fun fixed(part: String, length: Int) = part.length == length && part.all { it.isAsciiDigit() }
            if (!fixed(parts[0], 4) || !fixed(parts[1], 2) || (!month && !fixed(parts[2], 2))) return false
            val y = parts[0].toInt()
            val m = parts[1].toInt()
            val d = if (month) 1 else parts[2].toInt()
            if (m !in 1..12 || d < 1) return false
            val leap = (y % 4 == 0 && y % 100 != 0) || y % 400 == 0
            val days = intArrayOf(31, if (leap) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[m - 1]
            return d <= days
        }

        private fun allDigits(value: String) = value.all { it.isAsciiDigit() }
        private fun Char.isAsciiDigit() = this in '0'..'9'
    }
}

/**
 * Brings values to their stored form, as Desktop's `normalize`: structured single-line types lose
 * surrounding whitespace, a card number its separators, a TOTP secret becomes its URI (through
 * [totpToUri], the app's parser), and empty values and list entries are dropped. Free text and
 * secrets are never altered: whitespace in a password is part of it.
 */
object Normalizer {
    private val TRIMMED = setOf(
        "url", "email", "phone", "number", "date", "digits", "choice", "boolean", "ssh-public-key", "ssh-fingerprint",
    )

    fun normalize(template: Template, values: ItemValues, totpToUri: (String) -> String? = { null }): ItemValues {
        fun text(field: Field, raw: String): String = when {
            field.type in TRIMMED -> raw.trim()
            field.type == "card-number" -> raw.filterNot { it == ' ' || it == '-' }
            field.type == "totp" -> raw.trim().let { trimmed -> totpToUri(trimmed) ?: trimmed }
            else -> raw
        }
        val kept = values.values.mapNotNull { entry ->
            val field = template.field(entry.id) ?: return@mapNotNull entry
            val texts = entry.texts.map { text(field, it) }.filter { it.isNotEmpty() }
            if (texts.isEmpty()) null else entry.copy(texts = texts)
        }
        return values.copy(values = kept)
    }
}

/** Desktop's `validate_with`: every problem is collected. */
object ItemValidation {
    private const val MAX_CUSTOM_KEY_BYTES = 512
    private const val MAX_CUSTOM_VALUE_BYTES = 256 * 1024
    private val NIL_UUID = "00000000-0000-0000-0000-000000000000"

    fun validate(template: Template, item: ItemValues, rules: FormatRules = FormatRules.standard()): List<Issue> {
        // Content of another template or version means nothing against this one.
        if (item.template != template.id || item.templateVersion != template.version) {
            return listOf(Issue(Issue.TEMPLATE_MISMATCH, IssueTarget.Item))
        }
        val issues = ArrayList<Issue>()
        val seen = HashSet<String>()
        item.values.forEachIndexed { index, entry ->
            val field = template.field(entry.id)
            when {
                field == null -> issues += Issue(Issue.UNKNOWN_FIELD, IssueTarget.Value(index))
                !seen.add(entry.id) -> issues += Issue(Issue.DUPLICATE_FIELD, IssueTarget.Value(index))
                else -> checkValue(field, entry, rules, issues)
            }
        }
        for (field in template.fields.filter { it.required }) {
            val filled = item.values.firstOrNull { it.id == field.id }?.texts?.any { it.isNotEmpty() } == true
            if (!filled) issues += Issue(Issue.REQUIRED, IssueTarget.Field(field.id))
        }
        checkCustom(item.custom, template, issues)
        runChecks(template, item, issues)
        return issues
    }

    private fun checkValue(field: Field, entry: FieldEntry, rules: FormatRules, issues: MutableList<Issue>) {
        val target = IssueTarget.Field(field.id)
        val max = field.multipleMax
        when {
            max == null && !entry.many -> Unit
            max != null && entry.many -> if (entry.texts.size > max) issues += Issue(Issue.TOO_MANY, target, max)
            else -> {
                issues += Issue(Issue.WRONG_SHAPE, target)
                return
            }
        }
        val limit = field.maxBytes
        for (text in entry.texts) {
            val code = when {
                limit != null && bytes(text) > limit -> Issue.TOO_LONG
                hasControlCharacters(text, field.multiline) -> Issue.INVALID_CHARACTERS
                text.isEmpty() -> null
                else -> rules.check(field, text)
            }
            if (code != null) issues += Issue(code, target, if (code == Issue.TOO_LONG) limit else null)
        }
    }

    private fun checkCustom(custom: List<CustomEntry>, template: Template, issues: MutableList<Issue>) {
        val ids = HashSet<String>()
        custom.forEachIndexed { index, entry ->
            val target = IssueTarget.Custom(index)
            if (entry.id == NIL_UUID) issues += Issue(Issue.INVALID_CUSTOM_ID, target)
            else if (!ids.add(entry.id)) issues += Issue(Issue.DUPLICATE_CUSTOM_ID, target)
            if (template.section(entry.section) == null) issues += Issue(Issue.UNKNOWN_SECTION, target)
            if (entry.key.isEmpty() || bytes(entry.key) > MAX_CUSTOM_KEY_BYTES || hasControlCharacters(entry.key, false)) {
                issues += Issue(Issue.INVALID_CUSTOM_KEY, target, MAX_CUSTOM_KEY_BYTES)
            }
            if (bytes(entry.value) > MAX_CUSTOM_VALUE_BYTES) {
                issues += Issue(Issue.TOO_LONG, target, MAX_CUSTOM_VALUE_BYTES)
            } else if (hasControlCharacters(entry.value, entry.multiline)) {
                issues += Issue(Issue.INVALID_CHARACTERS, target)
            }
        }
        for (section in template.sections) {
            val count = custom.count { it.section == section.id }
            val allowed = section.customFields ?: 0
            if (count > allowed) issues += Issue(Issue.TOO_MANY, IssueTarget.Section(section.id), allowed)
        }
    }

    /** The template's cross-field rules; Desktop's `run_checks`. */
    private fun runChecks(template: Template, item: ItemValues, issues: MutableList<Issue>) {
        fun text(id: String) = item.values.firstOrNull { it.id == id }?.texts?.firstOrNull().orEmpty()
        for (check in template.checks) {
            when (check.ref) {
                "wifi-password" -> {
                    val (security, password) = check.fields.takeIf { it.size == 2 } ?: continue
                    // An unknown mode is reported by the `choice` rule.
                    val fits = when (text(security)) {
                        "none" -> text(password).isEmpty()
                        "wep" -> text(password).let { p ->
                            (bytes(p) in setOf(5, 13) && p.all { it.code < 128 }) || (bytes(p) in setOf(10, 26) && isHex(p))
                        }
                        "wpa", "wpa3" -> text(password).let { p -> bytes(p) in 8..63 || (bytes(p) == 64 && isHex(p)) }
                        else -> continue
                    }
                    if (!fits) issues += Issue(Issue.INVALID_WIFI_PASSWORD, IssueTarget.Field(password))
                }
            }
        }
    }

    /** Desktop's `has_control_characters`: multi-line text keeps line breaks and tabs. */
    fun hasControlCharacters(text: String, multiline: Boolean): Boolean = text.any { c ->
        Character.isISOControl(c) && !(multiline && (c == '\n' || c == '\r' || c == '\t'))
    }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size
    private fun isHex(value: String) = value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}
