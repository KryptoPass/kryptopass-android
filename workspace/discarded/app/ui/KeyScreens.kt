@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.res.pluralStringResource as quantityStringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.android.R

private enum class KeyFilter { ALL, PRIVATE, PUBLIC }

@Composable
fun KeyListScreen(actions: UiActions, allKeys: List<PreviewKey> = previewKeys, openImport: (() -> Unit)? = null) {
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(KeyFilter.ALL) }

    val keys = allKeys.filter { key ->
        val matchesFilter = when (filter) {
            KeyFilter.ALL -> true
            KeyFilter.PRIVATE -> key.privateKey
            KeyFilter.PUBLIC -> !key.privateKey
        }
        matchesFilter && (
            key.name.contains(search, true) ||
                key.email.contains(search, true) ||
                key.fingerprint.contains(search, true)
            )
    }
    val ownKeys = keys.filter { it.isOwn }
    val contactKeys = keys.filterNot { it.isOwn }
    val keysCount = quantityStringResource(R.plurals.keys_count, keys.size, keys.size)
    val ownCount = quantityStringResource(R.plurals.own_keys_count, ownKeys.size, ownKeys.size)
    val contactCount = quantityStringResource(R.plurals.contact_keys_count, contactKeys.size, contactKeys.size)

    PageList {
        item {
            SearchHeaderSection(
                title = s(R.string.keyring_title),
                subtitle = "$keysCount · $ownCount · $contactCount",
                search = search,
                onSearchChange = { search = it },
                searchPlaceholder = s(R.string.keys_search_hint),
            ) {
                KryptoFilterChip(
                    selected = filter == KeyFilter.ALL,
                    onClick = { filter = KeyFilter.ALL },
                    label = s(R.string.all_keys),
                )
                KryptoFilterChip(
                    selected = filter == KeyFilter.PRIVATE,
                    onClick = { filter = KeyFilter.PRIVATE },
                    label = s(R.string.private_keys_filter),
                )
                KryptoFilterChip(
                    selected = filter == KeyFilter.PUBLIC,
                    onClick = { filter = KeyFilter.PUBLIC },
                    label = s(R.string.public_keys_filter),
                )
            }
        }
        if (keys.isEmpty()) {
            item {
                EmptyPanel(
                    s(R.string.no_matches),
                    s(R.string.key_search_hint),
                    s(R.string.clear_search),
                    Icons.Outlined.FilterAltOff,
                    icon = Icons.Outlined.SearchOff,
                ) {
                    search = ""
                    filter = KeyFilter.ALL
                }
            }
        }
        if (ownKeys.isNotEmpty()) {
            item { SectionTitle(s(R.string.my_keys)) }
            items(ownKeys, key = { it.id }) { key -> KeyCard(key, onOpen = { actions.open(UiRoute(Page.KEY_DETAIL, key.id)) }, notify = actions.notify) }
        }
        if (contactKeys.isNotEmpty()) {
            item { SectionTitle(s(R.string.contacts)) }
            items(contactKeys, key = { it.id }) { key -> KeyCard(key, onOpen = { actions.open(UiRoute(Page.KEY_DETAIL, key.id)) }, notify = actions.notify) }
        }
        item { SectionTitle(s(R.string.manage)) }
        item {
            ActionRow(
                s(R.string.import_key),
                Icons.Outlined.FileDownload,
                "Importa claves desde un archivo o portapapeles",
            ) { openImport?.invoke() ?: actions.open(UiRoute(Page.KEY_OPERATION, context = KeyAction.IMPORT.name)) }
        }
        item {
            ActionRow(
                s(R.string.fetch_key),
                Icons.Outlined.CloudDownload,
                "Busca claves en servidores de claves públicos",
            ) { actions.open(UiRoute(Page.KEY_OPERATION, context = KeyAction.FETCH.name)) }
        }
        item {
            ActionRow(
                s(R.string.online_services),
                Icons.Outlined.Language,
                "Configurar servidores de claves y verificación",
            ) { actions.open(UiRoute(Page.ONLINE)) }
        }
    }
}

