@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package org.kryptopass.android.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.unit.dp
import org.kryptopass.android.BuildConfig
import org.kryptopass.android.R
import org.kryptopass.android.security.ClipboardCleanupPreferences
import org.kryptopass.android.security.ScreenCapturePreferences
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.ui.platform.LocalContext

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.kryptopass.android.vault.FaviconPreferences
import org.kryptopass.android.vault.Favicons

@Composable
fun PreferencesScreen(
    route: UiRoute,
    state: PreviewUiState,
    actions: UiActions,
    settingsScroll: ScrollState = rememberScrollState(),
) {
    val androidContext = LocalContext.current
    val extended = LocalKryptoColors.current
    var clipboardSeconds by remember {
        mutableIntStateOf(ClipboardCleanupPreferences.getSeconds(androidContext))
    }
    var allowScreenshots by remember { mutableStateOf(ScreenCapturePreferences.isAllowed(androidContext)) }
    val pageScroll = if (route.page == Page.SETTINGS) settingsScroll else rememberScrollState()

    PageBody(scrollState = pageScroll) {
        when (route.page) {
            Page.SETTINGS -> {
                // Section 1: Apariencia
                SectionTitle("Apariencia")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Tema de la aplicación", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = extended.textPrimary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Sistema", "Claro", "Oscuro").forEachIndexed { index, title ->
                                KryptoFilterChip(
                                    selected = state.theme == index,
                                    onClick = { state.theme = index },
                                    label = title,
                                )
                            }
                        }
                        ToggleRow(
                            title = "Colores dinámicos Material You",
                            checked = state.dynamicColors,
                            enabled = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S,
                            subtitle = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S)
                                "Usar los colores del sistema en toda la aplicación."
                            else "Disponible a partir de Android 12.",
                            onChecked = { state.dynamicColors = it },
                        )
                    }
                }

                // Section 2: Seguridad y privacidad
                SectionTitle("Seguridad y privacidad")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Protección de la bóveda", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(
                            "La bóveda se bloquea al salir de la aplicación. Para abrir las claves se solicita su contraseña y la autenticación del sistema.",
                            style = MaterialTheme.typography.bodyMedium, color = extended.textSecondary,
                        )
                        ToggleRow(
                            title = s(R.string.allow_screenshots),
                            subtitle = s(if (allowScreenshots) R.string.screenshots_allowed_hint else R.string.screenshots_blocked_hint),
                            checked = allowScreenshots,
                            onChecked = {
                                ScreenCapturePreferences.setAllowed(androidContext, it)
                                allowScreenshots = it
                            },
                        )
                        Text(
                            text = s(R.string.clipboard_cleanup),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = extended.textPrimary,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ClipboardCleanupPreferences.allowedSeconds.forEach { seconds ->
                                val title = if (seconds == ClipboardCleanupPreferences.NEVER) {
                                    s(R.string.clipboard_cleanup_never)
                                } else {
                                    s(R.string.clipboard_cleanup_seconds, seconds)
                                }
                                KryptoFilterChip(
                                    selected = clipboardSeconds == seconds,
                                    onClick = {
                                        clipboardSeconds = seconds
                                        ClipboardCleanupPreferences.setSeconds(androidContext, seconds)
                                    },
                                    label = title,
                                )
                            }
                        }
                        Text(
                            text = s(R.string.clipboard_cleanup_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = extended.textSecondary,
                        )
                        ToggleRow(
                            title = "Mostrar logos de los sitios",
                            subtitle = "Descarga el icono de cada sitio web desde el propio sitio para mostrarlo en tu lista.",
                            checked = FaviconPreferences.isEnabled(androidContext),
                            onChecked = { FaviconPreferences.setEnabled(androidContext, it) },
                        )
                        TextButton(onClick = {
                            Favicons.clear(androidContext)
                            actions.notify("Logos descargados eliminados")
                        }) { Text("Borrar logos descargados") }
                    }
                }

                // Section 3: Configuraciones y atajos
                SectionTitle("Configuraciones y atajos")
                AutofillServiceRow()
                ActionRow("Acerca de KryptoPass", Icons.Outlined.Info, "Versión, licencias y créditos") { actions.open(UiRoute(Page.ABOUT)) }

                // Section 4: Dispositivos y sincronización
                SectionTitle("Dispositivos y sincronización")
                ActionRow("Dispositivos vinculados", Icons.Outlined.Devices, "Equipos autorizados y estado de conexión") { actions.open(UiRoute(Page.DEVICES)) }
                ActionRow("Progreso de sincronización", Icons.Outlined.Sync, "Actividad y resultado de la última sincronización") { actions.open(UiRoute(Page.SYNC_PROGRESS)) }
                SectionTitle("Funciones pendientes")
                ActionRow("Gestionar carpetas", Icons.Outlined.Folder, "Crear y filtrar desde la bóveda; mover desde el detalle") { actions.open(UiRoute(Page.FOLDERS)) }
                ActionRow("Atajos de teclado", Icons.Outlined.Keyboard, "Pendiente en Android") { actions.open(UiRoute(Page.SHORTCUTS)) }
                ActionRow("Servicios online", Icons.Outlined.Language, "Pendiente en Android") { actions.open(UiRoute(Page.ONLINE)) }
                // Section 5: Estados de prueba
                if (BuildConfig.DEBUG) {
                    SectionTitle("Diagnóstico · versión de desarrollo")
                    ActionRow("Verificación de emojis", Icons.Outlined.EmojiEmotions, "Simular la vista de los siete emojis") {
                        actions.open(UiRoute(Page.SAS_PREVIEW))
                    }
                    ActionRow("Diagnóstico de vinculación", Icons.Outlined.Science, "Prueba de Noise y siete emojis con Desktop") {
                        androidContext.startActivity(Intent().setClassName(androidContext, "org.kryptopass.android.pairing.PairingDiagnosticsActivity"))
                    }
                    ActionRow("Pruebas de dispositivos", Icons.Outlined.BugReport, "Claves sintéticas, transporte y mantenimiento") {
                        actions.open(UiRoute(Page.DEVICE_DIAGNOSTICS))
                    }
                    ActionRow("Pantalla de error", Icons.Outlined.ErrorOutline, "Demostración de fallo de conexión") { actions.open(UiRoute(Page.ERROR)) }
                    ActionRow("Bóveda vacía", Icons.Outlined.FolderOpen, "Demostración de estado inicial sin datos") { actions.open(UiRoute(Page.EMPTY)) }
                }
            }
            Page.ONLINE -> {
                var enabled by remember { mutableStateOf(false) }
                ToggleRow(s(R.string.enable_online), enabled, s(R.string.online_privacy_hint)) { enabled = it }
                var services by remember { mutableStateOf("https://keys.openpgp.org/search?q=$\u0024FPR$\u0024") }
                var servers by remember { mutableStateOf("hkps://keys.openpgp.org") }
                FormField(PreviewField(R.string.lookup_services, multiline = true), services, { services = it })
                FormField(PreviewField(R.string.key_servers, multiline = true), servers, { servers = it })
                Text(s(R.string.online_placeholders_hint), style = MaterialTheme.typography.bodySmall)
                KryptoButton(s(R.string.save_preview), onClick = actions.preview, kind = ButtonKind.Primary)
            }
            Page.SHORTCUTS -> {
                InlineMessage(s(R.string.shortcuts_hint))
                listOf(R.string.new_entry to "Ctrl + N", R.string.new_folder to "Ctrl + Shift + N", R.string.search to "Ctrl + F", R.string.edit_entry to "F2", R.string.refresh to "F5", R.string.move_to_trash to "Supr").forEach { (id, shortcut) ->
                    var value by remember { mutableStateOf(shortcut) }
                    FormField(PreviewField(id), value, { value = it })
                }
                KryptoButton(s(R.string.reset_defaults), onClick = actions.preview, kind = ButtonKind.Primary)
            }
            Page.ABOUT -> {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(R.drawable.ic_launcher), null, tint = androidx.compose.ui.graphics.Color.Unspecified, modifier = Modifier.size(88.dp))
                    Text(s(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                    Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelLarge)
                    Text(s(R.string.about_tagline), style = MaterialTheme.typography.bodyLarge)
                }
                InlineMessage(s(R.string.about_preview_hint))
                ValueCard(PreviewField(R.string.license, "GPL-3.0-or-later"), actions)
                ValueCard(PreviewField(R.string.design_reference, "KDE Connect Android · Material 3"), actions)
                Text(s(R.string.kde_attribution), style = MaterialTheme.typography.bodySmall)
            }
            Page.LOCKED -> {
                Spacer(Modifier.height(32.dp))
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    Icon(Icons.Outlined.Lock, null, modifier = Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(s(R.string.locked_title), style = MaterialTheme.typography.headlineMedium)
                    Text(s(R.string.locked_hint), style = MaterialTheme.typography.bodyLarge)
                    KryptoButton(s(R.string.open_preview), Icons.Outlined.LockOpen, onClick = actions.back, kind = ButtonKind.Primary)
                }
            }
            Page.ERROR -> {
                InlineMessage(s(R.string.error_demo_hint), kind = MessageKind.Warning)
                Text(s(R.string.error_message), style = MaterialTheme.typography.headlineSmall)
                Text(s(R.string.error_recovery_hint))
                KryptoButton(s(R.string.retry), Icons.Outlined.Refresh, onClick = actions.preview, kind = ButtonKind.Primary)
                var show by remember { mutableStateOf(false) }
                TextButton(onClick = { show = !show }) { Text(s(R.string.error_details)) }
                if (show) Text(s(R.string.error_details_sample), style = MaterialTheme.typography.bodySmall)
            }
            else -> EmptyPanel(s(R.string.empty_title), s(R.string.empty_hint), s(R.string.new_entry), Icons.Outlined.Add) { actions.open(UiRoute(Page.TYPE_PICKER)) }
        }
    }
}

