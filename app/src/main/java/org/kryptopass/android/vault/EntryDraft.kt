package org.kryptopass.android.vault

import java.util.Calendar
import java.util.UUID

/**
 * Editable copy of one entry, independent of the screen. [check] applies Desktop's rules
 * (`kp-core` content, vault object and TOTP) so Desktop never rejects what the phone saves.
 * Never log it.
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
    /** Kind-specific fields for the non-login/note editors. */
    val details: EntryContent? = null,
) {
    fun copy(
        title: String = this.title, username: String = this.username, password: String = this.password,
        urls: List<String> = this.urls, body: String = this.body, notes: String = this.notes,
        totpInput: String = this.totpInput, details: EntryContent? = this.details,
    ) = EntryDraft(kind, title, username, password, urls, body, notes, totpInput, base, details)

    /** True when something differs from [original], so back needs a confirmation. */
    fun differsFrom(original: EntryDraft) = title != original.title || username != original.username ||
        password != original.password || urls != original.urls || body != original.body ||
        notes != original.notes || totpInput != original.totpInput || details != original.details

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
            val totp = entry.content as? EntryContent.Totp
            return EntryDraft(
                kind = entry.kind, title = entry.title, username = entry.username, password = entry.password,
                urls = entry.urls, body = entry.value, notes = entry.notes,
                totpInput = login?.totp?.let { TotpInput.format(it) }
                    ?: totp?.config?.let { TotpInput.format(it) }.orEmpty(),
                base = entry.content,
                details = when (entry.kind) {
                    LocalEntryKind.LOGIN, LocalEntryKind.NOTE, LocalEntryKind.TOTP, LocalEntryKind.UNSUPPORTED -> null
                    else -> entry.content ?: defaultDetails(entry.kind)
                },
            )
        }

        private fun defaultDetails(kind: LocalEntryKind): EntryContent? = when (kind) {
            LocalEntryKind.CARD -> {
                val calendar = Calendar.getInstance()
                EntryContent.Card(
                    "", "", (calendar.get(Calendar.MONTH) + 1).toLong(), calendar.get(Calendar.YEAR).toLong(),
                    "", "", "",
                )
            }
            LocalEntryKind.IDENTITY -> EntryContent.Identity("", "", emptyList(), emptyList(), emptyList(), "", "")
            LocalEntryKind.WIFI -> EntryContent.Wifi("", "wpa", "", false, "")
            LocalEntryKind.LICENSE -> EntryContent.License("", "", "", "", "", "", "", "")
            LocalEntryKind.SSH_KEY -> EntryContent.SshKey("", "", "", "", "", "", emptyList(), "")
            LocalEntryKind.CUSTOM -> EntryContent.Custom(emptyList(), "")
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
            LocalEntryKind.LOGIN -> login(draft, errors)
            LocalEntryKind.NOTE -> {
                if (bytes(draft.body) > EntryDraft.MAX_NOTE_VALUE_BYTES) {
                    errors["body"] = "El texto es demasiado largo (máximo 256 KiB)."
                }
                EntryContent.Note(draft.body, draft.notes)
            }
            LocalEntryKind.CARD -> card(draft, errors)
            LocalEntryKind.TOTP -> totp(draft, errors)
            LocalEntryKind.IDENTITY -> identity(draft, errors)
            LocalEntryKind.WIFI -> wifi(draft, errors)
            LocalEntryKind.LICENSE -> license(draft, errors)
            LocalEntryKind.SSH_KEY -> ssh(draft, errors)
            LocalEntryKind.CUSTOM -> custom(draft, errors)
            LocalEntryKind.UNSUPPORTED -> { errors["kind"] = "Este tipo todavía no se puede editar en el teléfono."; null }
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

    private const val MAX_CARD_HOLDER = 1024
    private const val MAX_CARD_NUMBER = 64
    private const val MAX_SECRET_FIELD = 64
    private const val MAX_TEXT_FIELD = 16 * 1024
    private const val MAX_CONTACT_FIELD = 2 * 1024
    private const val MAX_IDENTITY_DOCUMENTS = 100
    private const val MAX_IDENTITY_CONTACTS = 100
    private const val MAX_SSH_PRIVATE = 512 * 1024
    private const val MAX_SSH_PASSPHRASE = 64 * 1024
    private const val MAX_SSH_HOSTS = 100
    private const val MAX_CUSTOM_RECORDS = 100
    private const val MAX_CUSTOM_KEY = 512

    private fun canonicalUuid(value: String): Boolean = try {
        val id = UUID.fromString(value)
        id.toString() == value && (id.mostSignificantBits != 0L || id.leastSignificantBits != 0L)
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun card(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val card = draft.details as? EntryContent.Card ?: run {
            errors["kind"] = "No se pudieron leer los datos de la tarjeta."
            return null
        }
        if (bytes(card.holder) > MAX_CARD_HOLDER) errors["holder"] = "El titular es demasiado largo (máximo 1 KiB)."
        val digits = card.number.count { it in '0'..'9' }
        if (bytes(card.number) > MAX_CARD_NUMBER ||
            card.number.any { it !in '0'..'9' && it != ' ' && it != '-' } ||
            digits !in 12..19
        ) errors["number"] = "El número debe tener entre 12 y 19 dígitos; solo espacios o guiones."
        if ((card.expiryMonth ?: 0L) !in 1L..12L) errors["expiryMonth"] = "El mes debe estar entre 1 y 12."
        if ((card.expiryYear ?: 0L) !in 1900L..9999L) errors["expiryYear"] = "El año no es válido."
        if (card.cvv.isNotEmpty() && (card.cvv.length !in 3..4 || !card.cvv.all { it in '0'..'9' })) {
            errors["cvv"] = "El CVV debe tener 3 o 4 dígitos."
        }
        if (bytes(card.pin) > MAX_SECRET_FIELD || !card.pin.all { it in '0'..'9' }) {
            errors["pin"] = "El PIN solo puede tener dígitos (máximo 64)."
        }
        return EntryContent.Card(card.holder, card.number, card.expiryMonth, card.expiryYear, card.cvv, card.pin, draft.notes)
    }

    private fun totp(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val config = try {
            TotpInput.parse(draft.totpInput)
        } catch (failure: TotpInputException) {
            errors["totp"] = failure.message.orEmpty()
            null
        }
        if (config == null) {
            if (!errors.containsKey("totp")) errors["totp"] = "El secreto o enlace TOTP es obligatorio."
            return null
        }
        return EntryContent.Totp(config, draft.notes)
    }

    private fun identity(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val identity = draft.details as? EntryContent.Identity ?: run {
            errors["kind"] = "No se pudieron leer los datos de la identidad."
            return null
        }
        if (bytes(identity.firstName) > MAX_TEXT_FIELD) errors["firstName"] = "El nombre es demasiado largo (máximo 16 KiB)."
        if (bytes(identity.lastName) > MAX_TEXT_FIELD) errors["lastName"] = "Los apellidos son demasiado largos (máximo 16 KiB)."
        if (identity.documents.size > MAX_IDENTITY_DOCUMENTS) errors["documents"] = "Hay demasiados documentos (máximo 100)."
        val ids = HashSet<String>()
        identity.documents.forEach { document ->
            if (!canonicalUuid(document.id) || !ids.add(document.id)) {
                errors["documents"] = "Hay un documento con un identificador no válido o repetido."
            }
            if (bytes(document.documentType) > 256) errors["documents"] = "El tipo de documento es demasiado largo."
            if (bytes(document.number) > MAX_TEXT_FIELD) errors["documents"] = "El número de documento es demasiado largo."
            if (bytes(document.country) > 256) errors["documents"] = "El país del documento es demasiado largo."
            if (bytes(document.expires.orEmpty()) > 256) errors["documents"] = "La caducidad del documento es demasiado larga."
        }
        if (identity.emails.size > MAX_IDENTITY_CONTACTS) errors["emails"] = "Hay demasiados correos (máximo 100)."
        else if (identity.emails.any { bytes(it) > MAX_CONTACT_FIELD }) errors["emails"] = "Un correo es demasiado largo (máximo 2 KiB)."
        if (identity.phones.size > MAX_IDENTITY_CONTACTS) errors["phones"] = "Hay demasiados teléfonos (máximo 100)."
        else if (identity.phones.any { bytes(it) > MAX_CONTACT_FIELD }) errors["phones"] = "Un teléfono es demasiado largo (máximo 2 KiB)."
        if (bytes(identity.address) > MAX_TEXT_FIELD) errors["address"] = "La dirección es demasiado larga (máximo 16 KiB)."
        return EntryContent.Identity(identity.firstName, identity.lastName, identity.documents, identity.emails, identity.phones, identity.address, draft.notes)
    }

    private fun wifi(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val wifi = draft.details as? EntryContent.Wifi ?: run {
            errors["kind"] = "No se pudieron leer los datos de la red Wi-Fi."
            return null
        }
        if (bytes(wifi.ssid) !in 1..32) errors["ssid"] = "El SSID debe tener entre 1 y 32 bytes."
        if (bytes(wifi.password) > MAX_SECRET_FIELD) errors["password"] = "La contraseña Wi-Fi es demasiado larga."
        val security = wifi.security.lowercase()
        if (security !in setOf("open", "wep", "wpa", "wpa3")) errors["security"] = "El tipo de seguridad no es válido."
        when (security) {
            "open" -> if (wifi.password.isNotEmpty()) errors["password"] = "Una red abierta no lleva contraseña."
            "wep" -> if (!validWep(wifi.password)) errors["password"] = "La clave WEP debe tener 5/13 caracteres o 10/26 dígitos hexadecimales."
            "wpa", "wpa3" -> if (!validWpa(wifi.password)) errors["password"] = "La clave WPA debe tener 8–63 caracteres o 64 dígitos hexadecimales."
        }
        return EntryContent.Wifi(wifi.ssid, security, wifi.password, wifi.hidden, draft.notes)
    }

    private fun validWep(value: String): Boolean {
        val size = bytes(value)
        return (size in setOf(5, 13) && value.all { it.code in 0..127 }) ||
            (size in setOf(10, 26) && value.all { it in "0123456789abcdefABCDEF" })
    }

    private fun validWpa(value: String): Boolean {
        val size = bytes(value)
        return size in 8..63 || (size == 64 && value.all { it in "0123456789abcdefABCDEF" })
    }

    private fun license(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val license = draft.details as? EntryContent.License ?: run {
            errors["kind"] = "No se pudieron leer los datos de la licencia."
            return null
        }
        if (license.product.isEmpty()) errors["product"] = "El producto es obligatorio."
        else if (bytes(license.product) > MAX_TEXT_FIELD) errors["product"] = "El producto es demasiado largo."
        if (license.licenseKey.isEmpty()) errors["licenseKey"] = "La clave de licencia es obligatoria."
        else if (bytes(license.licenseKey) > MAX_TEXT_FIELD) errors["licenseKey"] = "La clave es demasiado larga."
        if (bytes(license.holder) > MAX_TEXT_FIELD) errors["holder"] = "El titular es demasiado largo."
        if (bytes(license.email) > MAX_TEXT_FIELD) errors["email"] = "El correo es demasiado largo."
        if (bytes(license.version) > MAX_TEXT_FIELD) errors["version"] = "La versión es demasiado larga."
        if (bytes(license.purchased.orEmpty()) > 256) errors["purchased"] = "La fecha de compra es demasiado larga."
        if (bytes(license.expires.orEmpty()) > 256) errors["expires"] = "La fecha de caducidad es demasiado larga."
        return EntryContent.License(license.product, license.licenseKey, license.holder, license.email, license.version, license.purchased, license.expires, draft.notes)
    }

    private fun ssh(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val ssh = draft.details as? EntryContent.SshKey ?: run {
            errors["kind"] = "No se pudieron leer los datos de la clave SSH."
            return null
        }
        if (bytes(ssh.privateKey) !in 1..MAX_SSH_PRIVATE ||
            ssh.publicKey.isEmpty() || ssh.fingerprint.isEmpty() || ssh.algorithm.isEmpty()
        ) errors["ssh"] = "Importa la clave SSH en Desktop; aquí solo puedes editar usuario, hosts y notas."
        if (bytes(ssh.passphrase) > MAX_SSH_PASSPHRASE) errors["passphrase"] = "La contraseña de la clave es demasiado larga."
        if (bytes(ssh.user) > MAX_TEXT_FIELD) errors["sshUser"] = "El usuario SSH es demasiado largo."
        if (ssh.hosts.size > MAX_SSH_HOSTS) errors["hosts"] = "Hay demasiados hosts (máximo 100)."
        else if (ssh.hosts.any { bytes(it) !in 1..MAX_TEXT_FIELD }) errors["hosts"] = "Un host está vacío o es demasiado largo."
        return EntryContent.SshKey(ssh.privateKey, ssh.passphrase, ssh.publicKey, ssh.fingerprint, ssh.algorithm, ssh.user, ssh.hosts, draft.notes)
    }

    private fun custom(draft: EntryDraft, errors: MutableMap<String, String>): EntryContent? {
        val custom = draft.details as? EntryContent.Custom ?: run {
            errors["kind"] = "No se pudieron leer los campos personalizados."
            return null
        }
        if (custom.records.size > MAX_CUSTOM_RECORDS) errors["records"] = "Hay demasiados campos (máximo 100)."
        val ids = HashSet<String>()
        custom.records.forEach { record ->
            if (!canonicalUuid(record.id) || !ids.add(record.id)) {
                errors["records"] = "Hay un campo con un identificador no válido o repetido."
            }
            if (bytes(record.key) !in 1..MAX_CUSTOM_KEY) errors["records"] = "Un campo tiene un nombre vacío o demasiado largo."
            if (bytes(record.value) > EntryDraft.MAX_NOTE_VALUE_BYTES) errors["records"] = "Un valor es demasiado largo."
        }
        return EntryContent.Custom(custom.records, draft.notes)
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