@Composable
internal fun KeyCard(key: PreviewKey, onOpen: () -> Unit, notify: (String) -> Unit) {
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val fingerprintLabel = s(R.string.fingerprint)
    val copyLabel = s(R.string.copy_fingerprint)
    val copiedMessage = s(R.string.fingerprint_copied)
    val expiry = key.expiry ?: s(R.string.no_expiry)
    val keyId = shortKeyId(key.fingerprint)

    KryptoCard(onClick = onOpen) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(46.dp),
                    shape = CircleShape,
                    color = if (key.privateKey) {
                        Color(0xFF3B82F6).copy(alpha = 0.16f)
                    } else {
                        Color(0xFF64748B).copy(alpha = 0.16f)
                    },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (key.privateKey) Icons.Outlined.Key else Icons.Outlined.KeyOff,
                            contentDescription = null,
                            tint = if (key.privateKey) {
                                Color(0xFF3B82F6)
                            } else {
                                if (isDark) Color(0xFF94A3B8) else Color(0xFF64748B)
                            },
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        key.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = extended.textPrimary,
                    )
                    Text(key.email, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
                }
                Icon(
                    Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = extended.textSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }

            Text(
                text = listOf(key.algorithm, expiry, "${s(R.string.key_id)} $keyId").filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = extended.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val keyBadgeColor = if (key.privateKey) {
                    if (isDark) Color(0xFF93C5FD) else Color(0xFF1E3A8A)
                } else {
                    if (isDark) Color(0xFFCBD5E1) else Color(0xFF475569)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (key.privateKey) {
                        if (isDark) Color(0xFF1E3A8A).copy(alpha = 0.4f) else Color(0xFFDCE2F9)
                    } else {
                        if (isDark) Color(0xFF334155).copy(alpha = 0.4f) else Color(0xFFE2E8F0)
                    },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (key.privateKey) Icons.Outlined.Key else Icons.Outlined.KeyOff,
                            contentDescription = null,
                            tint = keyBadgeColor,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            s(if (key.privateKey) R.string.private_available else R.string.public_only),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = keyBadgeColor,
                        )
                    }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isDark) Color(0xFF064E3B).copy(alpha = 0.4f) else Color(0xFFD1FADF),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Outlined.Check,
                            null,
                            tint = if (isDark) Color(0xFF6EE7B7) else Color(0xFF027A48),
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            s(R.string.valid_key),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = if (isDark) Color(0xFF6EE7B7) else Color(0xFF027A48),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = {
                        clipboard?.setPrimaryClip(ClipData.newPlainText(fingerprintLabel, key.fingerprint))
                        notify(copiedMessage)
                    },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Outlined.ContentCopy,
                        contentDescription = copyLabel,
                        tint = extended.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

internal fun shortKeyId(fingerprint: String): String =
    fingerprint.filterNot { it.isWhitespace() }.takeLast(8).chunked(4).joinToString(" ")

