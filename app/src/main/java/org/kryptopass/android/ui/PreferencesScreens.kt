package org.kryptopass.android.ui

import androidx.compose.foundation.layout.*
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

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Composable
fun PreferencesScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    val extended = LocalKryptoColors.current
    var biometricEnabled by remember { mutableStateOf(true) }
    var clipboardIndex by remember { mutableIntStateOf(1) } // 30s

    PageBody {
        when (route.page) {
            Page.SETTINGS -> {
                // Section 1: Apariencia
                SectionTitle("Apariencia")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Tema de la aplicación", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = extended.textPrimary)
                        Row(
                            modifier = Modifier.fillMaxWidth().background(Color(0xFF141318), RoundedCornerShape(12.dp)).padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf("Sistema", "Claro", "Oscuro").forEachIndexed { index, title ->
                                val selected = state.theme == index
                                Surface(
                                    onClick = { state.theme = index },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) Color(0xFF3B445B) else Color.Transparent,
                                    modifier = Modifier.weight(1f).height(38.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) Color(0xFFEFF0F1) else extended.textSecondary,
                                        )
                                    }
                                }
                            }
                        }
                        ToggleRow(
                            title = "Colores dinámicos Material You",
                            checked = state.dynamicColors,
                            onChecked = { state.dynamicColors = it },
                        )
                    }
                }

                // Section 2: Seguridad y privacidad
                SectionTitle("Seguridad y privacidad")
                KryptoCard {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        ToggleRow(
                            title = "Desbloqueo biométrico con huella",
                            checked = biometricEnabled,
                            onChecked = { biometricEnabled = it },
                        )
                        Text("Limpieza automática del portapapeles", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = extended.textPrimary)
                        Row(
                            modifier = Modifier.fillMaxWidth().background(Color(0xFF141318), RoundedCornerShape(12.dp)).padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf("15s", "30s", "60s", "Nunca").forEachIndexed { index, title ->
                                val selected = clipboardIndex == index
                                Surface(
                                    onClick = { clipboardIndex = index },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (selected) Color(0xFF3B445B) else Color.Transparent,
                                    modifier = Modifier.weight(1f).height(38.dp),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) Color(0xFFEFF0F1) else extended.textSecondary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Section 3: Configuraciones y atajos
                SectionTitle("Configuraciones y atajos")
                ActionRow("Atajos de teclado", Icons.Outlined.Keyboard, "Comandos rápidos para teclado físico") { actions.open(UiRoute(Page.SHORTCUTS)) }
                ActionRow("Servicios online", Icons.Outlined.Language, "Servidores de claves y consultas externas") { actions.open(UiRoute(Page.ONLINE)) }
                ActionRow("Acerca de KryptoPass", Icons.Outlined.Info, "Versión, licencias y créditos") { actions.open(UiRoute(Page.ABOUT)) }

                // Section 4: Estados de prueba
                SectionTitle("Estados de prueba")
                ActionRow("Pantalla de bloqueo", Icons.Outlined.Lock, "Simula estado bloqueado") { actions.open(UiRoute(Page.LOCKED)) }
                ActionRow("Estado de error", Icons.Outlined.ErrorOutline, "Simula fallo crítico") { actions.open(UiRoute(Page.ERROR)) }
                ActionRow("Bóveda vacía", Icons.Outlined.Inbox, "Simula estado sin elementos") { actions.open(UiRoute(Page.EMPTY)) }
                Spacer(Modifier.height(88.dp))
            }
            Page.ONLINE -> {
                var enabled by remember { mutableStateOf(false) }
                ToggleRow(s(R.string.enable_online), enabled, s(R.string.online_privacy_hint)) { enabled = it }
                var services by remember { mutableStateOf("https://keys.openpgp.org/search?q=$\u0024FPR$\u0024") }
                var servers by remember { mutableStateOf("hkps://keys.openpgp.org") }
                FormField(PreviewField(R.string.lookup_services, multiline = true), services, { services = it })
                FormField(PreviewField(R.string.key_servers, multiline = true), servers, { servers = it })
                Text(s(R.string.online_placeholders_hint), style = MaterialTheme.typography.bodySmall)
                PrimaryButton(s(R.string.save_preview), onClick = actions.preview)
            }
            Page.SHORTCUTS -> {
                InfoCard(s(R.string.shortcuts_hint))
                listOf(R.string.new_entry to "Ctrl + N", R.string.new_folder to "Ctrl + Shift + N", R.string.search to "Ctrl + F", R.string.edit_entry to "F2", R.string.refresh to "F5", R.string.move_to_trash to "Supr").forEach { (id, shortcut) ->
                    var value by remember { mutableStateOf(shortcut) }
                    FormField(PreviewField(id), value, { value = it })
                }
                PrimaryButton(s(R.string.reset_defaults), onClick = actions.preview)
            }
            Page.ABOUT -> {
                Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(R.drawable.ic_launcher), null, tint = androidx.compose.ui.graphics.Color.Unspecified, modifier = Modifier.size(88.dp))
                    Text(s(R.string.app_name), style = MaterialTheme.typography.headlineLarge)
                    Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.labelLarge)
                    Text(s(R.string.about_tagline), style = MaterialTheme.typography.bodyLarge)
                }
                InfoCard(s(R.string.about_preview_hint))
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
                    PrimaryButton(s(R.string.open_preview), Icons.Outlined.LockOpen, onClick = actions.back)
                }
            }
            Page.ERROR -> {
                InfoCard(s(R.string.error_demo_hint), warning = true)
                Text(s(R.string.error_message), style = MaterialTheme.typography.headlineSmall)
                Text(s(R.string.error_recovery_hint))
                PrimaryButton(s(R.string.retry), Icons.Outlined.Refresh, onClick = actions.preview)
                var show by remember { mutableStateOf(false) }
                TextButton(onClick = { show = !show }) { Text(s(R.string.error_details)) }
                if (show) Text(s(R.string.error_details_sample), style = MaterialTheme.typography.bodySmall)
            }
            else -> EmptyPanel(s(R.string.empty_title), s(R.string.empty_hint), s(R.string.new_entry)) { actions.open(UiRoute(Page.TYPE_PICKER)) }
        }
    }
}
