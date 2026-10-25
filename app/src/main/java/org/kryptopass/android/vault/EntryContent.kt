package org.kryptopass.android.vault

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

/** Content of every kind in Sync format v1 (formato-de-elementos-v1.md). Never log it. */
sealed class EntryContent {
    abstract val notes: String

    /** [history] is managed by Desktop: preserved as an opaque subtree and never edited here. */
    data class Login(
        val username: String, val password: String, override val notes: String, val urls: List<String>,
        val totp: TotpConfig?, val history: JsonObject,
    ) : EntryContent()

    data class Note(val value: String, override val notes: String) : EntryContent()
    data class Custom(val records: List<CustomRecord>, override val notes: String) : EntryContent()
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
        is EntryContent.Card -> "card"
        is EntryContent.Totp -> "totp"
        is EntryContent.Identity -> "identity"
        is EntryContent.Wifi -> "wifi"
        is EntryContent.License -> "license"
        is EntryContent.SshKey -> "ssh-key"
    }

fun TotpConfig.displayRows(prefix: String = ""): List<DisplayRow> = listOfNotNull(
    DisplayRow(prefix + "Secreto TOTP", secret, secret = true),
    DisplayRow(prefix + "Algoritmo", algorithm.uppercase()),
    DisplayRow(prefix + "Dígitos", digits.toString()),
    DisplayRow(prefix + "Periodo (s)", period.toString()),
    issuer?.takeIf { it.isNotEmpty() }?.let { DisplayRow(prefix + "Emisor", it) },
    account?.takeIf { it.isNotEmpty() }?.let { DisplayRow(prefix + "Cuenta", it) },
)