@Composable
fun KeyDetailScreen(route: UiRoute, actions: UiActions, allKeys: List<PreviewKey> = previewKeys) {
    val key = allKeys.find { it.id == route.reference } ?: allKeys.first()
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf(R.string.summary, R.string.identities, R.string.subkeys, R.string.certifications, R.string.contacts, R.string.recovery)
    PageBody {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AccountCircle, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Column { Text(key.name, style = MaterialTheme.typography.headlineSmall); Text(key.email, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        PrimaryScrollableTabRow(tab, edgePadding = 0.dp) { tabs.forEachIndexed { index, title -> Tab(tab == index, { tab = index }, text = { Text(s(title)) }) } }
        when (tab) {
            0 -> {
                ValueCard(PreviewField(R.string.key_type, s(if (key.privateKey) R.string.private_available else R.string.public_only)), actions)
                ValueCard(PreviewField(R.string.key_status, s(R.string.valid_key)), actions)
                ValueCard(PreviewField(R.string.fingerprint, key.fingerprint), actions)
                ValueCard(PreviewField(R.string.algorithm, key.algorithm), actions)
                ValueCard(PreviewField(R.string.expiry_date, key.expiry ?: s(R.string.no_expiry)), actions)
                SectionTitle(s(R.string.manage))
                KeyAction.entries.filter { it !in listOf(KeyAction.CREATE, KeyAction.IMPORT, KeyAction.ADD_IDENTITY, KeyAction.PRIMARY_IDENTITY, KeyAction.REVOKE_IDENTITY, KeyAction.ADD_SUBKEY, KeyAction.REVOKE_SUBKEY, KeyAction.CERTIFY, KeyAction.REVOCATION_CERTIFICATE) }.forEach { action ->
                    ActionRow(s(action.title), if (action.destructive) Icons.Outlined.WarningAmber else Icons.Outlined.Key) { actions.open(UiRoute(Page.KEY_OPERATION, key.id, action.name)) }
                }
            }
            1 -> {
                KryptoCard { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${key.name} <${key.email}>", style = MaterialTheme.typography.titleMedium)
                    Text(s(R.string.primary_identity), style = MaterialTheme.typography.labelMedium)
                    Text(s(R.string.validity_full), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { 0.75f }, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(KeyAction.PRIMARY_IDENTITY, KeyAction.CERTIFY, KeyAction.REVOKE_IDENTITY).forEach { action ->
                            TextButton(onClick = { actions.open(UiRoute(Page.KEY_OPERATION, key.id, action.name)) }) { Text(s(action.title)) }
                        }
                    }
                } }
                KryptoButton(s(R.string.add_identity), Icons.Outlined.PersonAdd, kind = ButtonKind.Primary) { actions.open(UiRoute(Page.KEY_OPERATION, key.id, KeyAction.ADD_IDENTITY.name)) }
            }
            2 -> {
                listOf(R.string.primary_key, R.string.encryption_subkey, R.string.signing_subkey).forEach { title ->
                    KryptoCard { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(s(title), style = MaterialTheme.typography.titleMedium)
                        Text("RSA · 3072 bits", style = MaterialTheme.typography.bodyMedium)
                        Text(s(R.string.key_uses), style = MaterialTheme.typography.bodySmall)
                        FlowRow { listOf(KeyAction.EXPIRY, KeyAction.REVOKE_SUBKEY).forEach { action -> TextButton(onClick = { actions.open(UiRoute(Page.KEY_OPERATION, key.id, action.name)) }) { Text(s(action.title)) } } }
                    } }
                }
                KryptoButton(s(R.string.add_subkey), Icons.Outlined.Add, kind = ButtonKind.Primary) { actions.open(UiRoute(Page.KEY_OPERATION, key.id, KeyAction.ADD_SUBKEY.name)) }
            }
            3 -> {
                InlineMessage(s(R.string.certification_hint))
                ActionRow(s(R.string.certification_recorded), Icons.Outlined.Verified, "Equipo de trabajo · 2233 4455") { actions.open(UiRoute(Page.KEY_OPERATION, key.id, KeyAction.CERTIFY.name)) }
            }
            4 -> {
                InlineMessage(s(R.string.contact_link_hint))
                ActionRow(s(R.string.link_contact), Icons.Outlined.PersonAdd, s(R.string.no_contact_linked)) { actions.open(UiRoute(Page.CONTACT_LINK, key.id)) }
                ActionRow(s(R.string.contacts), Icons.Outlined.Contacts) { actions.open(UiRoute(Page.CONTACTS)) }
            }
            else -> {
                InlineMessage(s(R.string.revocation_certificate_hint))
                KryptoButton(s(R.string.revocation_certificate), Icons.Outlined.Description, kind = ButtonKind.Primary) { actions.open(UiRoute(Page.KEY_OPERATION, key.id, KeyAction.REVOCATION_CERTIFICATE.name)) }
                ActionRow(s(R.string.backup_private), Icons.Outlined.SaveAlt) { actions.open(UiRoute(Page.KEY_OPERATION, key.id, KeyAction.BACKUP_PRIVATE.name)) }
            }
        }
    }
}

