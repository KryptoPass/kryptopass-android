package org.kryptopass.android.ui

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import org.kryptopass.android.R

enum class Page(@StringRes val title: Int) {
    VAULT(R.string.vault), ENTRY_DETAIL(R.string.entry_detail), ENTRY_EDITOR(R.string.edit_entry),
    TYPE_PICKER(R.string.new_entry), FOLDERS(R.string.folders), FOLDER_EDITOR(R.string.edit_folder),
    MOVE_ENTRY(R.string.move_entry), MOVE_FOLDER(R.string.move_folder), RECIPIENTS(R.string.recipients),
    APPEARANCE(R.string.appearance), PASSWORD_GENERATOR(R.string.password_generator),
    KEY_LIST(R.string.keys), KEY_DETAIL(R.string.key_detail), KEY_OPERATION(R.string.key_operation),
    KEY_IMPORT(R.string.import_key),
    SYNC_PROGRESS(R.string.sync_progress),
    SYNTHETIC_KEY_IMPORT(R.string.import_key),
    CONTACTS(R.string.contacts), CONTACT_EDITOR(R.string.edit_contact), CONTACT_LINK(R.string.link_contact),
    IMPORT(R.string.import_proton), IMPORT_REVIEW(R.string.review_import), BACKUP(R.string.create_backup),
    RESTORE(R.string.restore_backup), RESTORE_REVIEW(R.string.review_restore),
    BROWSER(R.string.browser), BROWSER_PAIRING(R.string.browser_pairing), BROWSER_ACCESS(R.string.browser_access),
    HISTORY(R.string.history), VERSION_DETAIL(R.string.version_detail), ACTIVITY(R.string.activity),
    QR(R.string.qr_code), FILE_PICKER(R.string.choose_file), ONLINE(R.string.online_services),
    TOOLS(R.string.tools), SETTINGS(R.string.settings), SHORTCUTS(R.string.shortcuts), ABOUT(R.string.about),
    LOCKED(R.string.locked), ERROR(R.string.error_title), EMPTY(R.string.empty_title),
    DEVICES(R.string.devices),
    DEVICE_DETAIL(R.string.device_details), DEVICE_DIAGNOSTICS(R.string.device_diagnostics),
    SAS_PREVIEW(R.string.sas_preview),
}

data class UiRoute(
    val page: Page, val reference: String = "", val context: String = "",
    val editorKey: String? = null, val selectionKey: Int? = null,
    val linkToEditorKey: String? = null, val linkToEntryId: String? = null, val token: Int = 0,
)

enum class EntryKind(
    @StringRes val title: Int,
    val icon: ImageVector,
    val brandColor: Color,
    val description: String,
) {
    LOGIN(R.string.kind_login, Icons.Outlined.AccountCircle, Color(0xFF3B82F6), "Usuario, contraseña y sitios web"),
    NOTE(R.string.kind_note, Icons.Outlined.Description, Color(0xFFF59E0B), "Texto enriquecido y notas con Markdown"),
    CARD(R.string.kind_card, Icons.Outlined.CreditCard, Color(0xFF10B981), "Crédito, débito, CVV y código PIN"),
    TOTP(R.string.kind_totp, Icons.Outlined.Timer, Color(0xFF8B5CF6), "Generador de códigos temporales de 2 factores (2FA)"),
    IDENTITY(R.string.kind_identity, Icons.Outlined.Badge, Color(0xFF06B6D4), "DNI, pasaporte, dirección y datos personales"),
    WIFI(R.string.kind_wifi, Icons.Outlined.Wifi, Color(0xFF6366F1), "Nombre SSID, clave de seguridad y cifrado"),
    SSH(R.string.kind_ssh, Icons.Outlined.Terminal, Color(0xFF14B8A6), "Claves públicas, privadas y host de servidor"),
    LICENSE(R.string.kind_license, Icons.AutoMirrored.Outlined.ReceiptLong, Color(0xFFF97316), "Claves de activación y datos de licencia"),
    CUSTOM(R.string.kind_custom, Icons.AutoMirrored.Outlined.ViewList, Color(0xFF64748B), "Campos flexibles adaptados a tu necesidad"),
}

