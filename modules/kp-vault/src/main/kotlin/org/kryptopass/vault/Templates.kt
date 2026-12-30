package org.kryptopass.vault

import org.kryptopass.core.FieldValue
import org.kryptopass.core.ItemDocument
import org.kryptopass.template.CustomEntry
import org.kryptopass.template.Field
import org.kryptopass.template.FieldEntry
import org.kryptopass.template.FormatCheck
import org.kryptopass.template.FormatRules
import org.kryptopass.template.Issue
import org.kryptopass.template.IssueTarget
import org.kryptopass.template.ItemValidation
import org.kryptopass.template.ItemValues
import org.kryptopass.template.Normalizer
import org.kryptopass.template.Template
import org.kryptopass.template.TemplateLibrary

/** Something that a value breaks. @param code one of [Issue]. @param limit how much is allowed, where it is about that. */
data class Problem(val code: String, val limit: Int? = null)

/** @param fields by the name of the field. @param item what is about no field. */
internal class Problems(val fields: Map<String, Problem>, val item: List<Problem>) {
    val none get() = fields.isEmpty() && item.isEmpty()
}

/** Desktop's templates, and what the phone adds to them to show an item in a list and in a form. */
internal object Templates {
    /** The one of the app: see [VaultRepository.speak]. The catalogs fall back as in Desktop when something is missing. */
    @Volatile var language = "en"

    private val library by lazy(TemplateLibrary::builtin)

    /** What the list copies and shows, where the summary of the template is not the best. The first one with a value. */
    private val main = mapOf(
        "login" to listOf("username", "email"), "card" to listOf("number"), "totp" to listOf("account", "issuer"),
        "ssh-key" to listOf("public-key"), "passport" to emptyList(), "drivers-license" to emptyList(),
    )

    /** What a form always shows, apart from what is required. A template that is not here shows everything but the notes. */
    private val usual = mapOf(
        "login" to setOf("username", "urls"), "card" to setOf("holder", "expiry", "cvv"), "wifi" to setOf("password"),
        "passport" to setOf("document-number", "birth-date", "expiry-date"), "totp" to setOf("account"),
        "server" to setOf("port", "username", "password"), "ssh-key" to setOf("passphrase"), "custom" to setOf("notes"), "license" to emptySet(),
        "identity" to setOf("first-name", "last-name", "email", "phone"),
    )

    /** With the rules of TOTP and SSH backed by our own parsers, as Desktop does with its own. */
    private val rules by lazy {
        FormatRules.standard()
            .with("totp", FormatCheck { _, value -> if (value.startsWith("otpauth://", ignoreCase = true) && totp(value) != null) null else Issue.INVALID_TOTP })
            .with("ssh-private-key", FormatCheck { _, value -> if (SshKey.read(value) != null) null else Issue.INVALID_SSH_KEY })
    }

    val all: Collection<Template> get() = library.templates.values
    fun of(id: String): Template? = library.template(id)
    fun name(template: Template) = library.name(template, language)
    fun label(field: Field) = library.label(field, language)
    fun options(field: Field) = field.choices.map { it to library.optionLabel(it, language) }

    /** An option by its name, and the rest as it is. */
    fun shown(template: String, field: String, value: String): String =
        if (of(template)?.field(field)?.type == "choice") library.optionLabel(value, language) else value

    fun kindOf(field: Field): ValueKind = when (field.type) {
        "secret" -> if (field.generator != null || field.id == "password") ValueKind.Password else ValueKind.Hidden
        "totp" -> ValueKind.Code
        // The template hides it. In the interface of the phone it is what a card is told by, and it is seen.
        "card-number" -> ValueKind.Card
        else -> when {
            field.concealed -> ValueKind.Hidden
            field.id == "notes" -> ValueKind.Notes
            field.multiline -> ValueKind.Multiline
            else -> when (field.type) {
                "email" -> ValueKind.Email
                "phone" -> ValueKind.Phone
                "number", "digits" -> ValueKind.Number
                "date" -> ValueKind.Date
                "url" -> ValueKind.Site
                "choice" -> ValueKind.Choice
                "boolean" -> ValueKind.Switch
                else -> when (field.id) {
                    "ssid", "host", "hosts", "incoming-server", "outgoing-server" -> ValueKind.Network
                    "username", "user", "account", "holder", "full-name", "first-name", "middle-name", "last-name", "licensed-to" -> ValueKind.Person
                    else -> ValueKind.Text
                }
            }
        }
    }

    /** The fields that tell an item of [template] from another alike, the best first. */
    fun identifying(template: Template): List<String> = main[template.id].orEmpty().ifEmpty { listOfNotNull(template.summary) }

    /** Of those, whether a tap copies it. */
    fun copiesMain(template: Template, field: String): Boolean = main[template.id]?.contains(field) ?: (template.field(field)?.copy == true)

    /** The first address of the first field that the browser may fill in by. */
    fun address(document: ItemDocument): String? =
        of(document.template)?.fields.orEmpty().filter { it.browserMatch }.firstNotNullOfOrNull { document.values[it.id]?.texts?.firstOrNull() }

    fun waits(template: Template, field: Field): Boolean = !field.required && usual[template.id]?.let { field.id !in it } ?: (field.id == "notes")

    fun totp(raw: String): TotpConfig? = try { TotpInput.parse(raw) } catch (_: TotpInputException) { null }

    /** As Desktop would store it. */
    fun normalized(document: ItemDocument): ItemDocument {
        val template = of(document.template) ?: return document
        val clean = Normalizer.normalize(template, valuesOf(document)) { raw -> totp(raw)?.let(TotpInput::format) }
        return ItemDocument(
            document.template, document.templateVersion,
            clean.values.associate { it.id to if (it.many) FieldValue.Many(it.texts) else FieldValue.One(it.texts.first()) }, document.custom,
        )
    }

    /** What Desktop would refuse of [document], already [normalized]. */
    fun problems(document: ItemDocument): Problems {
        val template = of(document.template) ?: return Problems(emptyMap(), emptyList())
        val fields = LinkedHashMap<String, Problem>()
        val item = ArrayList<Problem>()
        for (issue in ItemValidation.validate(template, valuesOf(document), rules)) {
            val problem = Problem(issue.code, issue.limit)
            when (val target = issue.target) {
                is IssueTarget.Field -> fields.putIfAbsent(target.id, problem)
                is IssueTarget.Custom -> fields.putIfAbsent("custom:" + document.custom[target.index].id, problem)
                else -> item += problem
            }
        }
        return Problems(fields, item)
    }

    private fun valuesOf(document: ItemDocument) = ItemValues(
        document.template, document.templateVersion.toInt(),
        document.values.map { (id, value) -> FieldEntry(id, value.texts, value is FieldValue.Many) },
        document.custom.map { CustomEntry(it.id.toString(), it.section, it.key, it.value, it.multiline) },
    )
}

internal fun Template.privateKeyOf(document: ItemDocument): String? =
    fields.firstOrNull { it.type == "ssh-private-key" }?.let { document.text(it.id) }?.ifEmpty { null }