/** Fields to show in the detail screen, in contract order. Notes are shown by the screen itself. */
fun EntryContent.displayRows(): List<DisplayRow> = when (this) {
    is EntryContent.Login -> listOf(
        DisplayRow("Usuario", username), DisplayRow("Contraseña", password, secret = true),
    ) + urls.map { DisplayRow("Sitio web", it) } + (totp?.displayRows().orEmpty())
    is EntryContent.Note -> emptyList()
    is EntryContent.Custom -> records.map { DisplayRow(it.key, it.value, secret = it.concealed, multiline = it.multiline) }
    is EntryContent.Card -> listOfNotNull(
        DisplayRow("Titular", holder), DisplayRow("Número", number, secret = true),
        if (expiryMonth != null || expiryYear != null) DisplayRow("Caducidad", "${expiryMonth ?: "—"}/${expiryYear ?: "—"}") else null,
        DisplayRow("CVV", cvv, secret = true), DisplayRow("PIN", pin, secret = true),
    )
    is EntryContent.Totp -> config.displayRows()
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
object EntryContentCodec {
    private const val SCHEMA_VERSION = 1L
    private val SECURITY = setOf("open", "wep", "wpa", "wpa3")
    private val TOTP_ALGORITHMS = setOf("sha1", "sha256", "sha512")
    private val INTEGER = Regex("0|[1-9][0-9]{0,17}")

    /** The decoded content, or null when kind, version or shape is not exactly understood. */
    fun decode(envelope: JsonValue): EntryContent? = try {
        val root = envelope as? JsonObject
        if (root == null || root.fields.keys != setOf("kind", "schemaVersion", "fields")) null
        else {
            val version = root.fields.getValue("schemaVersion") as? JsonNumber
            val fields = root.fields.getValue("fields") as? JsonObject
            val kind = (root.fields.getValue("kind") as? JsonString)?.value
            if (version?.raw != SCHEMA_VERSION.toString() || fields == null || kind == null) null
            else decodeFields(kind, Fields(fields))
        }
    } catch (_: Exception) {
        null
    }

    fun encode(content: EntryContent): JsonObject = obj(
        "kind" to JsonString(content.kindName),
        "schemaVersion" to JsonNumber("1"),
        "fields" to when (content) {
            is EntryContent.Login -> obj(
                "username" to str(content.username), "password" to str(content.password),
                "urls" to strings(content.urls),
                "totp" to (content.totp?.let(::totpJson) ?: JsonNull),
                "history" to content.history, "notes" to str(content.notes),
            )
            is EntryContent.Note -> obj("value" to str(content.value), "notes" to str(content.notes))
            is EntryContent.Custom -> obj(
                "records" to JsonArray(content.records.map {
                    obj("id" to str(it.id), "key" to str(it.key), "value" to str(it.value),
                        "multiline" to JsonBool(it.multiline), "concealed" to JsonBool(it.concealed))
                }),
                "notes" to str(content.notes),
            )
            is EntryContent.Card -> obj(
                "holder" to str(content.holder), "number" to str(content.number),
                "expiryMonth" to num(content.expiryMonth), "expiryYear" to num(content.expiryYear),
                "cvv" to str(content.cvv), "pin" to str(content.pin), "notes" to str(content.notes),
            )
            is EntryContent.Totp -> obj("config" to totpJson(content.config), "notes" to str(content.notes))
            is EntryContent.Identity -> obj(
                "firstName" to str(content.firstName), "lastName" to str(content.lastName),
                "documents" to JsonArray(content.documents.map {
                    obj("id" to str(it.id), "documentType" to str(it.documentType), "number" to str(it.number),
                        "country" to str(it.country), "expires" to (it.expires?.let(::str) ?: JsonNull))
                }),
                "emails" to strings(content.emails), "phones" to strings(content.phones),
                "address" to str(content.address), "notes" to str(content.notes),
            )
            is EntryContent.Wifi -> obj(
                "ssid" to str(content.ssid), "security" to str(content.security), "password" to str(content.password),
                "hidden" to JsonBool(content.hidden), "notes" to str(content.notes),
            )
            is EntryContent.License -> obj(
                "product" to str(content.product), "licenseKey" to str(content.licenseKey),
                "holder" to str(content.holder), "email" to str(content.email), "version" to str(content.version),
                "purchased" to (content.purchased?.let(::str) ?: JsonNull),
                "expires" to (content.expires?.let(::str) ?: JsonNull), "notes" to str(content.notes),
            )
            is EntryContent.SshKey -> obj(
                "privateKey" to str(content.privateKey), "passphrase" to str(content.passphrase),
                "publicKey" to str(content.publicKey), "fingerprint" to str(content.fingerprint),
                "algorithm" to str(content.algorithm), "user" to str(content.user),
                "hosts" to strings(content.hosts), "notes" to str(content.notes),
            )
        },
    )

    private fun decodeFields(kind: String, f: Fields): EntryContent? = when (kind) {
        "login" -> f.exact("username", "password", "notes", "urls", "totp", "history") {
            val totp = f.value("totp").let { if (it === JsonNull) null else totp(it) }
            val history = f.value("history") as? JsonObject
            require(history != null)
            EntryContent.Login(f.string("username"), f.string("password"), f.string("notes"), f.strings("urls"), totp, history)
        }
        "note" -> f.exact("value", "notes") { EntryContent.Note(f.string("value"), f.string("notes")) }
        "custom" -> f.exact("records", "notes") {
            EntryContent.Custom(f.objects("records").map { r ->
                val g = Fields(r)
                g.exact("id", "key", "value", "multiline", "concealed") {
                    CustomRecord(g.string("id"), g.string("key"), g.string("value"), g.bool("multiline"), g.bool("concealed"))
                } ?: throw IllegalArgumentException()
            }, f.string("notes"))
        }
        "card" -> f.exact("holder", "number", "expiryMonth", "expiryYear", "cvv", "pin", "notes") {
            val month = f.optInt("expiryMonth")
            require(month == null || month in 1..12)
            EntryContent.Card(f.string("holder"), f.string("number"), month, f.optInt("expiryYear"),
                f.string("cvv"), f.string("pin"), f.string("notes"))
        }
        "totp" -> f.exact("config", "notes") { EntryContent.Totp(totp(f.value("config")), f.string("notes")) }
        "identity" -> f.exact("firstName", "lastName", "documents", "emails", "phones", "address", "notes") {
            EntryContent.Identity(f.string("firstName"), f.string("lastName"), f.objects("documents").map { d ->
                val g = Fields(d)
                g.exact("id", "documentType", "number", "country", "expires") {
                    IdentityDocument(g.string("id"), g.string("documentType"), g.string("number"),
                        g.string("country"), g.optString("expires"))
                } ?: throw IllegalArgumentException()
            }, f.strings("emails"), f.strings("phones"), f.string("address"), f.string("notes"))
        }
        "wifi" -> f.exact("ssid", "security", "password", "hidden", "notes") {
            val security = f.string("security")
            require(security in SECURITY)
            EntryContent.Wifi(f.string("ssid"), security, f.string("password"), f.bool("hidden"), f.string("notes"))
        }
        "license" -> f.exact("product", "licenseKey", "holder", "email", "version", "purchased", "expires", "notes") {
            EntryContent.License(f.string("product"), f.string("licenseKey"), f.string("holder"), f.string("email"),
                f.string("version"), f.optString("purchased"), f.optString("expires"), f.string("notes"))
        }
        "ssh-key" -> f.exact("privateKey", "passphrase", "publicKey", "fingerprint", "algorithm", "user", "hosts", "notes") {
            EntryContent.SshKey(f.string("privateKey"), f.string("passphrase"), f.string("publicKey"),
                f.string("fingerprint"), f.string("algorithm"), f.string("user"), f.strings("hosts"), f.string("notes"))
        }
        else -> null
    }

    private fun totp(value: JsonValue): TotpConfig {
        val f = Fields(value as? JsonObject ?: throw IllegalArgumentException())
        return f.exact("secret", "algorithm", "digits", "period", "issuer", "account", "originalLabel", "extensions") {
            val algorithm = f.string("algorithm")
            require(algorithm in TOTP_ALGORITHMS)
            val extensions = f.value("extensions") as? JsonArray
            require(extensions != null)
            TotpConfig(f.string("secret"), algorithm, f.int("digits"), f.int("period"),
                f.optString("issuer"), f.optString("account"), f.optString("originalLabel"), extensions)
        } ?: throw IllegalArgumentException()
    }

    private fun totpJson(c: TotpConfig) = obj(
        "secret" to str(c.secret), "algorithm" to str(c.algorithm), "digits" to JsonNumber(c.digits.toString()),
        "period" to JsonNumber(c.period.toString()), "issuer" to (c.issuer?.let(::str) ?: JsonNull),
        "account" to (c.account?.let(::str) ?: JsonNull), "originalLabel" to (c.originalLabel?.let(::str) ?: JsonNull),
        "extensions" to c.extensions,
    )

    private fun obj(vararg pairs: Pair<String, JsonValue>) = JsonObject(linkedMapOf(*pairs))
    private fun str(v: String) = JsonString(v)
    private fun strings(v: List<String>) = JsonArray(v.map(::str))
    private fun num(v: Long?) = v?.let { JsonNumber(it.toString()) } ?: JsonNull

    /** Typed access to one `fields` object; every accessor throws on a wrong type. */
    private class Fields(private val obj: JsonObject) {
        fun value(name: String): JsonValue = obj.fields[name] ?: throw IllegalArgumentException()
        fun string(name: String) = (value(name) as? JsonString)?.value ?: throw IllegalArgumentException()
        fun optString(name: String) = when (val v = value(name)) {
            JsonNull -> null
            is JsonString -> v.value
            else -> throw IllegalArgumentException()
        }
        fun bool(name: String) = (value(name) as? JsonBool)?.value ?: throw IllegalArgumentException()
        fun int(name: String): Long = intOf(value(name))
        fun optInt(name: String): Long? = value(name).let { if (it === JsonNull) null else intOf(it) }
        fun strings(name: String) = (value(name) as? JsonArray)?.items?.map {
            (it as? JsonString)?.value ?: throw IllegalArgumentException()
        } ?: throw IllegalArgumentException()
        fun objects(name: String) = (value(name) as? JsonArray)?.items?.map {
            it as? JsonObject ?: throw IllegalArgumentException()
        } ?: throw IllegalArgumentException()

        /** Runs [build] only when the keys are exactly [names]; otherwise the content is unsupported. */
        fun <T> exact(vararg names: String, build: () -> T): T? =
            if (obj.fields.keys == names.toSet()) build() else null

        private fun intOf(v: JsonValue): Long {
            val raw = (v as? JsonNumber)?.raw ?: throw IllegalArgumentException()
            require(INTEGER.matches(raw))
            return raw.toLong()
        }
    }
}
