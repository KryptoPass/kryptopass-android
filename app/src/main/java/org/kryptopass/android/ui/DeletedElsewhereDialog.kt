package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import okio.ByteString
import org.kryptopass.vault.DeletedElsewhere

/** Items another device deleted, which stay on this phone for 30 days in case it should not have. */
@Composable
internal fun DeletedElsewhereDialog(
    items: List<DeletedElsewhere>?,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onRestore: (ByteString) -> Unit,
    onForget: (ByteString) -> Unit,
) {
    val context = LocalContext.current
    var forgetting by remember { mutableStateOf<DeletedElsewhere?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Borrados en otros dispositivos") },
        text = {
            Column(Modifier.heightIn(max = 500.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { InlineMessage(it, kind = MessageKind.Error) }
                if (items == null) { if (busy) Text("Cargando…") }
                else if (items.isEmpty()) Text("No se borró nada en otro dispositivo en los últimos 30 días.")
                else items.forEach { item ->
                    val device = item.deletedBy.hex().uppercase(Locale.ROOT)
                    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(item.deletedAtMillis))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(item.title.ifBlank { "Sin nombre" }, style = MaterialTheme.typography.bodyLarge)
                            Text((getSavedAlias(context, device) ?: ("Dispositivo " + device.take(12))) + " · " + date,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { onRestore(item.version) }, enabled = !busy) { Text("Restaurar") }
                        IconButton(onClick = { forgetting = item }, enabled = !busy) {
                            Icon(Icons.Outlined.DeleteForever, contentDescription = "Eliminar definitivamente")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cerrar") } },
    )
    forgetting?.let { item ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("¿Eliminar definitivamente?") },
            text = { Text("«${item.title.ifBlank { "Sin nombre" }}» ya no se podrá restaurar en este teléfono.") },
            dismissButton = { TextButton(onClick = { forgetting = null }) { Text("Cancelar") } },
            confirmButton = {
                TextButton(onClick = { forgetting = null; onForget(item.version) }) {
                    Text("Eliminar", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
}
