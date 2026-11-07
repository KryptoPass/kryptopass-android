package org.kryptopass.android.vault

import java.util.UUID
import org.kryptopass.vault.CustomField
import org.kryptopass.vault.ItemDocument
import org.kryptopass.vault.ItemIcon
import org.kryptopass.vault.OpenedItem

/**
 * How the phone's per-kind screens map to template fields, the same mapping as Desktop's
 * `secrets_projection`. A kind is the template of the same id; templates without their own screen
 * use the custom one, one record per stored field. Saving starts from the stored document, so what
 * a screen does not show survives.
 */
object ItemMapping {
    private const val CUSTOM_SECTION = "extra"
    private const val NOTES = "notes"

    fun templateOf(kind: LocalEntryKind): String = when (kind) {
        LocalEntryKind.SSH_KEY -> "ssh-key"
        LocalEntryKind.UNSUPPORTED -> "custom"
        else -> kind.name.lowercase()
    }

    private fun kindOf(template: String): LocalEntryKind = when (template) {
        "login" -> LocalEntryKind.LOGIN
        "note" -> LocalEntryKind.NOTE
        "card" -> LocalEntryKind.CARD
        "totp" -> LocalEntryKind.TOTP
        "identity" -> LocalEntryKind.IDENTITY
        "wifi" -> LocalEntryKind.WIFI
        "license" -> LocalEntryKind.LICENSE
        "ssh-key" -> LocalEntryKind.SSH_KEY
        else -> LocalEntryKind.CUSTOM
    }

    fun toEntry(item: OpenedItem, folderPath: List<String>, heldKey: String?): LocalVaultEntry {
        val content = contentOf(item.document)
        val login = content as? EntryContent.Login
        return LocalVaultEntry(
            id = item.id.toString(),
            revision = 0,
            title = item.state.title,
            kind = kindOf(item.document.template),
            username = login?.username.orEmpty(),
            password = login?.password.orEmpty(),
            urls = login?.urls.orEmpty(),
            value = (content as? EntryContent.Note)?.value.orEmpty(),
            notes = content.notes,
            favorite = item.state.favorite,
            trashed = item.state.trashed,
            expectedSyncHeads = item.heads,
            hasConflict = item.conflicted,
            folder = folderPath,
            icon = iconOf(item.state.icon),
            keyFingerprint = heldKey,
            content = content,
        )
    }

    /** A picture Desktop keeps locally does not travel, so here the item shows its automatic icon. */
    fun iconOf(icon: ItemIcon?): VaultIcon? = when (icon) {
        is ItemIcon.Theme -> VaultIcon.Theme(icon.name)
        is ItemIcon.Favicon, is ItemIcon.Image, null -> null
    }

    fun contentOf(document: ItemDocument): EntryContent {
        val notes = document.text(NOTES)
        return when (document.template) {
            "login" -> EntryContent.Login(
                username = document.text("username").ifEmpty { document.text("email") },
                password = document.text("password"),
                notes = notes,
                urls = document.list("urls"),
                totp = totp(document.text("totp")),
            )
            "note" -> EntryContent.Note(document.text("body"), "")
            "card" -> {
                val (year, month) = document.text("expiry").split('-').let {
                    it.getOrNull(0)?.toLongOrNull() to it.getOrNull(1)?.toLongOrNull()
                }
                EntryContent.Card(
                    document.text("holder"), document.text("number"), month, year,
                    document.text("cvv"), document.text("pin"), notes,
                )
            }
            "totp" -> {
                val config = totp(document.text("uri"))
                if (config == null) records(document) else EntryContent.Totp(config, notes)
            }
            "identity" -> EntryContent.Identity(
                document.text("first-name"), document.text("last-name"), emptyList(),
                document.list("email"), document.list("phone"), document.text("street"), notes,
            )
            "wifi" -> EntryContent.Wifi(
                document.text("ssid"),
                when (val security = document.text("security")) {
                    "none" -> "open"
                    "" -> "wpa"
                    else -> security
                },
                document.text("password"),
                document.text("hidden") == "true",
                notes,
            )
            "license" -> EntryContent.License(
                document.text("product"), document.text("license-key"), document.text("licensed-to"),
                document.text("email"), document.text("version"),
                document.text("purchase-date").ifEmpty { null }, document.text("expiry-date").ifEmpty { null }, notes,
            )
            "ssh-key" -> EntryContent.SshKey(
                document.text("private-key"), document.text("passphrase"), document.text("public-key"),
                document.text("fingerprint"), document.text("public-key").substringBefore(' '),
                document.text("user"), document.list("hosts"), notes,
            )
            else -> records(document)
        }
    }

    /** One record per stored field, then the added fields; the id says which is which on saving. */
    private fun records(document: ItemDocument): EntryContent.Custom {
        val fields = document.values.keys.filter { it != NOTES }.map { field ->
            CustomRecord(
                "field:$field", fieldLabel(field),
                document.list(field).joinToString("\n"), multiline = false, concealed = concealedField(field),
            )
        }
        val added = document.custom.map {
            CustomRecord("custom:${it.id}", it.key, it.value, it.multiline, it.concealed)
        }
        return EntryContent.Custom(fields + added, document.text(NOTES))
    }

    private fun fieldLabel(field: String) =
        field.replace('-', ' ').replaceFirstChar { it.titlecase() }

    private val CONCEALED = Regex("password|secret|token|pin|cvv|key|seed|passphrase")

