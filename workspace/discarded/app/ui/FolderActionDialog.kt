package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.kryptopass.android.vault.LocalFolder

/** Folder identifiers, not names, are submitted to the vault. */
@Composable
internal fun FolderActionDialog(
    create: Boolean,
    folders: List<LocalFolder>,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (String, String?) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    val validName = name.trim().let { value ->
        value.isNotEmpty() && value.toByteArray(Charsets.UTF_8).size <= 256 && value.none { Character.isISOControl(it) }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (create) "Nueva carpeta" else "Mover elemento") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (create) OutlinedTextField(
                    name, { name = it }, label = { Text("Nombre") }, enabled = !busy,
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Text(if (create) "Crear dentro de" else "Mover a", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                    FolderOption("Sin carpeta", selected == null, !busy) { selected = null }
                    folders.sortedBy { it.path.joinToString(" / ").lowercase() }.forEach { folder ->
                        FolderOption(folder.path.joinToString(" / "), selected == folder.id, !busy) { selected = folder.id }
                    }
                }
                error?.let { InlineMessage(it, kind = MessageKind.Error) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancelar") } },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim(), selected) }, enabled = !busy && (!create || validName)) {
                Text(if (create) "Crear" else "Mover")
            }
        },
    )
}

@Composable
private fun FolderOption(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Text(label, modifier = Modifier.weight(1f))
    }
}
