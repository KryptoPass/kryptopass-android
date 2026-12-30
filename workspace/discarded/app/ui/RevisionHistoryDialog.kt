package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import okio.ByteString
import org.kryptopass.android.vault.LocalEntryKind
import org.kryptopass.android.vault.LocalVaultEntry
import org.kryptopass.android.vault.displayRows
import org.kryptopass.vault.ItemRevision

/** Versions are opened only when selected and discarded when the vault locks. */
@Composable
internal fun RevisionHistoryDialog(
    entry: LocalVaultEntry,
    history: List<ItemRevision>?,
    opened: LocalVaultEntry?,
    selected: ByteString?,
    busy: Boolean,
    error: String?,
    notify: (String) -> Unit,
    onDismiss: () -> Unit,
    onBack: () -> Unit,
    onOpen: (ByteString) -> Unit,
    onRestore: (ByteString) -> Unit,
) {
    var confirmRestore by remember(selected) { mutableStateOf(false) }
    val chosen = history?.firstOrNull { it.id == selected }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (opened == null) "Historial de versiones" else "Versión anterior") },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { InlineMessage(it, kind = MessageKind.Error) }
                if (opened == null) {
                    if (history == null) Text(if (busy) "Cargando…" else "No se pudo cargar el historial.")
                    else if (history.isEmpty()) Text("No hay versiones disponibles.")
                    else history.forEach { revision ->
                        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(revision.clock.millis))
                        TextButton(onClick = { onOpen(revision.id) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                            Text(date + if (revision.isHead) " · versión actual" else " · versión anterior")
                        }
                    }
                } else {
                    Text(opened.title, style = MaterialTheme.typography.titleMedium)
                    if (opened.kind == LocalEntryKind.NOTE) SecretValueCard("Contenido", opened.value, multiline = true, notify = notify)
                    else opened.content?.displayRows()?.forEach { row ->
                        SecretValueCard(row.label, row.value, row.secret, row.multiline, notify)
                    }
                    if (opened.notes.isNotBlank()) SecretValueCard("Notas", opened.notes, multiline = true, notify = notify)
                    if (entry.hasConflict) Text("Resuelve el conflicto antes de restaurar una versión.")
                }
            }
        },
        dismissButton = { TextButton(onClick = if (opened == null) onDismiss else onBack, enabled = !busy) { Text(if (opened == null) "Cerrar" else "Volver") } },
        confirmButton = {
            if (opened != null && selected != null && chosen?.isHead == false && entry.isEditable) {
                TextButton(onClick = { confirmRestore = true }, enabled = !busy) { Text("Restaurar") }
            }
        },
    )
    if (confirmRestore && selected != null) AlertDialog(
        onDismissRequest = { confirmRestore = false },
        title = { Text("¿Restaurar esta versión?") },
        text = { Text("Se guardará como una nueva versión. El historial existente se conservará.") },
        dismissButton = { TextButton(onClick = { confirmRestore = false }) { Text("Cancelar") } },
        confirmButton = { TextButton(onClick = { confirmRestore = false; onRestore(selected) }) { Text("Restaurar") } },
    )
}