    private fun concealedField(field: String) = CONCEALED.containsMatchIn(field)

    private fun totp(input: String): TotpConfig? = try {
        TotpInput.parse(input)
    } catch (_: TotpInputException) {
        null
    }

    /** [base] with what the phone edits; a new item starts from an empty document of its kind. */
    fun document(kind: LocalEntryKind, content: EntryContent, base: ItemDocument?): ItemDocument {
        var doc = base ?: ItemDocument.empty(templateOf(kind))
        fun text(field: String, value: String) { doc = doc.withText(field, value) }
        fun list(field: String, values: List<String>) { doc = doc.withList(field, values) }
        when (content) {
            is EntryContent.Login -> {
                // An email-only login shows it as its username: only a real change moves it.
                if (doc.text("username").isNotEmpty() || content.username != doc.text("email")) {
                    text("username", content.username)
                }
                text("password", content.password)
                list("urls", content.urls)
                text("totp", content.totp?.let(TotpInput::format).orEmpty())
                text(NOTES, content.notes)
            }
            is EntryContent.Note -> {
                val body = if (content.notes.isEmpty()) content.value else content.value + "\n\n" + content.notes
                text("body", body)
            }
            is EntryContent.Card -> {
                text("holder", content.holder)
                text("number", content.number)
                val month = content.expiryMonth
                val year = content.expiryYear
                text("expiry", if (month != null && year != null) "%04d-%02d".format(year, month) else "")
                text("cvv", content.cvv)
                text("pin", content.pin)
                text(NOTES, content.notes)
            }
            is EntryContent.Totp -> {
                text("uri", TotpInput.format(content.config))
                text("issuer", content.config.issuer.orEmpty())
                text("account", content.config.account.orEmpty())
                text(NOTES, content.notes)
            }
            is EntryContent.Identity -> {
                text("first-name", content.firstName)
                text("last-name", content.lastName)
                list("email", content.emails)
                list("phone", content.phones)
                text("street", content.address)
                text(NOTES, content.notes)
                // The template has no documents: they stay as added fields, as on Desktop.
                val added = content.documents.flatMap { document ->
                    listOf(
                        "Tipo de documento" to document.documentType,
                        "Número de documento" to document.number,
                        "País" to document.country,
                        "Vencimiento" to document.expires,
                    ).mapNotNull { (label, value) -> value?.takeIf { it.isNotEmpty() }?.let { label to it } }.map { (label, value) ->
                        CustomField(UUID.randomUUID(), CUSTOM_SECTION, label, value, false, label == "Número de documento")
                    }
                }
                doc = doc.withCustom(doc.custom + added)
            }
            is EntryContent.Wifi -> {
                text("ssid", content.ssid)
                text("security", if (content.security == "open") "none" else content.security)
                text("password", content.password)
                text("hidden", if (content.hidden) "true" else "")
                text(NOTES, content.notes)
            }
            is EntryContent.License -> {
                text("product", content.product)
                text("license-key", content.licenseKey)
                text("licensed-to", content.holder)
                text("email", content.email)
                text("version", content.version)
                text("purchase-date", content.purchased.orEmpty())
                text("expiry-date", content.expires.orEmpty())
                text(NOTES, content.notes)
            }
            is EntryContent.SshKey -> {
                text("private-key", content.privateKey)
                text("passphrase", content.passphrase)
                text("public-key", content.publicKey)
                text("fingerprint", content.fingerprint)
                text("user", content.user)
                list("hosts", content.hosts)
                text(NOTES, content.notes)
            }
            is EntryContent.Custom -> {
                val kept = ArrayList<CustomField>()
                for (record in content.records) {
                    val field = record.id.removePrefix("field:")
                    if (field != record.id) {
                        val multiple = doc.values[field] is org.kryptopass.vault.FieldValue.Many
                        if (multiple) list(field, record.value.split('\n')) else text(field, record.value)
                        continue
                    }
                    if (record.key.isEmpty() && record.value.isEmpty()) continue
                    val existing = record.id.removePrefix("custom:").takeIf { it != record.id }
                        ?.let { id -> doc.custom.firstOrNull { it.id.toString() == id } }
                    kept += CustomField(
                        existing?.id ?: UUID.randomUUID(), existing?.section ?: CUSTOM_SECTION,
                        record.key, record.value, record.multiline, record.concealed,
                    )
                }
                doc = doc.withCustom(kept)
                text(NOTES, content.notes)
            }
        }
        return doc
    }

    /** The size [content] takes in storage, for the editor's limit. */
    fun encodedSize(content: EntryContent): Int = when (content) {
        is EntryContent.Login -> document(LocalEntryKind.LOGIN, content, null)
        is EntryContent.Note -> document(LocalEntryKind.NOTE, content, null)
        is EntryContent.Custom -> document(LocalEntryKind.CUSTOM, content, null)
        is EntryContent.Card -> document(LocalEntryKind.CARD, content, null)
        is EntryContent.Totp -> document(LocalEntryKind.TOTP, content, null)
        is EntryContent.Identity -> document(LocalEntryKind.IDENTITY, content, null)
        is EntryContent.Wifi -> document(LocalEntryKind.WIFI, content, null)
        is EntryContent.License -> document(LocalEntryKind.LICENSE, content, null)
        is EntryContent.SshKey -> document(LocalEntryKind.SSH_KEY, content, null)
    }.encode().size

}
