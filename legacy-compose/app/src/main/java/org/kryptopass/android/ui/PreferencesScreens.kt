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

@Composable
fun PreferencesScreen(route: UiRoute, state: PreviewUiState, actions: UiActions) {
    PageBody {
        when (route.page) {
            Page.SETTINGS -> {
                SectionTitle(s(R.string.appearance))
                listOf(R.string.follow_system, R.string.light_theme, R.string.dark_theme).forEachIndexed { index, title -> ChoiceRow(s(title), state.theme == index) { state.theme = index } }
                ToggleRow(s(R.string.dynamic_colors), state.dynamicColors, s(R.string.dynamic_colors_hint)) { state.dynamicColors = it }
                HorizontalDivider()
                SectionTitle(s(R.string.privacy))
                Text(s(R.string.clipboard_cleanup), style = MaterialTheme.typography.bodyLarge)
                ChoiceOptions(listOf(s(R.string.disabled), s(R.string.seconds_15), s(R.string.seconds_30), s(R.string.seconds_60)))
                Text(s(R.string.preferences_demo_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ActionRow(s(R.string.online_services), Icons.Outlined.Language) { actions.open(UiRoute(Page.ONLINE)) }
                ActionRow(s(R.string.shortcuts), Icons.Outlined.Keyboard) { actions.open(UiRoute(Page.SHORTCUTS)) }
                ActionRow(s(R.string.about), Icons.Outlined.Info) { actions.open(UiRoute(Page.ABOUT)) }
                SectionTitle(s(R.string.preview_states))
                ActionRow(s(R.string.locked), Icons.Outlined.Lock) { actions.open(UiRoute(Page.LOCKED)) }
                ActionRow(s(R.string.error_title), Icons.Outlined.ErrorOutline) { actions.open(UiRoute(Page.ERROR)) }
                ActionRow(s(R.string.empty_title), Icons.Outlined.Inbox) { actions.open(UiRoute(Page.EMPTY)) }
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
