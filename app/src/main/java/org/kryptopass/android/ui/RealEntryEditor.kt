@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.security.SecureRandom
import java.util.UUID
import org.kryptopass.android.R
import org.kryptopass.android.vault.CustomRecord
import org.kryptopass.android.vault.DraftCheck
import org.kryptopass.android.vault.EntryContent
import org.kryptopass.android.vault.EntryDraft
import org.kryptopass.android.vault.EntryDraftRules
import org.kryptopass.android.vault.IdentityDocument
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.LocalVaultEntryCodec
import org.kryptopass.android.vault.NormalizedIcon
import org.kryptopass.android.vault.VaultIcon

private val PASSWORD_ALPHABET =
    "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%^&*-_=+".toCharArray()

/**
 * Full-screen form to create or edit every supported entry kind. The draft keeps what the form does
 * not show (history, unchanged TOTP, folder, icon unless changed, favorite, trash, heads); Desktop
 * owns folders. Save stays disabled until [EntryDraftRules.check] passes; a rejected save keeps the draft.
 */
@Composable
internal fun RealEntryEditor(
    entry: LocalVaultEntry,
    busy: Boolean,
    error: String?,
    iconImages: Map<String, android.graphics.Bitmap>,
    onPickImage: (android.net.Uri, (String) -> Unit, (NormalizedIcon?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onSave: (LocalVaultEntry, ByteArray?) -> Unit,
) {
    val extended = LocalKryptoColors.current
    val gate = LocalUnlockGate.current
    val initial = remember(entry) { EntryDraft.from(entry) }
    var draft by remember(entry) { mutableStateOf(initial) }
    var icon by remember(entry) { mutableStateOf(entry.icon) }
    var pickedIcon by remember(entry) { mutableStateOf<NormalizedIcon?>(null) }
    var iconError by remember(entry) { mutableStateOf<String?>(null) }
    var chooseTheme by remember(entry) { mutableStateOf(false) }
    var confirmDiscard by remember(entry) { mutableStateOf(false) }
    val check = remember(draft) { EntryDraftRules.check(draft) }
    val dirty = draft.differsFrom(initial) || icon != entry.icon
    val isNew = entry.revision == 0L && entry.expectedSyncHeads.isEmpty()
    val isLogin = draft.kind == LocalEntryKind.LOGIN
    fun requestClose() { if (dirty && !busy) confirmDiscard = true else if (!busy) onDismiss() }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onPickImage(uri, { iconError = it }) { normalized ->
            if (normalized != null) {
                pickedIcon = normalized
                icon = VaultIcon.Image(normalized.sha256, LocalVaultEntryCodec.ICON_MEDIA_TYPE_PNG)
                iconError = null
            }
        }
    }
    val previewImages = pickedIcon?.let { iconImages + (it.sha256 to it.preview) } ?: iconImages
    val appearance = LocalVaultEntry(
        entry.id, 0, draft.title.ifBlank { "-" }, entry.kind,
        urls = if (isLogin) draft.urls.map(String::trim).filter(String::isNotEmpty) else emptyList(), icon = icon,
    ).badgeAppearance(previewImages)
    val iconLabel = when (val current = icon) {
        null, is VaultIcon.Favicon -> "Automático"
        is VaultIcon.Theme -> EntryThemeIcons.find { it.name == current.name.removeSuffix("-symbolic") }?.label ?: "Integrado"
        is VaultIcon.Image -> "Imagen"
        VaultIcon.Unsupported -> "No compatible"
    }

    Dialog(
        onDismissRequest = ::requestClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = ::requestClose, enabled = !busy) { Icon(Icons.Outlined.Close, "Cerrar") }
                    Text(
                        if (isNew) "Nuevo elemento" else "Editar elemento",
                        style = MaterialTheme.typography.titleLarge, color = extended.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy && check.valid && (dirty || isNew),
                        onClick = {
                            gate.requestUnlock("Desbloquea la bóveda para guardar") {
                                onSave(
                                    EntryDraftRules.apply(entry, draft, check, icon),
                                    pickedIcon?.takeIf { (icon as? VaultIcon.Image)?.sha256 == it.sha256 }?.png,
                                )
                            }
                        },
                    ) { Text(if (busy) "Guardando…" else "Guardar cifrado") }
                }
                Box(Modifier.weight(1f)) {
                    PageBody {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            EntryBadge(entry.kind.toEntryKind(), appearance = appearance, title = draft.title)
                            Column(Modifier.weight(1f)) {
                                Text(s(entry.kind.toEntryKind().title), style = MaterialTheme.typography.titleMedium, color = extended.textPrimary)
                                Text(iconLabel, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(enabled = !busy, onClick = { chooseTheme = true }) { Text("Icono integrado") }
                            TextButton(enabled = !busy, onClick = {
                                photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }) { Text("Foto") }
                            TextButton(enabled = !busy && icon != null, onClick = { icon = null; pickedIcon = null }) { Text("Automático") }
                        }
                        iconError?.let { ErrorText(it) }
                        FormField(PreviewField(R.string.title, customLabel = "Título"), draft.title,
                            { draft = draft.copy(title = it) }, enabled = !busy, error = check.errors["title"])
                        when (draft.kind) {
                            LocalEntryKind.LOGIN -> {
                                FormField(PreviewField(R.string.title, customLabel = "Usuario"), draft.username,
                                    { draft = draft.copy(username = it) }, enabled = !busy, error = check.errors["username"])
                                FormField(PreviewField(R.string.password, secret = true), draft.password,
                                    { draft = draft.copy(password = it) }, enabled = !busy, error = check.errors["password"])
                                TextButton(onClick = { draft = draft.copy(password = generatePassword()) }, enabled = !busy) {
                                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Generar contraseña")
                                }
                                SectionTitle("Código de un solo uso (TOTP)")
                                FormField(
                                    PreviewField(R.string.title, secret = true, customLabel = "Secreto o enlace otpauth://"),
                                    draft.totpInput, { draft = draft.copy(totpInput = it) },
                                    enabled = !busy, error = check.errors["totp"],
                                )
                                if (draft.totpInput.isNotEmpty()) TextButton(enabled = !busy, onClick = { draft = draft.copy(totpInput = "") }) {
                                    Text("Quitar TOTP")
                                }
                                SectionTitle("Sitios web")
                                draft.urls.forEachIndexed { index, url ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        FormField(PreviewField(R.string.websites, customLabel = "Sitio web"), url, { value ->
                                            draft = draft.copy(urls = draft.urls.toMutableList().also { it[index] = value })
                                        }, Modifier.weight(1f), enabled = !busy)
                                        HintIconButton("Quitar", Icons.Outlined.Close, enabled = !busy) {
                                            draft = draft.copy(urls = draft.urls.filterIndexed { i, _ -> i != index })
                                        }
                                    }
                                }
                                check.errors["urls"]?.let { ErrorText(it) }
                                TextButton(enabled = !busy && draft.urls.size < EntryDraft.MAX_URLS, onClick = { draft = draft.copy(urls = draft.urls + "") }) {
                                    Icon(Icons.Outlined.Add, null); Text("Agregar sitio web")
                                }
                            }
                            LocalEntryKind.NOTE -> {
                                MarkdownEditor("Contenido", draft.body, enabled = !busy) { draft = draft.copy(body = it) }
                                check.errors["body"]?.let { ErrorText(it) }
                            }
                            LocalEntryKind.CARD -> CardFields(draft, check, busy) { draft = it }
                            LocalEntryKind.TOTP -> TotpFields(draft, check, busy) { draft = it }
                            LocalEntryKind.IDENTITY -> IdentityFields(draft, check, busy) { draft = it }
                            LocalEntryKind.WIFI -> WifiFields(draft, check, busy) { draft = it }
                            LocalEntryKind.LICENSE -> LicenseFields(draft, check, busy) { draft = it }
                            LocalEntryKind.SSH_KEY -> SshFields(draft, check, busy) { draft = it }
                            LocalEntryKind.CUSTOM -> CustomFields(draft, check, busy) { draft = it }
                            LocalEntryKind.UNSUPPORTED -> InfoCard("Este tipo todavía no se puede editar en el teléfono.")
                        }
                        FormField(PreviewField(R.string.notes, multiline = true), draft.notes,
                            { draft = draft.copy(notes = it) }, enabled = !busy, error = check.errors["notes"])
                        check.errors["kind"]?.let { ErrorText(it) }
                        error?.let { ErrorText(it) }
                    }
                }
            }
        }
    }
    if (confirmDiscard) ConfirmDialog(
        "¿Descartar los cambios?", "Lo que escribiste no se ha guardado.", "Descartar",
        onDismiss = { confirmDiscard = false },
        onConfirm = { confirmDiscard = false; onDismiss() },
    )
    if (chooseTheme) AlertDialog(
        onDismissRequest = { chooseTheme = false },
        title = { Text("Icono integrado") },
        text = {
            LazyVerticalGrid(columns = GridCells.Adaptive(56.dp), modifier = Modifier.heightIn(max = 360.dp)) {
                items(EntryThemeIcons) { option ->
                    IconButton(onClick = {
                        icon = VaultIcon.Theme(themeNameForPicker(option.name))
                        pickedIcon = null
                        chooseTheme = false
                    }) { Icon(option.icon, contentDescription = option.label) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { chooseTheme = false }) { Text("Cerrar") } },
    )
}

@Composable
private fun CardFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    val card = draft.details as? EntryContent.Card ?: return
    SectionTitle("Tarjeta")
    FormField(PreviewField(R.string.title, customLabel = "Titular"), card.holder,
        { onDraft(draft.copy(details = card.copy(holder = it))) }, enabled = !busy, error = check.errors["holder"])
    FormField(PreviewField(R.string.title, secret = true, customLabel = "Número"), card.number,
        { onDraft(draft.copy(details = card.copy(number = it))) }, enabled = !busy, error = check.errors["number"])
    val month = card.expiryMonth ?: 0L
    val year = card.expiryYear ?: 0L
    FormField(PreviewField(R.string.title, customLabel = "Mes (1–12)"),
        if (month == 0L) "" else month.toString(),
        { onDraft(draft.copy(details = card.copy(expiryMonth = it.toLongOrNull() ?: 0L))) },
        enabled = !busy, error = check.errors["expiryMonth"])
    FormField(PreviewField(R.string.title, customLabel = "Año"),
        if (year == 0L) "" else year.toString(),
        { onDraft(draft.copy(details = card.copy(expiryYear = it.toLongOrNull() ?: 0L))) },
        enabled = !busy, error = check.errors["expiryYear"])
    FormField(PreviewField(R.string.title, secret = true, customLabel = "CVV"), card.cvv,
        { onDraft(draft.copy(details = card.copy(cvv = it))) }, enabled = !busy, error = check.errors["cvv"])
    FormField(PreviewField(R.string.title, secret = true, customLabel = "PIN"), card.pin,
        { onDraft(draft.copy(details = card.copy(pin = it))) }, enabled = !busy, error = check.errors["pin"])
}

