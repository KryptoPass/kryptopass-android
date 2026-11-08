package org.kryptopass.android.vault

import org.kryptopass.template.CustomEntry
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
import org.kryptopass.vault.FieldValue
import org.kryptopass.vault.ItemDocument

/**
 * Desktop's item templates (the same XML, in `template-core`) applied before saving, so the phone
 * stores the same canonical values Desktop stores and refuses what Desktop refuses, saying it the
 * same way: the field's own label and the problem.
 */
object TemplateRules {
    /** The app's text is Spanish; the catalogs fall back like Desktop's when a label is missing. */
    private const val LANGUAGE = "es"

    val library: TemplateLibrary by lazy { TemplateLibrary.builtin() }

    /** Desktop's rules, with the TOTP rule backed by the phone's own parser as Desktop backs it by its own. */
    private val rules: FormatRules by lazy {
        FormatRules.standard().with("totp", FormatCheck { _, value ->
            val uri = value.length >= 10 && value.substring(0, 10).equals("otpauth://", ignoreCase = true)
            if (uri && totpOrNull(value) != null) null else Issue.INVALID_TOTP
        })
    }

    /** The label a person reads for [field], from the catalogs. */
    fun label(field: org.kryptopass.template.Field): String = library.label(field, LANGUAGE)

    fun sectionTitle(section: org.kryptopass.template.Section): String = library.sectionTitle(section, LANGUAGE)

    fun optionLabel(choice: String): String = library.optionLabel(choice, LANGUAGE)

    /** How a stored value reads in a detail: options by their name, booleans as yes or no. */
    fun display(field: org.kryptopass.template.Field, value: String): String = when (field.type) {
        "choice" -> optionLabel(value)
        "boolean" -> if (value == "true") "Sí" else "No"
        else -> value
    }

    /**
     * The problems of [document] keyed for the form: `field:<id>` under its field, `custom:<n>`
     * under an added field, `item` for the rest. Empty when it can be saved.
     */
    fun problems(document: ItemDocument): Map<String, String> {
        val template = library.template(document.template) ?: return emptyMap()
        val normalized = Normalizer.normalize(template, valuesOf(document)) { raw -> totpOrNull(raw)?.let(TotpInput::format) }
        val result = LinkedHashMap<String, String>()
        for (issue in ItemValidation.validate(template, normalized, rules)) {
            val key = when (val target = issue.target) {
                is IssueTarget.Field -> "field:${target.id}"
                is IssueTarget.Custom -> "custom:${target.index}"
                else -> "item"
            }
            result.merge(key, sentence(issue, template)) { old, new -> "$old $new" }
        }
        return result
    }

    /**
     * The document as it will be stored: normalized like Desktop's, then checked against its
     * template. Throws the explained refusal when it breaks a rule.
     */
    fun prepare(document: ItemDocument): ItemDocument {
        val template = library.template(document.template)
        if (template == null) {
            android.util.Log.w("KryptoPassVault", "No bundled template for template=${document.template}")
            return document
        }
        val normalized = Normalizer.normalize(template, valuesOf(document)) { raw ->
            totpOrNull(raw)?.let(TotpInput::format)
        }
        val issues = ItemValidation.validate(template, normalized, rules)
        if (issues.isNotEmpty()) {
            // Codes and targets only: never values.
            android.util.Log.i(
                "KryptoPassVault",
                "Item refused by its template template=${template.id} issues=${issues.joinToString { "${it.code}:${it.target}" }}",
            )
            throw VaultFailureMessage(issues.map { sentence(it, template) }.distinct().joinToString(" "))
        }
        return ItemDocument(
            document.template,
            document.templateVersion,
            normalized.values.associate { entry ->
                entry.id to if (entry.many) FieldValue.Many(entry.texts) else FieldValue.One(entry.texts.first())
            },
            document.custom,
        )
    }

    private fun valuesOf(document: ItemDocument) = ItemValues(
        template = document.template,
        templateVersion = document.templateVersion.toInt(),
        values = document.values.map { (id, value) -> FieldEntry(id, value.texts, value is FieldValue.Many) },
        custom = document.custom.map { CustomEntry(it.id.toString(), it.section, it.key, it.value, it.multiline) },
    )

    private fun totpOrNull(raw: String) = try {
        TotpInput.parse(raw)
    } catch (_: TotpInputException) {
        null
    }

    /** Desktop's wording (`item_issues.rs`), phrased so it never agrees with the label's gender. */
    private fun sentence(issue: Issue, template: Template): String {
        val subject = when (val target = issue.target) {
            is IssueTarget.Field -> template.field(target.id)?.let { "«${label(it)}»" } ?: "un campo"
            is IssueTarget.Custom -> "el campo añadido n.º ${target.index + 1}"
            is IssueTarget.Value -> "el valor n.º ${target.index + 1}"
            is IssueTarget.Section -> template.section(target.id)
                ?.let { "la sección «${library.sectionTitle(it, LANGUAGE)}»" } ?: "una sección"
            IssueTarget.Item -> "el elemento"
        }
        val text = when (issue.code) {
            Issue.REQUIRED -> "Falta $subject."
            Issue.TOO_LONG -> "$subject supera el máximo de ${issue.limit} bytes."
            Issue.TOO_MANY -> "$subject admite como máximo ${issue.limit} valores."
            Issue.INVALID_URL -> "$subject no contiene una dirección web válida."
            Issue.INVALID_EMAIL -> "$subject no contiene un correo válido."
            Issue.INVALID_PHONE -> "$subject no contiene un teléfono válido."
            Issue.INVALID_NUMBER -> "$subject no contiene un número válido."
            Issue.INVALID_DATE -> "$subject no contiene una fecha válida; usa AAAA-MM-DD."
            Issue.INVALID_TOTP -> "$subject no contiene una semilla TOTP válida (Base32 u otpauth://)."
            Issue.INVALID_CARD_NUMBER -> "$subject no contiene un número de tarjeta válido."
            Issue.INVALID_DIGITS -> "$subject no tiene la cantidad de dígitos esperada."
            Issue.INVALID_CHOICE -> "$subject tiene una opción que no existe."
            Issue.INVALID_CHARACTERS -> "$subject contiene caracteres no permitidos."
            Issue.INVALID_SSH_KEY -> "$subject no contiene una clave SSH válida."
            Issue.INVALID_WIFI_PASSWORD -> "$subject no contiene una contraseña Wi-Fi válida."
            Issue.DUPLICATE_FIELD, Issue.DUPLICATE_CUSTOM_ID -> "$subject aparece más de una vez."
            else -> "$subject no tiene un valor válido."
        }
        return text.replaceFirstChar { it.uppercase() }
    }
}
