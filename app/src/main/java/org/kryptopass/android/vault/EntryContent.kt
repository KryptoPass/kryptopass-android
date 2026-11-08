package org.kryptopass.android.vault

import org.kryptopass.vault.JsonArray

/** One TOTP configuration, as Desktop stores it. Unknown shapes make the whole entry read-only. */
data class TotpConfig(
    val secret: String,
    val algorithm: String,
    val digits: Long,
    val period: Long,
    val issuer: String?,
    val account: String?,
    val originalLabel: String?,
    /** Kept as an opaque JSON subtree: Android never interprets or edits it. */
    val extensions: JsonArray,
) {
    override fun toString() = "TotpConfig(<redacted>)"
}

data class CustomRecord(val id: String, val key: String, val value: String, val multiline: Boolean, val concealed: Boolean) {
    override fun toString() = "CustomRecord(<redacted>)"
}

data class IdentityDocument(val id: String, val documentType: String, val number: String, val country: String, val expires: String?) {
    override fun toString() = "IdentityDocument(<redacted>)"
}

/** Content of every kind the phone edits, mapped to template fields by [ItemMapping]. Never log it. */
sealed class EntryContent {
    abstract val notes: String

    data class Login(
        val username: String, val password: String, override val notes: String, val urls: List<String>,
        val totp: TotpConfig?,
    ) : EntryContent()

    data class Note(val value: String, override val notes: String) : EntryContent()
    data class Custom(val records: List<CustomRecord>, override val notes: String) : EntryContent()
    /**
     * An item edited through the form built from its template: values by the template's field
     * ids, then the fields the person added. The template, not this class, says what each field is.
     */
    data class Templated(
        val template: String,
        val values: Map<String, List<String>>,
        val custom: List<CustomRecord>,
        override val notes: String,
    ) : EntryContent() {
        fun text(field: String): String = values[field]?.firstOrNull().orEmpty()
        fun list(field: String): List<String> = values[field].orEmpty()
        fun with(field: String, texts: List<String>): Templated = copy(values = values + (field to texts))
    }
    data class Card(
        val holder: String, val number: String, val expiryMonth: Long?, val expiryYear: Long?,
        val cvv: String, val pin: String, override val notes: String,
    ) : EntryContent()
    data class Totp(val config: TotpConfig, override val notes: String) : EntryContent()
    data class Identity(
        val firstName: String, val lastName: String, val documents: List<IdentityDocument>,
        val emails: List<String>, val phones: List<String>, val address: String, override val notes: String,
    ) : EntryContent()
    data class Wifi(
        val ssid: String, val security: String, val password: String, val hidden: Boolean, override val notes: String,
    ) : EntryContent()
    data class License(
        val product: String, val licenseKey: String, val holder: String, val email: String, val version: String,
        val purchased: String?, val expires: String?, override val notes: String,
    ) : EntryContent()
    data class SshKey(
        val privateKey: String, val passphrase: String, val publicKey: String, val fingerprint: String,
        val algorithm: String, val user: String, val hosts: List<String>, override val notes: String,
    ) : EntryContent()

    final override fun toString(): String = "EntryContent(<redacted>)"
}

/** A labelled value for read-only display; [secret] values stay hidden until revealed. */
class DisplayRow(val label: String, val value: String, val secret: Boolean = false, val multiline: Boolean = false)

val EntryContent.kindName: String
    get() = when (this) {
        is EntryContent.Login -> "login"
        is EntryContent.Note -> "note"
        is EntryContent.Custom -> "custom"
        is EntryContent.Templated -> template
        is EntryContent.Card -> "card"
        is EntryContent.Totp -> "totp"
        is EntryContent.Identity -> "identity"
        is EntryContent.Wifi -> "wifi"
        is EntryContent.License -> "license"
        is EntryContent.SshKey -> "ssh-key"
    }