@Composable
private fun TotpFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    SectionTitle("Código de un solo uso (TOTP)")
    FormField(
        PreviewField(R.string.title, secret = true, customLabel = "Secreto o enlace otpauth://"),
        draft.totpInput, { onDraft(draft.copy(totpInput = it)) }, enabled = !busy, error = check.errors["totp"],
    )
    Text("Pega un secreto Base32 o un enlace otpauth://totp/…", style = MaterialTheme.typography.bodySmall,
        color = LocalKryptoColors.current.textSecondary)
}

@Composable
private fun IdentityFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    val identity = draft.details as? EntryContent.Identity ?: return
    fun update(next: EntryContent.Identity) = onDraft(draft.copy(details = next))
    SectionTitle("Identidad")
    FormField(PreviewField(R.string.title, customLabel = "Nombre"), identity.firstName,
        { update(identity.copy(firstName = it)) }, enabled = !busy, error = check.errors["firstName"])
    FormField(PreviewField(R.string.title, customLabel = "Apellidos"), identity.lastName,
        { update(identity.copy(lastName = it)) }, enabled = !busy, error = check.errors["lastName"])
    SectionTitle("Documentos")
    identity.documents.forEachIndexed { index, document ->
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Documento ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    HintIconButton("Quitar", Icons.Outlined.Close, enabled = !busy) {
                        update(identity.copy(documents = identity.documents.filterIndexed { i, _ -> i != index }))
                    }
                }
                fun edit(next: IdentityDocument) {
                    val documents = identity.documents.toMutableList()
                    documents[index] = next
                    update(identity.copy(documents = documents))
                }
                FormField(PreviewField(R.string.title, customLabel = "Tipo"), document.documentType,
                    { edit(document.copy(documentType = it)) }, enabled = !busy)
                FormField(PreviewField(R.string.title, secret = true, customLabel = "Número"), document.number,
                    { edit(document.copy(number = it)) }, enabled = !busy)
                FormField(PreviewField(R.string.title, customLabel = "País"), document.country,
                    { edit(document.copy(country = it)) }, enabled = !busy)
                FormField(PreviewField(R.string.title, customLabel = "Caducidad"), document.expires.orEmpty(),
                    { edit(document.copy(expires = it)) }, enabled = !busy)
            }
        }
    }
    check.errors["documents"]?.let { ErrorText(it) }
    TextButton(enabled = !busy && identity.documents.size < 100, onClick = {
        update(identity.copy(documents = identity.documents + IdentityDocument(UUID.randomUUID().toString(), "", "", "", "")))
    }) { Icon(Icons.Outlined.Add, null); Text("Agregar documento") }
    StringListEditor("Correos", "Agregar correo", "Correo", identity.emails, !busy) {
        update(identity.copy(emails = it))
    }
    check.errors["emails"]?.let { ErrorText(it) }
    StringListEditor("Teléfonos", "Agregar teléfono", "Teléfono", identity.phones, !busy) {
        update(identity.copy(phones = it))
    }
    check.errors["phones"]?.let { ErrorText(it) }
    FormField(PreviewField(R.string.title, customLabel = "Dirección", multiline = true), identity.address,
        { update(identity.copy(address = it)) }, enabled = !busy, error = check.errors["address"])
}

