package org.kryptopass.template

/**
 * One problem with an item's values, as a code and the field it concerns, never a sentence: the
 * codes are Desktop's (`kp-core` issue.rs), so both apps refuse the same items and say it the
 * same way. Only ids and limits, never values, so an issue is safe to log.
 */
data class Issue(val code: String, val field: String?, val limit: Int? = null) {
    companion object {
        const val REQUIRED = "required"
        const val TOO_LONG = "too-long"
        const val TOO_MANY = "too-many"
        const val WRONG_SHAPE = "wrong-shape"
    }
}

/** Checks values against what a template declares. Type formats are still checked by the app. */
object TemplateCheck {
    /** [values]: field id → its texts; a single field has one. Fields the template lacks are kept. */
    fun issues(template: Template, values: Map<String, List<String>>): List<Issue> {
        val issues = ArrayList<Issue>()
        for (field in template.fields) {
            val texts = values[field.id].orEmpty().filter { it.isNotEmpty() }
            if (field.required && texts.none { it.isNotBlank() }) {
                issues += Issue(Issue.REQUIRED, field.id)
                continue
            }
            val max = field.multipleMax
            if (max == null && texts.size > 1) issues += Issue(Issue.WRONG_SHAPE, field.id)
            if (max != null && texts.size > max) issues += Issue(Issue.TOO_MANY, field.id, max)
            val maxBytes = field.maxBytes
            if (maxBytes != null && texts.any { it.toByteArray(Charsets.UTF_8).size > maxBytes }) {
                issues += Issue(Issue.TOO_LONG, field.id, maxBytes)
            }
        }
        return issues
    }
}
