package org.kryptopass.android.vault

/**
 * Editable copy of a login or note, independent of the screen. [check] applies Desktop's rules
 * (`kp-core` content.rs, login.rs, note.rs, vault_object.rs, otp.rs) so Desktop never rejects
 * what the phone saves. Never log it.
 */
class EntryDraft(
    val kind: LocalEntryKind,
    val title: String = "",
    val username: String = "",
    val password: String = "",
    val urls: List<String> = emptyList(),
    /** Note body (the `value` field of a note). */
    val body: String = "",
    val notes: String = "",
    /** Secret or otpauth URI as typed; empty means no TOTP. */
    val totpInput: String = "",
    /** The decoded content being edited, whose history and unchanged TOTP are preserved. */
    val base: EntryContent? = null,
) {
    fun copy(
        title: String = this.title, username: String = this.username, password: String = this.password,
        urls: List<String> = this.urls, body: String = this.body, notes: String = this.notes,
        totpInput: String = this.totpInput,
    ) = EntryDraft(kind, title, username, password, urls, body, notes, totpInput, base)

    /** True when something differs from [original], so back needs a confirmation. */
    fun differsFrom(original: EntryDraft) = title != original.title || username != original.username ||
        password != original.password || urls != original.urls || body != original.body ||
        notes != original.notes || totpInput != original.totpInput

    override fun toString() = "EntryDraft(<redacted>)"

    companion object {
        const val MAX_TITLE_BYTES = 512
        const val MAX_USERNAME_BYTES = 16 * 1024
        const val MAX_PASSWORD_BYTES = 64 * 1024
        const val MAX_URL_BYTES = 8 * 1024
        const val MAX_URLS = 100
        const val MAX_NOTES_BYTES = 256 * 1024
        const val MAX_NOTE_VALUE_BYTES = 256 * 1024
        const val MAX_CONTENT_BYTES = 1024 * 1024

        /** Draft for [entry]; a new entry (no content) starts empty. */
        fun from(entry: LocalVaultEntry): EntryDraft {
            val login = entry.content as? EntryContent.Login
            return EntryDraft(
                kind = entry.kind, title = entry.title, username = entry.username, password = entry.password,
                urls = entry.urls, body = entry.value, notes = entry.notes,
                totpInput = login?.totp?.let { TotpInput.format(it) }.orEmpty(), base = entry.content,
            )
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
            LocalEntryKind.LOGIN -> login(draft, errors)
            LocalEntryKind.NOTE -> {
                if (bytes(draft.body) > EntryDraft.MAX_NOTE_VALUE_BYTES) {
                    errors["body"] = "El texto es demasiado largo (máximo 256 KiB)."
                }
                EntryContent.Note(draft.body, draft.notes)
            }
            else -> { errors["kind"] = "Este tipo todavía no se puede editar en el teléfono."; null }
        }
        if (errors.isEmpty() && content != null &&
            JsonTree.write(EntryContentCodec.encode(content)).toByteArray(Charsets.UTF_8).size > EntryDraft.MAX_CONTENT_BYTES
        ) errors["notes"] = "El elemento supera 1 MiB."
        return DraftCheck(errors, if (errors.isEmpty()) content else null)
    }

    private fun login(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent.Login {
        if (bytes(draft.username) > EntryDraft.MAX_USERNAME_BYTES) errors["username"] = "El usuario es demasiado largo (máximo 16 KiB)."
        if (bytes(draft.password) > EntryDraft.MAX_PASSWORD_BYTES) errors["password"] = "La contraseña es demasiado larga (máximo 64 KiB)."
        // Blank rows are dropped; Desktop rejects an empty URL.
        val urls = draft.urls.map { it.trim() }.filter { it.isNotEmpty() }
        if (urls.size > EntryDraft.MAX_URLS) errors["urls"] = "Hay demasiados sitios web (máximo 100)."
        else if (urls.any { bytes(it) > EntryDraft.MAX_URL_BYTES }) errors["urls"] = "Un sitio web es demasiado largo (máximo 8 KiB)."
        val base = draft.base as? EntryContent.Login
        val unchangedTotp = base != null && draft.totpInput == (base.totp?.let { TotpInput.format(it) }.orEmpty())
        val totp = if (unchangedTotp) base?.totp else try {
            TotpInput.parse(draft.totpInput)
        } catch (failure: TotpInputException) {
            errors["totp"] = failure.message.orEmpty()
            null
        }
        val history = base?.history ?: JsonObject(linkedMapOf(
            "events" to JsonArray(emptyList()), "versions" to JsonArray(emptyList()),
        ))
        return EntryContent.Login(draft.username, draft.password, draft.notes, urls, totp, history)
    }

    /** The entry to save: [original] with the draft's fields; folder, icon, flags and heads are kept. */
    fun apply(original: LocalVaultEntry, draft: EntryDraft, check: DraftCheck, icon: VaultIcon?): LocalVaultEntry {
        val content = requireNotNull(check.content)
        val login = content as? EntryContent.Login
        val note = content as? EntryContent.Note
        return LocalVaultEntry(
            original.id, original.revision, draft.title, original.kind,
            login?.username.orEmpty(), login?.password.orEmpty(), login?.urls.orEmpty(), note?.value.orEmpty(),
            content.notes, original.favorite, original.trashed, original.expectedSyncHeads,
            original.contentSupported, original.hasConflict, original.isTombstone, original.folder, icon,
            original.keyFingerprint, original.unavailableReason, content,
        )
    }
}
