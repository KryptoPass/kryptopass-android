package org.kryptopass.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.kryptopass.devicecore.DeviceId

/** Explicit debug laboratory: all key material and generated values are public fixtures. */
@Composable
fun SyntheticSyncPanel(deviceId: DeviceId, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val backend = remember(context) { SyntheticSyncBridgeProvider.get(context) }
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<SyntheticSyncSnapshot?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var foreground by remember { mutableStateOf(true) }
    var generation by remember { mutableStateOf(0L) }

    fun run(action: String, recordId: String? = null) {
        val isRead = action == "read"
        if (busy || !foreground || (isRead && reading)) return
        val current = if (isRead) generation else ++generation
        if (isRead) reading = true else {
            busy = true
            error = null
        }
        backend?.run(deviceId, action, recordId) { result, failure ->
            if (isRead) reading = false
            if (foreground && current == generation) {
                if (!isRead) busy = false
                if (result != null) snapshot = result
                if (failure != null) error = failure
            }
        } ?: run { reading = false; busy = false; error = "Prueba no disponible en esta versión." }
    }

    DisposableEffect(lifecycle, deviceId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                foreground = false
                generation++
                busy = false
                snapshot = null
            } else if (event == Lifecycle.Event.ON_START) foreground = true
        }
        lifecycle.lifecycle.addObserver(observer)
        val job = scope.launch {
            while (isActive) {
                run("read")
                delay(1_500)
            }
        }
        onDispose { foreground = false; generation++; snapshot = null; job.cancel(); lifecycle.lifecycle.removeObserver(observer) }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Prueba de sincronización") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Bóveda separada con una clave de prueba conocida. Solo admite datos sintéticos.")
                Text(snapshot?.phase ?: "Consultando…")
                if (snapshot?.automaticRounds == true) Text("Modo: automático")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (snapshot?.enabled != true) {
                    Button(onClick = { run("enable") }, enabled = !busy) { Text("Activar prueba de Sync") }
                } else {
                    Text("Revisiones guardadas: ${snapshot?.revisionCount ?: 0}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { run("create") }, enabled = !busy) { Text("Crear prueba") }
                        TextButton(onClick = { run("sync") }, enabled = !busy) { Text("Sincronizar") }
                    }
                    snapshot?.entries.orEmpty().forEach { entry ->
                        KryptoCard {
                            Text(entry.title, style = MaterialTheme.typography.titleSmall)
                            when {
                                entry.isTombstone -> Text("Borrado conservado")
                                !entry.contentSupported -> Text("Contenido no compatible; conservado")
                                else -> { Text(entry.username); Text(entry.password.ifEmpty { entry.value }) }
                            }
                            if (entry.hasConflict) Text("Conflicto: se conservan ambas versiones")
                            if (entry.isEditable) Row {
                                TextButton(onClick = { run("edit", entry.id) }, enabled = !busy) { Text("Editar prueba") }
                                TextButton(onClick = { run("delete", entry.id) }, enabled = !busy) { Text("Eliminar prueba") }
                            }
                        }
                    }
                    if (snapshot?.entries.isNullOrEmpty()) Text("Aún no hay credenciales de prueba. Activa la prueba también en Desktop y pulsa Sincronizar.")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cerrar") } },
    )
}
