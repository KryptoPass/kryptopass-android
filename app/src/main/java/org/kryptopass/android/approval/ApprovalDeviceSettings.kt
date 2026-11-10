package org.kryptopass.android.approval

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import org.kryptopass.android.ui.ButtonKind
import org.kryptopass.android.ui.ConfirmDialog
import org.kryptopass.android.ui.KryptoButton
import org.kryptopass.android.ui.KryptoCard
import org.kryptopass.android.ui.LocalKryptoColors

/**
 * Approvals in the detail of a linked computer: the notification permission they need and the
 * passphrases kept for it (key_info only), each with "Olvidar".
 */
@Composable
fun ApprovalDeviceSettings(deviceIdHexAnyCase: String) {
    val context = LocalContext.current
    val colors = LocalKryptoColors.current
    val deviceIdHex = deviceIdHexAnyCase.lowercase()
    val store = remember { ApprovalPassphraseStore(context.applicationContext) }
    var revision by remember { mutableIntStateOf(0) }
    val stored = remember(deviceIdHex, revision) {
        if (deviceIdHex.matches(Regex("[0-9a-f]{64}"))) runCatching { store.list(deviceIdHex) }.getOrDefault(emptyList()) else emptyList()
    }
    var toForget by remember { mutableStateOf<String?>(null) }
    fun notificationsAllowed() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(notificationsAllowed()) }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted || notificationsAllowed()
    }

    KryptoCard {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Este equipo puede pedirte que confirmes el uso de una clave o que envíes su contraseña. " +
                    "Llega como notificación mientras estáis conectados.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
            )
            if (!allowed) {
                KryptoButton("Permitir notificaciones", Icons.Outlined.NotificationsActive, kind = ButtonKind.Secondary) {
                    if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            HorizontalDivider(color = colors.cardBorder)
            Text("Contraseñas guardadas", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
            if (stored.isEmpty()) {
                Text(
                    "Ninguna. Al responder una petición puedes elegir «Recordar en este teléfono».",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
            stored.forEach { keyInfo ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        ApprovalCenter.shortKeyInfo(keyInfo.ifEmpty { "(sin identificador)" }),
                        modifier = Modifier.weight(1f),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                    )
                    TextButton(onClick = { toForget = keyInfo }) {
                        androidx.compose.material3.Icon(Icons.Outlined.Delete, contentDescription = null)
                        Text("Olvidar")
                    }
                }
            }
        }
    }
    toForget?.let { keyInfo ->
        ConfirmDialog(
            title = "Olvidar contraseña",
            message = "Se borrará de este teléfono la contraseña guardada para ${ApprovalCenter.shortKeyInfo(keyInfo)}.",
            confirm = "Olvidar",
            onDismiss = { toForget = null },
            onConfirm = {
                store.forget(deviceIdHex, keyInfo)
                toForget = null
                revision++
            },
        )
    }
}