data class PreviewField(@StringRes val label: Int, val value: String = "", val secret: Boolean = false, val multiline: Boolean = false, val customLabel: String? = null)
data class PreviewEntry(val id: String, val title: String, val kind: EntryKind, val folder: String, val favorite: Boolean = false, val trashed: Boolean = false, val presentation: EntryPresentation? = null)
data class PreviewFolder(val id: String, val name: String, val parent: String = "", val color: Long = 0xFF3DAEE9L)
data class PreviewKey(
    val id: String,
    val name: String,
    val email: String,
    val privateKey: Boolean,
    val fingerprint: String,
    val algorithm: String = "Ed25519",
    val expiry: String? = null,
    val isOwn: Boolean = true,
)

enum class DeviceType {
    DESKTOP_LINUX,
    DESKTOP_WINDOWS,
    DESKTOP_MAC,
    ANDROID,
    BROWSER,
}

data class PreviewDevice(
    val id: String,
    val name: String,
    val type: DeviceType,
    val isTrusted: Boolean = true,
    val connectionStatus: org.kryptopass.devicecore.DeviceConnectionStatus = org.kryptopass.devicecore.DeviceConnectionStatus.DISCONNECTED,
    val lastConnectedText: String = "Hoy, 11:42",
    val fingerprint: String = "A10B 2C30 D4E5 F607 8910 ABCD 1122 3344",
    val ipAddress: String = "192.168.1.100",
    val connectionPath: String = "",
    val connectionFamily: String = "",
    val rawDeviceId: org.kryptopass.devicecore.DeviceId? = null,
)

// Presentation fixtures only. No repository, native bridge, device data or persistence is used.
class PreviewUiState(includeFixtures: Boolean = true) {
    val drafts = mutableStateMapOf<String, EntryDraftUi>()
    val appearancePicks = mutableStateMapOf<Int, AppearancePickerUi>()
    var nextRouteId = 1
    var nextEntryId = 100
    val devices = mutableStateListOf(
        PreviewDevice(
            id = "desktop-linux-main",
            name = "KryptoPass Desktop",
            type = DeviceType.DESKTOP_LINUX,
            isTrusted = true,
            connectionStatus = org.kryptopass.devicecore.DeviceConnectionStatus.CONNECTED,
            lastConnectedText = "Conectado ahora",
            fingerprint = "E4F5 A10B 2C30 D4E5 8910 ABCD 1122 3344 5566 7788",
            ipAddress = "Red local",
        ),
        PreviewDevice(
            id = "samsung-phone-trusted",
            name = "Samsung Galaxy",
            type = DeviceType.ANDROID,
            isTrusted = true,
            connectionStatus = org.kryptopass.devicecore.DeviceConnectionStatus.DISCONNECTED,
            lastConnectedText = "Última vez: ayer a las 18:30",
            fingerprint = "B20C 3D40 E5F6 A708 9120 BCDE 2233 4455 6677 8899",
            ipAddress = "Red local",
        ),
    )
    val entries = mutableStateListOf(
        PreviewEntry(
            "mail", "Correo personal", EntryKind.LOGIN, "personal", true,
            presentation = EntryPresentation(
                fields = previewFields(EntryKind.LOGIN),
                appearance = EntryAppearance(icon = "kp-google", image = "kp-google", favicon = "https://www.google.com/favicon.ico", color = 0xff3daee9L),
                recipients = listOf("ana")
            )
        ),
        PreviewEntry("note", "Ideas para este mes", EntryKind.NOTE, "personal", true),
        PreviewEntry("card", "Tarjeta de ejemplo", EntryKind.CARD, "finance"),
        PreviewEntry("totp", "Autenticador de ejemplo", EntryKind.TOTP, "work"),
        PreviewEntry("identity", "Identidad de Ana", EntryKind.IDENTITY, "personal"),
        PreviewEntry("wifi", "Wi-Fi de casa", EntryKind.WIFI, "personal"),
        PreviewEntry("license", "Licencia de diseño", EntryKind.LICENSE, "work"),
        PreviewEntry("ssh", "Servidor de pruebas", EntryKind.SSH, "projects"),
        PreviewEntry("custom", "Datos de proyecto", EntryKind.CUSTOM, "projects"),
        PreviewEntry("old", "Nota antigua", EntryKind.NOTE, "personal", trashed = true),
    )
    val folders = mutableStateListOf(
        PreviewFolder("personal", "Personal", color = 0xFF3DAEE9L),
        PreviewFolder("finance", "Finanzas", "personal", color = 0xFF27AE60L),
        PreviewFolder("work", "Trabajo", color = 0xFF9B59B6L),
        PreviewFolder("projects", "Proyectos", "work", color = 0xFFF67400L),
    )
    val selectedKeys = mutableStateListOf("ana")
    var scope by mutableStateOf("all")
    var selectedFile by mutableStateOf("")
    var selectedFolder by mutableStateOf("personal")
    var selectedAppearance by mutableStateOf("shield")
    var selectedColor by mutableLongStateOf(0xff3daee9L)
    val folderDrafts = mutableStateMapOf<String, String>()
    var dirty by mutableStateOf(false)
    var theme by mutableIntStateOf(0)
    var dynamicColors by mutableStateOf(true)

