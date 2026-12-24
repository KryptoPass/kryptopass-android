package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.SyncDisabled
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.kryptopass.android.sync.SyncActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One visual per Sync state, shared by the top bar and the progress screen. */
internal data class SyncVisual(val icon: ImageVector, val title: String, val tint: Color, val busy: Boolean)

@Composable
internal fun syncVisual(sync: SyncActivity.Snapshot): SyncVisual {
    val extended = LocalKryptoColors.current
    return when {
        sync.failure != null -> SyncVisual(Icons.Outlined.SyncProblem, "Sync detenido", Color(0xFFEF4444), false)
        sync.reconnecting -> SyncVisual(Icons.Outlined.CloudSync, "Reconectando con Desktop", extended.textSecondary, true)
        !sync.connected -> SyncVisual(Icons.Outlined.CloudOff, "Sin conexión con Desktop", extended.textSecondary, false)
        !sync.syncEnabled -> SyncVisual(Icons.Outlined.SyncDisabled, "Sync no está activado", extended.textSecondary, false)
        sync.busy -> SyncVisual(Icons.Outlined.CloudSync, "Sincronizando", extended.accent, true)
        !sync.certified -> SyncVisual(Icons.Outlined.SyncProblem, "Falta autorización", extended.textSecondary, false)
        sync.pendingToReceive > 0 -> SyncVisual(Icons.Outlined.CloudDownload, "Cambios por recibir", extended.accent, false)
        else -> SyncVisual(Icons.Outlined.CloudDone, "Todo al día", Color(0xFF10B981), false)
    }
}

/** Top-bar Sync status: the state icon stays visible; activity adds a thin ring around it. */
@Composable
internal fun SyncStatusIcon(sync: SyncActivity.Snapshot, vaultBusy: Boolean) {
    val visual = syncVisual(sync)
    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
        if (visual.busy || vaultBusy) {
            CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 2.dp, color = visual.tint)
        }
        Icon(visual.icon, contentDescription = "Sync: ${visual.title}", Modifier.size(22.dp), tint = visual.tint)
    }
}

/** Live, count-only view of the Sync session and the vault reload it triggers. */
@Composable
fun SyncProgressScreen() {
    val extended = LocalKryptoColors.current
    val sync by SyncActivity.state.collectAsState()
    // Re-render relative times while the screen is open.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }

    val (icon, title, tint, busy) = syncVisual(sync)
    val subtitle = when {
        sync.failure != null -> "Motivo: ${sync.failure}. Se reintenta en la próxima conexión."
        !sync.connected -> "Abre KryptoPass en Desktop y mantén esta app abierta para sincronizar."
        !sync.syncEnabled -> "Actívala en Dispositivos → tu equipo → Sincronización."
        sync.reloading -> "Actualizando la bóveda con lo recibido"
        sync.running -> sync.phase ?: "Sincronizando"
        sync.settling -> "Esperando más cambios"
        !sync.certified -> "Autoriza ambos dispositivos en Dispositivos → tu equipo → Sincronización."
        sync.pendingToReceive > 0 -> "${sync.pendingToReceive} cambios de Desktop esperan la próxima ronda"
        else -> sync.lastRoundAtMillis?.let { "Última sincronización ${relative(now - it)}" } ?: "Conectado con Desktop"
    }

    PageBody {
        KryptoCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Surface(Modifier.size(56.dp), shape = CircleShape, color = tint.copy(alpha = 0.14f)) {
                    Box(contentAlignment = Alignment.Center) {
                        if (busy) {
                            CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = tint)
                        } else {
                            Icon(icon, null, Modifier.size(28.dp), tint = tint)
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = extended.textPrimary)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary)
                }
            }
            if (sync.busy || sync.receivedThisActivity > 0 || sync.sentThisActivity > 0) {
                Spacer(Modifier.height(16.dp))
                val transferred = "${sync.receivedThisActivity} cambios recibidos · ${sync.sentThisActivity} enviados"
                if (sync.busy) {
                    ProgressLine(transferred, null)
                } else {
                    Text(transferred, fontSize = 13.sp, color = extended.textSecondary)
                }
            }
            sync.reloadDone?.let { done ->
                val total = sync.reloadTotal
                Spacer(Modifier.height(16.dp))
                ProgressLine(
                    if (total != null) "Descifrando elementos: $done de $total" else "Preparando la bóveda",
                    if (total != null && total > 0) done.toFloat() / total else null,
                )
            }
        }

        SectionTitle("Estado")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Cambios en el teléfono", sync.localRevisions.toString(), Modifier.weight(1f))
            StatTile("Sin autorizar", sync.setAside.toString(), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Recibidos en esta conexión", sync.receivedThisSession.toString(), Modifier.weight(1f))
            StatTile("Enviados en esta conexión", sync.sentThisSession.toString(), Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatTile("Rondas", sync.round.toString(), Modifier.weight(1f))
            StatTile("Por recibir", sync.pendingToReceive.toString(), Modifier.weight(1f))
        }

        SectionTitle("Actividad")
        if (sync.events.isEmpty()) {
            Text("Sin actividad todavía.", color = extended.textSecondary)
        }
        val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
        sync.events.forEach { event ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(clock.format(Date(event.atMillis)), fontSize = 12.sp, color = extended.textSecondary)
                Text(event.text, fontSize = 14.sp, color = extended.textPrimary, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ProgressLine(label: String, fraction: Float?) {
    val extended = LocalKryptoColors.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 13.sp, color = extended.textPrimary)
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = extended.accent,
            )
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = extended.accent)
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    val extended = LocalKryptoColors.current
    KryptoCard(modifier) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = extended.textPrimary)
        Text(label, fontSize = 12.sp, color = extended.textSecondary)
    }
}

private fun relative(elapsedMillis: Long): String {
    val seconds = (elapsedMillis / 1000).coerceAtLeast(0)
    return when {
        seconds < 5 -> "ahora mismo"
        seconds < 60 -> "hace $seconds s"
        seconds < 3600 -> "hace ${seconds / 60} min"
        else -> "hace ${seconds / 3600} h"
    }
}