@Composable
private fun WifiFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    val wifi = draft.details as? EntryContent.Wifi ?: return
    fun update(next: EntryContent.Wifi) = onDraft(draft.copy(details = next))
    SectionTitle("Red Wi-Fi")
    FormField(PreviewField(R.string.title, customLabel = "SSID"), wifi.ssid,
        { update(wifi.copy(ssid = it)) }, enabled = !busy, error = check.errors["ssid"])
    SectionTitle("Seguridad")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("open" to "Abierta", "wep" to "WEP", "wpa" to "WPA/WPA2", "wpa3" to "WPA3").forEach { (value, label) ->
            KryptoFilterChip(selected = wifi.security == value, onClick = {
                update(wifi.copy(security = value, password = if (value == "open") "" else wifi.password))
            }, label = label)
        }
    }
    check.errors["security"]?.let { ErrorText(it) }
    FormField(PreviewField(R.string.title, secret = true, customLabel = "Contraseña"), wifi.password,
        { update(wifi.copy(password = it)) }, enabled = !busy && wifi.security != "open", error = check.errors["password"])
    ToggleRow("Red oculta", wifi.hidden, enabled = !busy) { update(wifi.copy(hidden = it)) }
}

@Composable
private fun LicenseFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    val license = draft.details as? EntryContent.License ?: return
    fun update(next: EntryContent.License) = onDraft(draft.copy(details = next))
    SectionTitle("Licencia")
    FormField(PreviewField(R.string.title, customLabel = "Producto"), license.product,
        { update(license.copy(product = it)) }, enabled = !busy, error = check.errors["product"])
    FormField(PreviewField(R.string.title, secret = true, customLabel = "Clave de licencia"), license.licenseKey,
        { update(license.copy(licenseKey = it)) }, enabled = !busy, error = check.errors["licenseKey"])
    FormField(PreviewField(R.string.title, customLabel = "Titular"), license.holder,
        { update(license.copy(holder = it)) }, enabled = !busy, error = check.errors["holder"])
    FormField(PreviewField(R.string.title, customLabel = "Correo"), license.email,
        { update(license.copy(email = it)) }, enabled = !busy, error = check.errors["email"])
    FormField(PreviewField(R.string.title, customLabel = "Versión"), license.version,
        { update(license.copy(version = it)) }, enabled = !busy, error = check.errors["version"])
    FormField(PreviewField(R.string.title, customLabel = "Fecha de compra"), license.purchased.orEmpty(),
        { update(license.copy(purchased = it)) }, enabled = !busy, error = check.errors["purchased"])
    FormField(PreviewField(R.string.title, customLabel = "Fecha de caducidad"), license.expires.orEmpty(),
        { update(license.copy(expires = it)) }, enabled = !busy, error = check.errors["expires"])
}

