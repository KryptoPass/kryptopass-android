package org.kryptopass.android.vault

import org.kryptopass.template.Issue
import org.kryptopass.template.TemplateCheck
import org.kryptopass.template.TemplateLibrary
import org.kryptopass.vault.ItemDocument

/**
 * Desktop's item templates (the same XML, in `template-core`) checked before saving, so the phone
 * refuses what Desktop refuses and says it the same way: the field's own label and the problem.
 * The document is the one that will be stored, with what the phone does not edit kept from before.
 */
object TemplateRules {
    /** The app's text is Spanish; the catalogs fall back like Desktop's when a label is missing. */
    private const val LANGUAGE = "es"

    val library: TemplateLibrary by lazy { TemplateLibrary.builtin() }

    /** Throws the explained refusal when [document] breaks its template's rules. */
    fun requireValid(document: ItemDocument) {
        val template = library.template(document.template)
        if (template == null) {
            android.util.Log.w("KryptoPassVault", "No bundled template for template=${document.template}")
            return
        }
        val issues = TemplateCheck.issues(template, document.values.mapValues { it.value.texts })
        if (issues.isEmpty()) return
        // Codes and field ids only: never values.
        android.util.Log.i(
            "KryptoPassVault",
            "Item refused by its template template=${template.id} issues=${issues.joinToString { "${it.code}:${it.field}" }}",
        )
        throw VaultFailureMessage(issues.map { sentence(it, template) }.distinct().joinToString(" "))
    }

    // Phrased so it never agrees with the label's gender, as on Desktop.
    private fun sentence(issue: Issue, template: org.kryptopass.template.Template): String {
        val subject = issue.field?.let(template::field)?.let { "«${library.label(it, LANGUAGE)}»" } ?: "el elemento"
        val text = when (issue.code) {
            Issue.REQUIRED -> "Falta $subject."
            Issue.TOO_LONG -> "$subject supera el máximo de ${issue.limit} bytes."
            Issue.TOO_MANY -> "$subject admite como máximo ${issue.limit} valores."
            Issue.WRONG_SHAPE -> "$subject solo admite un valor."
            else -> "$subject no tiene un valor válido."
        }
        return text.replaceFirstChar { it.uppercase() }
    }
}
