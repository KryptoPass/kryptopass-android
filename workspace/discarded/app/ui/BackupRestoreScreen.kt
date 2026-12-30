package org.kryptopass.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import org.kryptopass.android.vault.LocalVaultController

@Composable
internal fun BackupRestoreScreen(controller: LocalVaultController, actions: UiActions) {
    val snapshot by controller.state.collectAsState()
    val gate = LocalUnlockGate.current
    var recovered by remember { mutableStateOf<List<Pair<String, Long>>>(emptyList()) }
    var restoredId by remember { mutableStateOf<String?>(null) }
    fun reload() = controller.listRecovered { recovered = it }
    LaunchedEffect(Unit) { reload() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            gate.requestUnlock("Desbloquea la clave que abre la copia") {
                controller.restoreBackup(uri) { id -> restoredId = id; reload() }
            }
        }
    }
    PageBody {
        SectionTitle("Restaurar copia")
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("La copia se abre en una bóveda independiente. Tu bóveda principal y su sincronización se conservan.")
                Text("Necesitas tener importada y desbloqueada la clave OpenPGP que cifra la copia.", style = MaterialTheme.typography.bodyMedium)
                Text("Las bóvedas restauradas son locales: sus cambios no se sincronizan automáticamente.", style = MaterialTheme.typography.bodyMedium)
                Text("Las copias con imágenes de icono o vínculos locales de Desktop todavía deben restaurarse allí.", style = MaterialTheme.typography.bodyMedium)
                Text("La copia cifra los datos, pero no identifica quién la creó; elige un archivo de confianza.", style = MaterialTheme.typography.bodyMedium)
                snapshot.error?.let { InlineMessage(it, kind = MessageKind.Error) }
                if (restoredId != null) InlineMessage("Copia restaurada en una bóveda independiente.")
                if (snapshot.busy) CircularProgressIndicator()
                KryptoButton("Elegir copia .kpb", Icons.Outlined.FileOpen, enabled = !snapshot.busy && snapshot.key != null, kind = ButtonKind.Primary) {
                    picker.launch(arrayOf("application/octet-stream", "application/pgp-encrypted", "*/*"))
                }
            }
        }
        SectionTitle("Bóvedas restauradas")
        if (recovered.isEmpty()) Text("Aún no hay bóvedas restauradas.")
        recovered.forEach { (id, created) ->
            val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(created))
            KryptoCard {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Restaurada $date", style = MaterialTheme.typography.titleSmall)
                    Text(if (snapshot.recoveredVaultId == id) "Bóveda abierta" else "Bóveda independiente · ${id.take(8)}", style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = !snapshot.busy && snapshot.recoveredVaultId != id, modifier = Modifier.fillMaxWidth(), onClick = {
                        gate.requestUnlock("Desbloquea la bóveda restaurada") {
                            controller.openRecovered(id) { actions.open(UiRoute(Page.VAULT)) }
                        }
                    }) { Text("Abrir bóveda") }
                }
            }
        }
    }
}
