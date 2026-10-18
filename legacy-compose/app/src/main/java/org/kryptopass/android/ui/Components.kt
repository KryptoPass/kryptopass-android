package org.kryptopass.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import org.kryptopass.android.R

data class UiActions(
    val open: (UiRoute) -> Unit, val back: () -> Unit, val preview: () -> Unit,
    val saveEntry: (UiRoute, PreviewEntry) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IconHint(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

@Composable
fun HintIconButton(label: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    IconHint(label) {
        IconButton(onClick = onClick, modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
            Icon(icon, contentDescription = label)
        }
    }
}

@Composable
fun HintIconToggleButton(label: String, icon: ImageVector, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    IconHint(label) {
        IconToggleButton(checked = checked, onCheckedChange = onCheckedChange, modifier = Modifier.size(48.dp)) {
            Icon(icon, contentDescription = label)
        }
    }
}

@Composable
fun PageBody(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp), content = content,
        )
    }
}

@Composable
fun SectionTitle(label: String) {
    Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() })
}

@Composable
fun InfoCard(text: String, warning: Boolean = false) {
    Surface(shape = MaterialTheme.shapes.large,
        color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(if (warning) Icons.Outlined.WarningAmber else Icons.Outlined.Info, contentDescription = null)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
fun ActionRow(title: String, icon: ImageVector = Icons.Outlined.ChevronRight, subtitle: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    )
}

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChecked).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun ChoiceRow(title: String, selected: Boolean, subtitle: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun FormField(field: PreviewField, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value, onValueChange = onValue,
        label = { Text(field.customLabel ?: s(field.label)) },
        modifier = modifier.fillMaxWidth(),
        singleLine = !field.multiline,
        minLines = if (field.multiline) 3 else 1,
        visualTransformation = if (field.secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (field.secret) {{ HintIconButton(
            s(if (visible) R.string.hide_field else R.string.show_field, s(field.label)),
            if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
        ) { visible = !visible } }} else null,
    )
}

@Composable
fun ValueCard(field: PreviewField, actions: UiActions) {
    var visible by remember(field) { mutableStateOf(false) }
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(field.customLabel ?: s(field.label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text(if (field.secret && !visible) "••••••••••••" else field.value.ifEmpty { "—" },
                    style = MaterialTheme.typography.bodyLarge,
                    fontFamily = if (field.secret) FontFamily.Monospace else FontFamily.Default)
            }
            if (field.secret) HintIconButton(
                s(if (visible) R.string.hide_field else R.string.show_field, field.customLabel ?: s(field.label)),
                if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
            ) { visible = !visible }
            HintIconButton(s(R.string.copy_field, field.customLabel ?: s(field.label)), Icons.Outlined.ContentCopy, onClick = actions.preview)
        }
    }
}

@Composable
fun KindBadge(kind: EntryKind, modifier: Modifier = Modifier, appearance: EntryAppearance = EntryAppearance()) {
    val icon = when (appearance.icon) {
        "shield" -> Icons.Outlined.Shield; "folder" -> Icons.Outlined.Folder
        "work" -> Icons.Outlined.WorkOutline; "home" -> Icons.Outlined.Home
        "star" -> Icons.Outlined.StarOutline; "key" -> Icons.Outlined.Key
        else -> kind.icon
    }
    Surface(modifier.size(48.dp).testTag("entry-badge"), shape = MaterialTheme.shapes.large,
        color = appearance.color?.let { Color(it).copy(alpha = .22f) } ?: MaterialTheme.colorScheme.secondaryContainer) {
        Box(contentAlignment = Alignment.Center) {
            if (appearance.image.isNotEmpty()) Image(painterResource(R.drawable.ic_launcher), null, modifier = Modifier.size(32.dp))
            else Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
fun PrimaryButton(label: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        if (icon != null) { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label)
    }
}

@Composable
fun EmptyPanel(title: String, message: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(Icons.Outlined.Inventory2, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(message, style = MaterialTheme.typography.bodyMedium)
        FilledTonalButton(onClick = onAction) { Text(action) }
    }
}

@Composable
fun ConfirmDialog(title: String, message: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
        title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s(R.string.cancel)) } })
}

@Composable
fun SearchField(value: String, onValue: (String) -> Unit) {
    OutlinedTextField(value, onValue, modifier = Modifier.fillMaxWidth(), singleLine = true,
        label = { Text(s(R.string.search)) }, leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
        trailingIcon = if (value.isNotEmpty()) {{ HintIconButton(s(R.string.clear_search), Icons.Outlined.Close) { onValue("") } }} else null)
}