    init {
        if (!includeFixtures) {
            entries.clear()
            folders.clear()
            devices.clear()
            selectedKeys.clear()
            selectedFolder = ""
        }
    }
}

/**
 * Badge look. The string fields drive the demo; real entries set [themeIcon] from a synced theme
 * name and [picture] from a synced image, both resolved without network access.
 */
data class EntryAppearance(
    val icon: String = "",
    val color: Long? = null,
    val image: String = "",
    val favicon: String = "",
    val themeIcon: ImageVector? = null,
    val picture: androidx.compose.ui.graphics.ImageBitmap? = null,
)
data class ExtraFieldUi(val id: Int, val values: List<String>)
data class TextRowUi(val id: Int, val value: String)
data class EntryPresentation(
    val fields: List<PreviewField>, val notes: String = "",
    val extraFields: List<ExtraFieldUi> = emptyList(),
    val lists: Map<Int, List<TextRowUi>> = emptyMap(),
    val appearance: EntryAppearance = EntryAppearance(),
    val recipients: List<String> = listOf("ana"), val relatedEntry: String = "",
    val customHidden: Boolean = true, val customMultiline: Boolean = false,
    val hiddenNetwork: Boolean = false, val sourceFile: String = "",
)

fun repeatableLabels(kind: EntryKind): List<Int> = when (kind) {
    EntryKind.LOGIN -> listOf(R.string.websites)
    EntryKind.IDENTITY -> listOf(R.string.email, R.string.phone)
    EntryKind.SSH -> listOf(R.string.hosts)
    else -> emptyList()
}

fun initialPresentation(kind: EntryKind, existing: Boolean): EntryPresentation {
    val fields = previewFields(kind).map { if (existing) it else it.copy(value = "") }
    return EntryPresentation(fields = fields, lists = repeatableLabels(kind).associateWith { label ->
        fields.first { it.label == label }.value.split("\n").mapIndexed { index, text -> TextRowUi(index, text) }
    })
}