/**
 * Shows whether KryptoPass is the system autofill service and opens the system setting to pick it.
 * The state is reread whenever the screen resumes, after returning from that setting.
 */
@Composable
private fun AutofillServiceRow() {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(android.view.autofill.AutofillManager::class.java) }
    fun enabled() = runCatching { manager?.hasEnabledAutofillServices() == true }.getOrDefault(false)
    var active by remember { mutableStateOf(enabled()) }
    val supported = remember(manager) { runCatching { manager?.isAutofillSupported == true }.getOrDefault(false) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) active = enabled()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val subtitle = when {
        !supported -> "Este dispositivo no admite servicios de autocompletado."
        active -> "Activo. En los campos de inicio de sesión aparece «Rellenar con KryptoPass»; siempre pide desbloquear."
        else -> "Rellena usuario y contraseña en otras apps y navegadores. Toca para elegir KryptoPass como servicio."
    }
    ActionRow("Autocompletado", Icons.Outlined.Password, subtitle) {
        if (!supported) return@ActionRow
        val settings = Intent(android.provider.Settings.ACTION_SETTINGS)
        // Once selected, the request screen closes at once without showing anything: open Settings instead.
        val intent = if (active) settings else Intent(android.provider.Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE)
            .setData(("package:" + context.packageName).toUri())
        runCatching { context.startActivity(intent) }.onFailure { runCatching { context.startActivity(settings) } }
    }
}