@Composable
private fun SshFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    val ssh = draft.details as? EntryContent.SshKey ?: return
    fun update(next: EntryContent.SshKey) = onDraft(draft.copy(details = next))
    SectionTitle("Clave SSH")
    InfoCard("La clave privada, la clave pública y la huella se editan en Desktop. Aquí puedes cambiar el usuario, los hosts y las notas.")
    FormField(PreviewField(R.string.title, customLabel = "Usuario SSH"), ssh.user,
        { update(ssh.copy(user = it)) }, enabled = !busy, error = check.errors["sshUser"])
    check.errors["ssh"]?.let { ErrorText(it) }
    StringListEditor("Hosts", "Agregar host", "Host", ssh.hosts, !busy) { update(ssh.copy(hosts = it)) }
    check.errors["hosts"]?.let { ErrorText(it) }
}

@Composable
private fun CustomFields(draft: EntryDraft, check: DraftCheck, busy: Boolean, onDraft: (EntryDraft) -> Unit) {
    val custom = draft.details as? EntryContent.Custom ?: return
    fun update(next: EntryContent.Custom) = onDraft(draft.copy(details = next))
    SectionTitle("Campos personalizados")
    custom.records.forEachIndexed { index, record ->
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Campo ${index + 1}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    HintIconButton("Quitar", Icons.Outlined.Close, enabled = !busy) {
                        update(custom.copy(records = custom.records.filterIndexed { i, _ -> i != index }))
                    }
                }
                fun edit(next: CustomRecord) {
                    val records = custom.records.toMutableList()
                    records[index] = next
                    update(custom.copy(records = records))
                }
                FormField(PreviewField(R.string.title, customLabel = "Nombre"), record.key,
                    { edit(record.copy(key = it)) }, enabled = !busy)
                FormField(PreviewField(R.string.title, secret = record.concealed, multiline = record.multiline, customLabel = "Valor"), record.value,
                    { edit(record.copy(value = it)) }, enabled = !busy)
                ToggleRow("Ocultar valor", record.concealed, enabled = !busy) { edit(record.copy(concealed = it)) }
                ToggleRow("Permitir varias líneas", record.multiline, enabled = !busy) { edit(record.copy(multiline = it)) }
            }
        }
    }
    check.errors["records"]?.let { ErrorText(it) }
    TextButton(enabled = !busy && custom.records.size < 100, onClick = {
        update(custom.copy(records = custom.records + CustomRecord(UUID.randomUUID().toString(), "", "", false, false)))
    }) { Icon(Icons.Outlined.Add, null); Text("Agregar campo") }
}

@Composable
private fun StringListEditor(
    title: String, addLabel: String, fieldLabel: String, values: List<String>, enabled: Boolean,
    onValues: (List<String>) -> Unit,
) {
    SectionTitle(title)
    values.forEachIndexed { index, value ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            FormField(PreviewField(R.string.title, customLabel = fieldLabel), value, { next ->
                onValues(values.toMutableList().also { it[index] = next })
            }, Modifier.weight(1f), enabled = enabled)
            HintIconButton("Quitar", Icons.Outlined.Close, enabled = enabled) {
                onValues(values.filterIndexed { i, _ -> i != index })
            }
        }
    }
    TextButton(onClick = { onValues(values + "") }, enabled = enabled) {
        Icon(Icons.Outlined.Add, null); Text(addLabel)
    }
}

@Composable
private fun ErrorText(message: String) {
    Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
}

private fun generatePassword(length: Int = 20): String {
    val random = SecureRandom()
    return String(CharArray(length) { PASSWORD_ALPHABET[random.nextInt(PASSWORD_ALPHABET.size)] })
}