class EntryDraftUi(val kind: EntryKind, entry: PreviewEntry?, initialFolder: String = "") {
    private val baseline = entry?.presentation ?: initialPresentation(kind, entry != null)
    private val originalTitle = entry?.title.orEmpty()
    private val originalFolder = entry?.folder ?: initialFolder
    private val originalFavorite = entry?.favorite ?: false
    var title by mutableStateOf(originalTitle)
    var folder by mutableStateOf(originalFolder)
    var favorite by mutableStateOf(originalFavorite)
    val values = mutableStateListOf<String>().apply { addAll(baseline.fields.map { it.value }) }
    var notes by mutableStateOf(baseline.notes)
    val extraRows = mutableStateListOf<ExtraFieldUi>().apply { addAll(baseline.extraFields) }
    val lists = mutableStateMapOf<Int, List<TextRowUi>>().apply { putAll(baseline.lists) }
    var appearance by mutableStateOf(baseline.appearance)
    val recipients = mutableStateListOf<String>().apply { addAll(baseline.recipients) }
    var relatedEntry by mutableStateOf(baseline.relatedEntry)
    var customHidden by mutableStateOf(baseline.customHidden)
    var customMultiline by mutableStateOf(baseline.customMultiline)
    var hiddenNetwork by mutableStateOf(baseline.hiddenNetwork)
    var sourceFile by mutableStateOf(baseline.sourceFile)
    var nextRow = (baseline.extraFields.map { it.id } + baseline.lists.values.flatten().map { it.id }).maxOrNull()?.plus(1) ?: 1

    fun snapshot(): EntryPresentation = EntryPresentation(
        fields = baseline.fields.mapIndexed { index, field ->
            field.copy(value = lists[field.label]?.joinToString("\n") { it.value } ?: values[index])
        }, notes = notes, extraFields = extraRows.toList(), lists = lists.toMap(),
        appearance = appearance, recipients = recipients.toList(), relatedEntry = relatedEntry,
        customHidden = customHidden, customMultiline = customMultiline,
        hiddenNetwork = hiddenNetwork, sourceFile = sourceFile,
    )
    val dirty: Boolean get() = title != originalTitle || folder != originalFolder || favorite != originalFavorite || snapshot() != baseline
}

class AppearancePickerUi(initial: EntryAppearance) {
    var appearance by mutableStateOf(initial)
}

fun PreviewUiState.editorDraft(route: UiRoute): EntryDraftUi {
    val entry = entries.find { it.id == route.reference }
    val kind = entry?.kind ?: EntryKind.entries.firstOrNull { it.name.equals(route.context, true) } ?: EntryKind.LOGIN
    return drafts.getOrPut(route.editorKey ?: "direct-${route.reference}-${kind.name}") {
        EntryDraftUi(kind, entry, scope.takeIf { id -> folders.any { it.id == id } }.orEmpty())
    }
}

fun UiRoute.draftKey(kind: EntryKind) = editorKey ?: "direct-$reference-${kind.name}"

val previewKeys = listOf(
    PreviewKey(
        "ana", "Ana Martínez", "ana@example.test", true,
        "A10B 2C30 D4E5 F607 8910 ABCD 1122 3344 5566 7788",
        algorithm = "Ed25519", expiry = null, isOwn = true,
    ),
    PreviewKey(
        "work", "Equipo de trabajo", "equipo@example.test", false,
        "B20C 3D40 E5F6 A708 9120 BCDE 2233 4455 6677 8899",
        algorithm = "RSA 4096", expiry = "16 oct 2028", isOwn = false,
    ),
    PreviewKey(
        "recovery", "Clave de recuperación", "respaldo@example.test", true,
        "C30D 4E50 F6A7 B809 1230 CDEF 3344 5566 7788 9900",
        algorithm = "Ed25519", expiry = "16 oct 2029", isOwn = true,
    ),
)

