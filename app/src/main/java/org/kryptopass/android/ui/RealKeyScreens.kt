package org.kryptopass.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import org.kryptopass.android.R
import org.kryptopass.openpgp.OpenPgpKeySummary

/** Splits an OpenPGP user ID of the form `Name <email>` for display. */
private fun splitUserId(userId: String?): Pair<String, String> {
    val text = userId?.trim().orEmpty()
    val open = text.lastIndexOf('<')
    val close = text.lastIndexOf('>')
    if (open >= 0 && close > open) {
        val name = text.substring(0, open).trim()
        val email = text.substring(open + 1, close).trim()
        return (name.ifBlank { email }) to email
    }
    return text.ifBlank { "Identidad OpenPGP" } to ""
}

/** The device key as the original keyring card model, without invented algorithm or expiry data. */
internal fun OpenPgpKeySummary.asKeyCard(): PreviewKey {
    val (name, email) = splitUserId(userIds.firstOrNull())
    return PreviewKey(
        id = fingerprint,
        name = name,
        email = email,
        privateKey = hasSecretKey,
        fingerprint = fingerprint.chunked(4).joinToString(" "),
        algorithm = "",
        expiry = "",
        isOwn = true,
    )
}

/** Keyring styled like the original screen, listing the real key stored on this device. */
@Composable
fun RealKeyList(
    key: OpenPgpKeySummary,
    notify: (String) -> Unit,
    openDevices: () -> Unit,
) {
    val listState = rememberLazyListState()
    var detail by remember { mutableStateOf(false) }
    if (detail) {
        RealKeyDetail(key, notify, onBack = { detail = false })
        return
    }
    val card = key.asKeyCard()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { ScreenHeader(title = s(R.string.keyring_title), subtitle = "1 clave · guardada y protegida en este dispositivo") }
        item { SectionTitle(s(R.string.my_keys)) }
        item { KeyCard(card, onOpen = { detail = true }, notify = notify) }
        item { SectionTitle(s(R.string.manage)) }
        item {
            ActionRow(
                "Dispositivos vinculados",
                Icons.Outlined.Devices,
                "Recibe o comparte tu clave con tu Desktop",
                onClick = openDevices,
            )
        }
    }
}

@Composable
private fun RealKeyDetail(key: OpenPgpKeySummary, notify: (String) -> Unit, onBack: () -> Unit) {
    val extended = LocalKryptoColors.current
    val (name, email) = splitUserId(key.userIds.firstOrNull())
    var tab by remember { mutableIntStateOf(0) }
    BackHandler(onBack = onBack)
    PageBody {
        TextButton(onClick = onBack, contentPadding = PaddingValues(0.dp)) {
            Icon(Icons.AutoMirrored.Outlined.ArrowBack, null, Modifier.size(18.dp), tint = extended.accent)
            Spacer(Modifier.width(6.dp))
            Text("Volver", color = extended.accent)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AccountCircle, null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Column {
                Text(name, style = MaterialTheme.typography.headlineSmall)
                if (email.isNotEmpty()) Text(email, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        PrimaryScrollableTabRow(tab, edgePadding = 0.dp) {
            listOf(R.string.summary, R.string.identities).forEachIndexed { index, title ->
                Tab(tab == index, { tab = index }, text = { Text(s(title)) })
            }
        }
        if (tab == 0) {
            KeyFactCard(s(R.string.key_type), s(if (key.hasSecretKey) R.string.private_available else R.string.public_only))
            KeyFactCard(s(R.string.key_status), if (key.canEncrypt) s(R.string.valid_key) else "No puede cifrar")
            KeyFactCard("Protección", if (key.isPassphraseProtected) "Contraseña y huella de este dispositivo" else "Sin contraseña")
            KeyCard(key.asKeyCard(), onOpen = {}, notify = notify)
        } else {
            key.userIds.forEachIndexed { index, userId ->
                OutlinedCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(userId, style = MaterialTheme.typography.titleMedium)
                        if (index == 0) Text("Identidad principal", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (key.userIds.isEmpty()) InfoCard("Esta clave no tiene identidades.")
        }
    }
}

@Composable
private fun KeyFactCard(label: String, value: String) {
    KryptoCard {
        Text(label, style = MaterialTheme.typography.labelMedium, color = LocalKryptoColors.current.textSecondary)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = LocalKryptoColors.current.textPrimary)
    }
}