@Composable
fun KeyOperationScreen(route: UiRoute, actions: UiActions) {
    val action = KeyAction.entries.find { it.name == route.context } ?: KeyAction.CREATE
    var acknowledged by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val key = previewKeys.find { it.id == route.reference } ?: previewKeys.first()
    PageBody {
        Text(s(action.title), style = MaterialTheme.typography.headlineSmall)
        if (action !in listOf(KeyAction.CREATE, KeyAction.IMPORT, KeyAction.FETCH)) Text(key.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when (action) {
            KeyAction.CREATE, KeyAction.ADD_IDENTITY -> {
                listOf(R.string.first_name, R.string.email).forEach { label -> var value by remember { mutableStateOf("") }; FormField(PreviewField(label), value, { value = it }) }
                if (action == KeyAction.CREATE) { SectionTitle(s(R.string.algorithm)); ChoiceOptions(listOf("Ed25519 / Curve25519", "RSA 3072", "RSA 4096")) }
            }
            KeyAction.IMPORT -> {
                ActionRow(s(R.string.choose_openpgp_file), Icons.Outlined.UploadFile) { actions.open(UiRoute(Page.FILE_PICKER, context = "key")) }
                var armor by remember { mutableStateOf("") }
                FormField(PreviewField(R.string.public_key_text, multiline = true), armor, { armor = it })
            }
            KeyAction.ADD_SUBKEY -> {
                SectionTitle(s(R.string.algorithm)); ChoiceOptions(listOf("RSA 3072", "RSA 4096", "Ed25519"))
                listOf(R.string.encrypt, R.string.sign, R.string.authenticate).forEach { label -> var enabled by remember { mutableStateOf(label == R.string.encrypt) }; ToggleRow(s(label), enabled) { enabled = it } }
            }
            KeyAction.FETCH -> {
                var fingerprint by remember { mutableStateOf("") }
                FormField(PreviewField(R.string.fingerprint), fingerprint, { fingerprint = it })
                var server by remember { mutableStateOf("hkps://keys.openpgp.org") }
                FormField(PreviewField(R.string.key_server), server, { server = it })
                ActionRow(s(R.string.online_services), Icons.Outlined.Language) { actions.open(UiRoute(Page.ONLINE)) }
            }
            KeyAction.CERTIFY -> {
                InlineMessage(s(R.string.certification_hint))
                ChoiceOptions(previewKeys.filter { it.privateKey }.map { it.name })
                var localOnly by remember { mutableStateOf(true) }
                ToggleRow(s(R.string.local_certification), localOnly) { localOnly = it }
            }
            KeyAction.PASSPHRASE -> InlineMessage(s(R.string.authorization_preview_hint))
            KeyAction.BACKUP_PRIVATE -> InlineMessage(s(R.string.private_backup_hint), kind = MessageKind.Warning)
            KeyAction.REVOCATION_CERTIFICATE -> InlineMessage(s(R.string.revocation_certificate_hint))
            KeyAction.DELETE -> { InlineMessage(s(R.string.delete_key_hint), kind = MessageKind.Warning); ChoiceOptions(listOf(s(R.string.public_and_private), s(R.string.private_only), s(R.string.public_only))) }
            KeyAction.REVOKE_KEY, KeyAction.REVOKE_IDENTITY, KeyAction.REVOKE_SUBKEY -> InlineMessage(s(R.string.revocation_preview_hint), kind = MessageKind.Warning)
            KeyAction.EXPORT_PUBLIC, KeyAction.COPY_PUBLIC -> ValueCard(PreviewField(R.string.public_key, "-----BEGIN PGP PUBLIC KEY BLOCK-----\nDEMO · SIN MATERIAL CRIPTOGRÁFICO\n-----END PGP PUBLIC KEY BLOCK-----", multiline = true), actions)
            KeyAction.PRIMARY_IDENTITY -> ChoiceOptions(listOf("${key.name} <${key.email}>", "Ana Ejemplo <otra@example.test>"))
            else -> Unit
        }
        if (action in listOf(KeyAction.CREATE, KeyAction.EXPIRY, KeyAction.ADD_SUBKEY)) {
            SectionTitle(s(R.string.expiry_date)); ChoiceOptions(listOf(s(R.string.days_30), s(R.string.days_90), s(R.string.one_year), s(R.string.two_years), s(R.string.no_expiry)))
            var expiry by remember { mutableStateOf("") }; FormField(PreviewField(R.string.custom_date), expiry, { expiry = it })
        }
        if (action in listOf(KeyAction.EXPORT_PUBLIC, KeyAction.BACKUP_PRIVATE, KeyAction.REVOCATION_CERTIFICATE)) ActionRow(s(R.string.choose_destination), Icons.Outlined.FolderOpen, s(R.string.example_destination)) { actions.open(UiRoute(Page.FILE_PICKER, context = "destination")) }
        if (action.destructive || action == KeyAction.BACKUP_PRIVATE) ToggleRow(s(R.string.acknowledge_preview), acknowledged) { acknowledged = it }
        KryptoButton(s(action.title), enabled = !(action.destructive || action == KeyAction.BACKUP_PRIVATE) || acknowledged, kind = ButtonKind.Primary) {
            if (action.destructive) confirm = true else actions.preview()
        }
    }
    if (confirm) ConfirmDialog(s(action.title), s(R.string.key_action_preview_notice), s(R.string.confirm), onDismiss = { confirm = false }, onConfirm = { confirm = false; actions.preview() })
}

@Composable
fun ContactsScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    var query by remember { mutableStateOf("") }
    PageBody {
        if (route.page == Page.CONTACT_EDITOR) {
            listOf(R.string.first_name, R.string.last_name, R.string.email, R.string.phone, R.string.organization_name).forEach { label ->
                var value by remember { mutableStateOf(if (label == R.string.first_name) "Ana" else "") }
                FormField(PreviewField(label), value, { value = it; state.dirty = true })
            }
            RepeatableInput(s(R.string.emails), s(R.string.add_email))
            RepeatableInput(s(R.string.phones), s(R.string.add_phone))
            ActionRow(s(R.string.fingerprint), Icons.Outlined.Key) { actions.open(UiRoute(Page.RECIPIENTS)) }
            KryptoButton(s(R.string.save_preview), kind = ButtonKind.Primary) { state.dirty = false; actions.preview(); actions.back() }
        } else {
            InlineMessage(s(R.string.contacts_preview_hint))
            SearchField(query) { query = it }
            previewKeys.filter { it.name.contains(query, true) || it.email.contains(query, true) }.forEach { key ->
                ActionRow(key.name, Icons.Outlined.PersonOutline, key.email) {
                    if (route.page == Page.CONTACT_LINK) { actions.preview(); actions.back() }
                    else actions.open(UiRoute(Page.CONTACT_EDITOR, key.id))
                }
            }
            if (route.page == Page.CONTACTS) {
                KryptoButton(s(R.string.new_contact), Icons.Outlined.PersonAdd, kind = ButtonKind.Primary) { actions.open(UiRoute(Page.CONTACT_EDITOR, "new")) }
                TextButton(onClick = actions.preview) { Icon(Icons.Outlined.Refresh, null); Text(s(R.string.refresh)) }
            }
        }
    }
}