fun previewFields(kind: EntryKind): List<PreviewField> = when (kind) {
    EntryKind.LOGIN -> listOf(PreviewField(R.string.username, "ana@example.test"), PreviewField(R.string.password, "solo-demostracion", true), PreviewField(R.string.websites, "https://correo.example.test\nhttps://cuenta.example.test", multiline = true), PreviewField(R.string.totp_seed, "JBSWY3DPEHPK3PXP", true))
    EntryKind.NOTE -> listOf(PreviewField(R.string.content, "# Ideas para este mes\n\nUn lugar para guardar lo importante.\n\n- Preparar el viaje\n- Organizar los documentos\n\n**Recordatorio:** todo aquí es de ejemplo.", multiline = true), PreviewField(R.string.extra_notes, "Revisar el viernes.", multiline = true))
    EntryKind.CUSTOM -> listOf(PreviewField(R.string.field_name, "Entorno"), PreviewField(R.string.field_value, "Desarrollo"), PreviewField(R.string.field_name, "Token de ejemplo"), PreviewField(R.string.field_value, "demo_token_sin_valor", true))
    EntryKind.CARD -> listOf(PreviewField(R.string.card_holder, "ANA EJEMPLO"), PreviewField(R.string.card_number, "0000 0000 0000 0000", true), PreviewField(R.string.expiry_month, "12"), PreviewField(R.string.expiry_year, "2030"), PreviewField(R.string.cvv, "000", true), PreviewField(R.string.pin, "0000", true))
    EntryKind.TOTP -> listOf(PreviewField(R.string.totp_seed, "JBSWY3DPEHPK3PXP", true), PreviewField(R.string.issuer, "Servicio de ejemplo"), PreviewField(R.string.username, "ana@example.test"), PreviewField(R.string.algorithm, "SHA-1"), PreviewField(R.string.digits, "6"), PreviewField(R.string.period, "30"))
    EntryKind.IDENTITY -> listOf(PreviewField(R.string.first_name, "Ana"), PreviewField(R.string.last_name, "Ejemplo"), PreviewField(R.string.document_type, "Documento de ejemplo"), PreviewField(R.string.document_number, "DEMO-0000"), PreviewField(R.string.country, "Venezuela"), PreviewField(R.string.expiry_date, "2030-12-31"), PreviewField(R.string.email, "ana@example.test"), PreviewField(R.string.phone, "+00 000 0000000"), PreviewField(R.string.address, "Dirección de ejemplo", multiline = true))
    EntryKind.WIFI -> listOf(PreviewField(R.string.ssid, "Casa de ejemplo"), PreviewField(R.string.security, "WPA / WPA2"), PreviewField(R.string.password, "wifi-de-demostracion", true))
    EntryKind.LICENSE -> listOf(PreviewField(R.string.product, "Aplicación de ejemplo"), PreviewField(R.string.license_key, "DEMO-0000-1111-2222", true), PreviewField(R.string.card_holder, "Ana Ejemplo"), PreviewField(R.string.email, "ana@example.test"), PreviewField(R.string.version, "1.0"), PreviewField(R.string.purchase_date, "2026-10-01"), PreviewField(R.string.expiry_date, "2030-10-01"))
    EntryKind.SSH -> listOf(PreviewField(R.string.private_key, "-----BEGIN OPENSSH PRIVATE KEY-----\nEJEMPLO SIN MATERIAL CRIPTOGRÁFICO\n-----END OPENSSH PRIVATE KEY-----", true, true), PreviewField(R.string.passphrase, "", true), PreviewField(R.string.algorithm, "Ed25519"), PreviewField(R.string.fingerprint, "SHA256:huella-de-demostracion"), PreviewField(R.string.public_key, "ssh-ed25519 EJEMPLO-SIN-VALOR", multiline = true), PreviewField(R.string.username, "demo"), PreviewField(R.string.hosts, "servidor.example.test", multiline = true))
}

enum class KeyAction(@StringRes val title: Int, val destructive: Boolean = false) {
    CREATE(R.string.create_key), IMPORT(R.string.import_key), EXPORT_PUBLIC(R.string.export_public), COPY_PUBLIC(R.string.copy_public),
    BACKUP_PRIVATE(R.string.backup_private), PASSPHRASE(R.string.change_passphrase), EXPIRY(R.string.change_expiry),
    ADD_IDENTITY(R.string.add_identity), PRIMARY_IDENTITY(R.string.primary_identity), REVOKE_IDENTITY(R.string.revoke_identity, true),
    ADD_SUBKEY(R.string.add_subkey), REVOKE_SUBKEY(R.string.revoke_subkey, true), REVOCATION_CERTIFICATE(R.string.revocation_certificate),
    REVOKE_KEY(R.string.revoke_key, true), CERTIFY(R.string.certify_identity), FETCH(R.string.fetch_key), DELETE(R.string.delete_key, true),
}
