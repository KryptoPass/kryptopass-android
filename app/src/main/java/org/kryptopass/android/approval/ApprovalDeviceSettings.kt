package org.kryptopass.android.approval

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
 * keys whose remembered passphrase it may ask for, revocable here without biometrics.
 */
@Composable
fun ApprovalDeviceSettings(deviceIdHexAnyCase: String) {
    val context = LocalContext.current
    val colors = LocalKryptoColors.current
    val deviceIdHex = deviceIdHexAnyCase.lowercase()
    val passphrases = remember { org.kryptopass.android.vault.KeyPassphrases(context.applicationContext) }
    var revision by remember { mutableIntStateOf(0) }
    // Fingerprints of the keys whose remembered passphrase this computer may ask for.
    val permittedKeys = remember(deviceIdHex, revision) {
        if (deviceIdHex.matches(Regex("[0-9a-f]{64}"))) runCatching { passphrases.allowedFor(deviceIdHex) }.getOrDefault(emptyList()) else emptyList()
    }
    var confirmRevoke by remember { mutableStateOf(false) }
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
            Text("Contraseñas permitidas", style = MaterialTheme.typography.labelLarge, color = colors.textPrimary)
            if (permittedKeys.isEmpty()) {
                Text("Ninguna.", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            }
            permittedKeys.forEach { fingerprint ->
                Text(
                    "…" + fingerprint.takeLast(16).chunked(4).joinToString(" "),
                    modifier = Modifier.fillMaxWidth(),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                )
            }
            if (permittedKeys.isNotEmpty()) TextButton(onClick = { confirmRevoke = true }) {
                androidx.compose.material3.Icon(Icons.Outlined.Delete, contentDescription = null)
                Text("Revocar permisos")
            }
        }
    }
    if (confirmRevoke) {
        ConfirmDialog(
            title = "Revocar permisos",
            message = "Este equipo dejará de recibir contraseñas guardadas. Siguen guardadas para la bóveda y otros equipos.",
            confirm = "Revocar",
            onDismiss = { confirmRevoke = false },
            onConfirm = {
                runCatching { passphrases.revokeComputer(deviceIdHex) }
                confirmRevoke = false
                revision++
            },
        )
    }
}
