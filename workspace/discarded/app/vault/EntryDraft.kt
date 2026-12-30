package org.kryptopass.android.vault

/**
 * Editable copy of one entry, independent of the screen. [check] applies Desktop's rules
 * (`kp-core` content, vault object and TOTP) so Desktop never rejects what the phone saves.
 * Never log it.
 */
class EntryDraft(
    val kind: LocalEntryKind,
    val title: String = "",
    /** Note body (the `value` field of a note). */
    val body: String = "",
    val notes: String = "",
    /** Fields of every kind but notes, edited through the form of its template. */
    val details: EntryContent? = null,
) {
    fun copy(
        title: String = this.title, body: String = this.body, notes: String = this.notes,
        details: EntryContent? = this.details,
    ) = EntryDraft(kind, title, body, notes, details)

    /** True when something differs from [original], so back needs a confirmation. */
    fun differsFrom(original: EntryDraft) = title != original.title || body != original.body ||
        notes != original.notes || details != original.details

    override fun toString() = "EntryDraft(<redacted>)"

    companion object {
        const val MAX_TITLE_BYTES = 512
        const val MAX_NOTES_BYTES = 256 * 1024
        const val MAX_NOTE_VALUE_BYTES = 256 * 1024
        const val MAX_CONTENT_BYTES = 1024 * 1024

        /** Draft for [entry]; a new entry (no content) starts empty. */
        fun from(entry: LocalVaultEntry): EntryDraft {
            return EntryDraft(
                kind = entry.kind, title = entry.title, body = entry.value, notes = entry.notes,
                details = when (entry.kind) {
                    LocalEntryKind.NOTE, LocalEntryKind.UNSUPPORTED -> null
                    else -> entry.content ?: defaultDetails(entry.kind)
                },
            )
        }

        private fun defaultDetails(kind: LocalEntryKind): EntryContent? = when (kind) {
            LocalEntryKind.LOGIN, LocalEntryKind.CARD, LocalEntryKind.TOTP, LocalEntryKind.IDENTITY,
            LocalEntryKind.WIFI, LocalEntryKind.LICENSE, LocalEntryKind.CUSTOM, LocalEntryKind.SSH_KEY ->
                EntryContent.Templated(ItemMapping.templateOf(kind), emptyMap(), emptyList(), "")
            else -> null
        }
    }
}

/** Outcome of [EntryDraftRules.check]: field errors (Spanish) or the content to save. */
class DraftCheck(val errors: Map<String, String>, val content: EntryContent?) {
    val valid: Boolean get() = errors.isEmpty() && content != null
    override fun toString() = "DraftCheck(errors=${errors.keys})"
}

object EntryDraftRules {
    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size

    fun check(draft: EntryDraft): DraftCheck {
        val errors = LinkedHashMap<String, String>()
        if (draft.title.isBlank()) errors["title"] = "El título es obligatorio."
        else if (bytes(draft.title) > EntryDraft.MAX_TITLE_BYTES) errors["title"] = "El título es demasiado largo (máximo 512 bytes)."
        if (bytes(draft.notes) > EntryDraft.MAX_NOTES_BYTES) errors["notes"] = "Las notas son demasiado largas (máximo 256 KiB)."
        val content: EntryContent? = when (draft.kind) {
            LocalEntryKind.NOTE -> {
                if (bytes(draft.body) > EntryDraft.MAX_NOTE_VALUE_BYTES) {
                    errors["body"] = "El texto es demasiado largo (máximo 256 KiB)."
                }
                val note = EntryContent.Note(draft.body)
                TemplateRules.problems(ItemMapping.document(draft.kind, note, null))["field:body"]?.let { errors["body"] = it }
                note
            }
            LocalEntryKind.LOGIN, LocalEntryKind.CARD, LocalEntryKind.TOTP, LocalEntryKind.IDENTITY,
            LocalEntryKind.WIFI, LocalEntryKind.LICENSE, LocalEntryKind.CUSTOM, LocalEntryKind.SSH_KEY -> templated(draft, errors)
            LocalEntryKind.UNSUPPORTED -> { errors["kind"] = "Este tipo todavía no se puede editar en el teléfono."; null }
        }
        if (errors.isEmpty() && content != null &&
            ItemMapping.encodedSize(content) > EntryDraft.MAX_CONTENT_BYTES
        ) errors["notes"] = "El elemento supera 1 MiB."
        return DraftCheck(errors, if (errors.isEmpty()) content else null)
    }

    /** Kinds built from their template: the template's rules, each problem under its field. */
    private fun templated(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        // Notes are the editor's own field, shared by every kind.
        val content = (draft.details as? EntryContent.Templated)?.copy(notes = draft.notes)
        if (content == null) {
            errors["kind"] = "No se pudieron leer los datos del elemento."
            return null
        }
        errors.putAll(TemplateRules.problems(ItemMapping.document(draft.kind, content, null)))
        return content
    }

    fun apply(original: LocalVaultEntry, draft: EntryDraft, check: DraftCheck, icon: VaultIcon?): LocalVaultEntry {
        val content = requireNotNull(check.content)
        val login = (content as? EntryContent.Templated)?.takeIf { it.template == "login" }
        val note = content as? EntryContent.Note
        return LocalVaultEntry(
            original.id, original.revision, draft.title, original.kind,
            login?.text("username").orEmpty().ifEmpty { login?.text("email").orEmpty() },
            login?.text("password").orEmpty(), login?.list("urls").orEmpty(), note?.value.orEmpty(),
            content.notes, original.favorite, original.trashed, original.expectedSyncHeads,
            original.contentSupported, original.hasConflict, original.isTombstone, original.folder, icon,
            original.keyFingerprint, original.unavailableReason, content,
        )
    }
}
