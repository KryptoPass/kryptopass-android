package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
            verticalArrangement = Arrangement.spacedBy(16.dp), content = content,
        )
    }
}

@Composable
fun SectionTitle(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { heading() }.padding(top = 8.dp, bottom = 4.dp),
    )
}

@Composable
fun InfoCard(text: String, warning: Boolean = false) {
    val borderColor = if (warning) Color(0xFFF59E0B) else Color(0xFF3B82F6)
    val bgColor = if (warning) Color(0xFF291B05) else Color(0xFF0F1E36)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor.copy(alpha = 0.6f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                if (warning) Icons.Outlined.WarningAmber else Icons.Outlined.Info,
                contentDescription = null,
                tint = borderColor,
                modifier = Modifier.size(22.dp),
            )
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFEFF0F1))
        }
    }
}

@Composable
fun KryptoCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    border: BorderStroke? = null,
    containerColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val extended = LocalKryptoColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor ?: extended.cardBackground,
        border = border ?: BorderStroke(1.dp, extended.cardBorder),
        onClick = onClick ?: {},
        enabled = onClick != null,
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun KindIconBox(
    kind: EntryKind,
    modifier: Modifier = Modifier,
    customColor: Long? = null,
    customIcon: String = "",
) {
    val brand = customColor?.let { Color(it) } ?: kind.brandColor
    val icon = when (customIcon) {
        "shield" -> Icons.Outlined.Shield; "folder" -> Icons.Outlined.Folder
        "work" -> Icons.Outlined.WorkOutline; "home" -> Icons.Outlined.Home
        "star" -> Icons.Outlined.StarOutline; "key" -> Icons.Outlined.Key
        else -> kind.icon
    }
    Surface(
        modifier = modifier.size(46.dp),
        shape = RoundedCornerShape(14.dp),
        color = brand.copy(alpha = 0.16f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = brand, modifier = Modifier.size(24.dp))
        }
    }
}

@Composable
fun KindBadge(kind: EntryKind, modifier: Modifier = Modifier, appearance: EntryAppearance = EntryAppearance()) {
    KindIconBox(
        kind = kind,
        modifier = modifier,
        customColor = appearance.color,
        customIcon = appearance.icon,
    )
}

@Composable
fun KryptoFab(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = Color(0xFF3B7BFF),
        shadowElevation = 6.dp,
        modifier = modifier.size(58.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Add, contentDescription = s(R.string.new_entry), tint = Color.White, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
fun ActionRow(title: String, icon: ImageVector = Icons.Outlined.ChevronRight, subtitle: String? = null, onClick: () -> Unit) {
    val extended = LocalKryptoColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = extended.cardBackground,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (icon != Icons.Outlined.ChevronRight) {
                Icon(icon, contentDescription = null, tint = extended.textSecondary, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = extended.textPrimary)
                if (subtitle != null) {
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
                }
            }
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = extended.textSecondary, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChecked: (Boolean) -> Unit) {
    val extended = LocalKryptoColors.current
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChecked).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = extended.textPrimary)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun ChoiceRow(title: String, selected: Boolean, subtitle: String? = null, onClick: () -> Unit) {
    val extended = LocalKryptoColors.current
    Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, color = extended.textPrimary)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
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
        shape = RoundedCornerShape(14.dp),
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
    val extended = LocalKryptoColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = extended.cardBackground,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(field.customLabel ?: s(field.label), style = MaterialTheme.typography.labelMedium, color = extended.textSecondary)
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (field.secret && !visible) "••••••••••••" else field.value.ifEmpty { "—" },
                    style = MaterialTheme.typography.bodyLarge,
                    color = extended.textPrimary,
                    fontFamily = if (field.secret || field.multiline) FontFamily.Monospace else FontFamily.Default,
                )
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
fun TotpDisplayCard(code: String = "123 456", progress: Float = 0.7f, actions: UiActions) {
    val extended = LocalKryptoColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = extended.totpCardBackground,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Código de ejemplo", style = MaterialTheme.typography.labelMedium, color = Color(0xFF93C5FD))
            Text(
                text = code,
                style = MaterialTheme.typography.headlineLarge.copy(fontSize = 32.sp, letterSpacing = 4.sp),
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = Color.White,
            )
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = Color(0xFF3B7BFF),
                trackColor = Color(0xFF334155),
            )
            Text(
                "Vista estática. No es un código de autenticación válido.",
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFF94A3B8),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = actions.preview,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF475569)),
                ) {
                    Icon(Icons.Outlined.QrCode, null, modifier = Modifier.size(18.dp), tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text("Ver código QR", color = Color.White)
                }
                OutlinedButton(
                    onClick = actions.preview,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color(0xFF475569)),
                ) {
                    Icon(Icons.Outlined.ContentCopy, null, modifier = Modifier.size(18.dp), tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text("Copiar semilla", color = Color.White)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypeChooserBottomSheet(
    onDismissRequest: () -> Unit,
    onSelectKind: (EntryKind) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val extended = LocalKryptoColors.current

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        containerColor = extended.cardBackground,
        dragHandle = {
            Surface(
                modifier = Modifier.padding(top = 12.dp, bottom = 8.dp).size(width = 36.dp, height = 4.dp),
                shape = RoundedCornerShape(2.dp),
                color = extended.cardBorder,
            ) {}
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = 28.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "Nuevo elemento",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = extended.textPrimary,
                    )
                    Text(
                        text = "¿Qué deseas guardar en tu bóveda?",
                        style = MaterialTheme.typography.bodySmall,
                        color = extended.textSecondary,
                    )
                }
                IconButton(onClick = onDismissRequest) {
                    Icon(Icons.Outlined.Close, contentDescription = "Cerrar", tint = extended.textSecondary)
                }
            }

            HorizontalDivider(color = extended.cardBorder, thickness = 1.dp, modifier = Modifier.padding(vertical = 8.dp))

            // 9 Kinds List
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EntryKind.entries.forEach { kind ->
                    Surface(
                        onClick = { onSelectKind(kind) },
                        shape = RoundedCornerShape(16.dp),
                        color = extended.cardBackground,
                        border = BorderStroke(1.dp, extended.cardBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            KindIconBox(kind)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = s(kind.title),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = extended.textPrimary,
                                )
                                Text(
                                    text = kind.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extended.textSecondary,
                                )
                            }
                            Icon(
                                Icons.Outlined.ChevronRight,
                                contentDescription = null,
                                tint = extended.textSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PrimaryButton(label: String, icon: ImageVector? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B7BFF)),
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)) }
        Text(label, fontWeight = FontWeight.SemiBold)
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
    val extended = LocalKryptoColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        singleLine = true,
        placeholder = { Text("Buscar", color = extended.textSecondary) },
        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, tint = extended.textSecondary) },
        trailingIcon = if (value.isNotEmpty()) {{ HintIconButton(s(R.string.clear_search), Icons.Outlined.Close) { onValue("") } }} else null,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = extended.accent,
            unfocusedBorderColor = extended.cardBorder,
        ),
    )
}

