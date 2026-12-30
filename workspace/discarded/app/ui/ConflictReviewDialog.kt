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
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.kryptopass.android.vault.ConflictReview

@Composable
internal fun ConflictReviewDialog(
    review: ConflictReview?,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSave: (Map<String, Int>) -> Unit,
) {
    val choices = remember(review) { mutableStateMapOf<String, Int>() }
    val revealed = remember(review) { mutableStateMapOf<String, Boolean>() }
    val complete = review != null && review.rows.all { choices[it.key] != null || it.suggested != null }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Resolver conflicto") },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                error?.let { InlineMessage(it, kind = MessageKind.Error) }
                if (review == null) Text(if (busy) "Abriendo versiones…" else "No se pudieron abrir las versiones.")
                else {
                    Text("Compara las versiones y elige qué conservar en cada diferencia.")
                    if (review.rows.isEmpty()) Text("Las versiones tienen el mismo contenido.")
                    review.rows.forEach { row ->
                        KryptoCard {
                            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(row.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    if (row.concealed) TextButton(onClick = { revealed[row.key] = revealed[row.key] != true }) {
                                        Text(if (revealed[row.key] == true) "Ocultar" else "Mostrar")
                                    }
                                }
                                listOf(row.first, row.second).forEachIndexed { index, value ->
                                    val display = if (row.concealed && revealed[row.key] != true) "••••••••" else value.ifEmpty { "(vacío)" }
                                    val selected = (choices[row.key] ?: row.suggested) == index
                                    Row(
                                        Modifier.fillMaxWidth().selectable(selected, enabled = !busy, role = Role.RadioButton,
                                            onClick = { choices[row.key] = index }).padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = selected, onClick = null, enabled = !busy)
                                        Text("Versión ${index + 1}: $display", Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancelar") } },
        confirmButton = { TextButton(onClick = { onSave(choices.toMap()) }, enabled = !busy && complete) { Text("Guardar combinación") } },
    )
}
