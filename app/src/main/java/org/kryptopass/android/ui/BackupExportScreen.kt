package org.kryptopass.android.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import org.kryptopass.android.vault.LocalVaultController

/** The system chooses the destination; only encrypted bytes leave the app's private storage. */
@Composable
internal fun BackupExportScreen(controller: LocalVaultController) {
    val snapshot by controller.state.collectAsState()
    val gate = LocalUnlockGate.current
    var saved by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            saved = false
            // The system picker can stop the app and lock the vault; unlock after returning.
            gate.requestUnlock("Desbloquea la bóveda para guardar la copia") {
                controller.exportBackup(uri) { saved = true }
            }
        }
    }
    PageBody {
        SectionTitle("Copia cifrada de la bóveda")
        KryptoCard {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("La copia contiene los elementos, carpetas y su historial. Se cifra para la clave predeterminada de este teléfono.")
                Text("La copia no incluye la clave privada OpenPGP. Conserva esa clave por separado para poder restaurarla.", style = MaterialTheme.typography.bodyMedium)
                Text("Puedes comprobar la copia restaurándola en una bóveda independiente.", style = MaterialTheme.typography.bodyMedium)
                snapshot.error?.let { InlineMessage(it, kind = MessageKind.Error) }
                if (saved) InlineMessage("Copia guardada.")
                if (snapshot.busy) CircularProgressIndicator()
                KryptoButton("Elegir archivo y crear copia", Icons.Outlined.Save, enabled = !snapshot.busy && snapshot.key != null, kind = ButtonKind.Primary) {
                    picker.launch("kryptopass-backup.kpb")
                }
            }
        }
    }
}