/** Fields to show in the detail screen, in contract order. Notes are shown by the screen itself. */
fun EntryContent.displayRows(): List<DisplayRow> = when (this) {
    is EntryContent.Login -> listOf(
        DisplayRow("Usuario", username), DisplayRow("Contraseña", password, secret = true),
    ) + urls.map { DisplayRow("Sitio web", it) }
    is EntryContent.Note -> emptyList()
    // Rows from the template: its label, concealment and order; only fields with a value.
    is EntryContent.Templated -> {
        val template = TemplateRules.library.template(this.template)
        val declared = template?.fields.orEmpty().filter { it.id != "notes" }.flatMap { field ->
            list(field.id).filter { it.isNotEmpty() }.map { value ->
                DisplayRow(TemplateRules.label(field), TemplateRules.display(field, value), secret = field.concealed, multiline = field.multiline)
            }
        }
        val unknown = values.filterKeys { id -> id != "notes" && template?.field(id) == null }.flatMap { (id, texts) ->
            texts.filter { it.isNotEmpty() }.map { DisplayRow(id, it, secret = false, multiline = false) }
        }
        declared + unknown + custom.filter { it.value.isNotEmpty() }
            .map { DisplayRow(it.key, it.value, secret = it.concealed, multiline = it.multiline) }
    }
    // The editor offers every field of the template; the detail shows only those with a value.
    is EntryContent.Custom -> records.filter { it.value.isNotEmpty() }
        .map { DisplayRow(it.key, it.value, secret = it.concealed, multiline = it.multiline) }
    is EntryContent.Card -> listOfNotNull(
        DisplayRow("Titular", holder), DisplayRow("Número", number, secret = true),
        if (expiryMonth != null || expiryYear != null) DisplayRow("Caducidad", "${expiryMonth ?: "—"}/${expiryYear ?: "—"}") else null,
        DisplayRow("CVV", cvv, secret = true), DisplayRow("PIN", pin, secret = true),
    )
    is EntryContent.Totp -> emptyList()
    is EntryContent.Identity -> listOf(DisplayRow("Nombre", firstName), DisplayRow("Apellidos", lastName)) +
        documents.flatMap {
            listOf(DisplayRow("Documento: " + it.documentType, it.number, secret = true)) +
                listOfNotNull(
                    it.country.takeIf { c -> c.isNotEmpty() }?.let { c -> DisplayRow("País del documento", c) },
                    it.expires?.takeIf { e -> e.isNotEmpty() }?.let { e -> DisplayRow("Caduca", e) },
                )
        } + emails.map { DisplayRow("Correo", it) } + phones.map { DisplayRow("Teléfono", it) } +
        listOf(DisplayRow("Dirección", address, multiline = true))
    is EntryContent.Wifi -> listOf(
        DisplayRow("Red (SSID)", ssid), DisplayRow("Seguridad", security.uppercase()),
        DisplayRow("Contraseña", password, secret = true), DisplayRow("Red oculta", if (hidden) "Sí" else "No"),
    )
    is EntryContent.License -> listOfNotNull(
        DisplayRow("Producto", product), DisplayRow("Clave de licencia", licenseKey, secret = true),
        DisplayRow("Titular", holder), DisplayRow("Correo", email), DisplayRow("Versión", version),
        purchased?.takeIf { it.isNotEmpty() }?.let { DisplayRow("Comprada", it) },
        expires?.takeIf { it.isNotEmpty() }?.let { DisplayRow("Caduca", it) },
    )
    is EntryContent.SshKey -> listOfNotNull(
        DisplayRow("Clave privada", privateKey, secret = true, multiline = true),
        DisplayRow("Frase de paso", passphrase, secret = true),
        DisplayRow("Clave pública", publicKey, multiline = true), DisplayRow("Huella", fingerprint),
        DisplayRow("Algoritmo", algorithm), DisplayRow("Usuario", user),
    ) + hosts.map { DisplayRow("Servidor", it) }
}

/**
 * Pure-Kotlin codec between the content envelope `{kind, schemaVersion, fields}` and [EntryContent].
 * Mirrors Desktop: every field must be present, unknown fields and unknown kinds are rejected
 * (null from [decode]) so the entry stays read-only instead of being saved truncated.
 */
