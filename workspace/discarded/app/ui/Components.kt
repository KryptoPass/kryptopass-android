package org.kryptopass.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource as s
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.kryptopass.android.R

data class UiActions(
    val open: (UiRoute) -> Unit, val back: () -> Unit, val preview: () -> Unit,
    val saveEntry: (UiRoute, PreviewEntry) -> Unit,
    val notify: (String) -> Unit = {},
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
fun HintIconButton(
    label: String, icon: ImageVector, modifier: Modifier = Modifier,
    enabled: Boolean = true, onClick: () -> Unit,
) {
    IconHint(label) {
        IconButton(onClick = onClick, enabled = enabled, modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)) {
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

/** The layout scale of every screen. Screens use these instead of their own numbers. */
object KryptoSpacing {
    /** Left and right margin of a page. */
    val page = 20.dp
    val pageTop = 12.dp
    val pageBottom = 24.dp
    /** Bottom room for a floating action button over a list. */
    val fabClearance = 112.dp
    /** Between sibling blocks: cards, sections, list rows. */
    val gap = 12.dp
    /** Inside a card, around its content. */
    val card = 16.dp
    /** Between the parts of a row inside a card (icon, text, trailing). */
    val rowContent = 12.dp
    val maxPageWidth = 720.dp
}

/** A scrolling page: the one container for forms, settings and detail screens. */
@Composable
fun PageBody(
    scrollState: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = KryptoSpacing.maxPageWidth).fillMaxWidth().verticalScroll(scrollState).padding(
                start = KryptoSpacing.page, end = KryptoSpacing.page,
                top = KryptoSpacing.pageTop, bottom = KryptoSpacing.pageBottom,
            ),
            verticalArrangement = Arrangement.spacedBy(KryptoSpacing.gap), content = content,
        )
    }
}

/** A lazy page: the one container for long lists. Same margins and gaps as [PageBody]. */
@Composable
fun PageList(
    modifier: Modifier = Modifier.fillMaxSize(),
    state: LazyListState = rememberLazyListState(),
    bottomInset: Dp = KryptoSpacing.pageBottom,
    content: LazyListScope.() -> Unit,
) {
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = KryptoSpacing.maxPageWidth).fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(
                start = KryptoSpacing.page, end = KryptoSpacing.page,
                top = KryptoSpacing.pageTop, bottom = bottomInset,
            ),
            verticalArrangement = Arrangement.spacedBy(KryptoSpacing.gap),
            content = content,
        )
    }
}

@Composable
fun SectionTitle(label: String, color: Color? = null) {
    val extended = LocalKryptoColors.current
    Text(
        text = label,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        color = color ?: extended.textPrimary,
        modifier = Modifier.semantics { heading() }.padding(top = 8.dp, bottom = 4.dp),
    )
}

/** What an [InlineMessage] says: [Info] explains, [Warning] asks for care, [Error] reports something that failed. */
enum class MessageKind { Info, Warning, Error }

/** The one optional button of an [InlineMessage], usually "Reintentar". */
data class MessageAction(val label: String, val onClick: () -> Unit)

/**
 * The app's one way to show a message inside a screen: a tinted card with an icon, never loose
 * text on the background. It stays until the cause goes away, so errors do not depend on a timer.
 * Errors and warnings are announced by screen readers when they appear.
 */
@Composable
fun InlineMessage(
    text: String,
    modifier: Modifier = Modifier,
    kind: MessageKind = MessageKind.Info,
    title: String? = null,
    action: MessageAction? = null,
) {
    val colors = LocalKryptoColors.current
    val tint = when (kind) {
        MessageKind.Info -> colors.accent
        MessageKind.Warning -> if (colors.isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
        MessageKind.Error -> lerp(MaterialTheme.colorScheme.error, colors.textPrimary, 0.2f)
    }
    val icon = when (kind) {
        MessageKind.Info -> Icons.Outlined.Info
        MessageKind.Warning -> Icons.Outlined.WarningAmber
        MessageKind.Error -> Icons.Outlined.ErrorOutline
    }
    val announce = if (kind == MessageKind.Info) modifier else modifier.semantics { liveRegion = LiveRegionMode.Polite }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = lerp(colors.cardBackground, tint, 0.12f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
        modifier = announce.fillMaxWidth(),
    ) {
        Column(Modifier.padding(KryptoSpacing.card), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(KryptoSpacing.rowContent)) {
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (title != null) {
                        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    }
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                }
            }
            if (action != null) {
                TextButton(
                    onClick = action.onClick,
                    modifier = Modifier.align(Alignment.End),
                    colors = ButtonDefaults.textButtonColors(contentColor = tint),
                ) { Text(action.label, fontWeight = FontWeight.Medium) }
            }
        }
    }
}

@Composable
fun KryptoCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    border: BorderStroke? = null,
    containerColor: Color? = null,
    contentPadding: PaddingValues = PaddingValues(KryptoSpacing.card),
    content: @Composable ColumnScope.() -> Unit,
) {
    val extended = LocalKryptoColors.current
    val cardContent: @Composable () -> Unit = { Column(Modifier.padding(contentPadding), content = content) }
    if (onClick == null) {
        Surface(
            modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
            color = containerColor ?: extended.cardBackground,
            border = border ?: BorderStroke(1.dp, extended.cardBorder), content = cardContent,
        )
    } else {
        Surface(
            onClick = onClick, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
            color = containerColor ?: extended.cardBackground,
            border = border ?: BorderStroke(1.dp, extended.cardBorder), content = cardContent,
        )
    }
}

/** A field card (label, value, trailing action): a little less padding on the action side. */
val FieldCardPadding = PaddingValues(start = KryptoSpacing.card, top = 12.dp, end = 6.dp, bottom = 12.dp)

/** A card whose content is one row (icon or badge, text, trailing). Entries, keys and devices use it. */
@Composable
fun KryptoRowCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    KryptoCard(modifier = modifier, onClick = onClick) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(KryptoSpacing.rowContent),
            content = content,
        )
    }
}

data class KindPalette(val bgDark: Color, val fgDark: Color, val bgLight: Color, val fgLight: Color)

val KindPalettes = mapOf(
    EntryKind.LOGIN to KindPalette(Color(0xFF1A2E4C), Color(0xFF60A5FA), Color(0xFFDBEAFE), Color(0xFF1D4ED8)),
    EntryKind.NOTE to KindPalette(Color(0xFF3D2A08), Color(0xFFFBBF24), Color(0xFFFEF3C7), Color(0xFFB45309)),
    EntryKind.CARD to KindPalette(Color(0xFF064030), Color(0xFF34D399), Color(0xFFD1FAE5), Color(0xFF047857)),
    EntryKind.TOTP to KindPalette(Color(0xFF32164A), Color(0xFFC084FC), Color(0xFFF3E8FF), Color(0xFF7E22CE)),
    EntryKind.WIFI to KindPalette(Color(0xFF113847), Color(0xFF38BDF8), Color(0xFFCFFAFE), Color(0xFF0369A1)),
    EntryKind.SSH to KindPalette(Color(0xFF1E293B), Color(0xFF94A3B8), Color(0xFFE2E8F0), Color(0xFF334155)),
    EntryKind.LICENSE to KindPalette(Color(0xFF3D1428), Color(0xFFFB7185), Color(0xFFFFE4E6), Color(0xFFBE123C)),
    EntryKind.IDENTITY to KindPalette(Color(0xFF24154D), Color(0xFF818CF8), Color(0xFFE0E7FF), Color(0xFF4338CA)),
    EntryKind.CUSTOM to KindPalette(Color(0xFF27272A), Color(0xFFA1A1AA), Color(0xFFF4F4F5), Color(0xFF52525B)),
)

val FolderPalette = KindPalette(Color(0xFF3D2A08), Color(0xFFF59E0B), Color(0xFFFEF3C7), Color(0xFFD97706))

@Composable
fun KindBadge(
    kind: EntryKind?,
    modifier: Modifier = Modifier,
    appearance: EntryAppearance = EntryAppearance(),
    title: String? = null,
    size: androidx.compose.ui.unit.Dp = 48.dp,
    radius: androidx.compose.ui.unit.Dp = 14.dp,
    isFolder: Boolean = false,
) {
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    val isGoogle = !isFolder && appearance.themeIcon == null && (
        appearance.image == "kp-google" ||
        appearance.icon == "kp-google" ||
        appearance.favicon.contains("google", ignoreCase = true) ||
        (title != null && (title.contains("correo", ignoreCase = true) || title.contains("google", ignoreCase = true)))
    )
    val hasFavicon = !isFolder && (isGoogle || appearance.favicon.isNotEmpty())

    val palette = if (isFolder) FolderPalette else KindPalettes[kind] ?: KindPalettes.getValue(EntryKind.LOGIN)
    val customCol = appearance.color?.let { Color(it.toInt()) }
    val badgeBg = when {
        hasFavicon -> Color.White
        customCol != null -> if (isDark) customCol.copy(alpha = 0.25f) else customCol.copy(alpha = 0.16f)
        isDark -> palette.bgDark
        else -> palette.bgLight
    }
    val badgeFg = when {
        customCol != null -> customCol
        isDark -> palette.fgDark
        else -> palette.fgLight
    }

    val icon = when {
        isFolder -> Icons.Outlined.Folder
        appearance.themeIcon != null -> appearance.themeIcon
        appearance.icon == "shield" -> Icons.Outlined.Shield
        appearance.icon == "folder" -> Icons.Outlined.Folder
        appearance.icon == "work" -> Icons.Outlined.WorkOutline
        appearance.icon == "home" -> Icons.Outlined.Home
        appearance.icon == "star" -> Icons.Outlined.StarOutline
        appearance.icon == "key" -> Icons.Outlined.Key
        kind != null -> kind.icon
        else -> Icons.Outlined.AccountCircle
    }
    Surface(
        modifier = modifier.size(size),
        shape = RoundedCornerShape(radius),
        color = badgeBg,
        border = if (hasFavicon && !isDark) BorderStroke(1.dp, Color(0xFFE2E8F0)) else null,
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (isGoogle) {
                Image(
                    painter = painterResource(R.drawable.ic_google_logo),
                    contentDescription = "Google",
                    modifier = Modifier.size(size * 0.62f),
                )
            } else if (hasFavicon) {
                Icon(
                    Icons.Outlined.Language,
                    contentDescription = null,
                    tint = Color(0xFF3B82F6),
                    modifier = Modifier.size(size * 0.58f),
                )
            } else {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = badgeFg,
                    modifier = Modifier.size(size * 0.52f),
                )
            }
        }
    }
}

@Composable
fun KindIconBox(
    kind: EntryKind,
    modifier: Modifier = Modifier,
    customColor: Long? = null,
    customIcon: String = "",
) {
    KindBadge(kind = kind, modifier = modifier, appearance = EntryAppearance(icon = customIcon, color = customColor))
}

@Composable
fun KryptoFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    val extended = LocalKryptoColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (selected) extended.chipSelectedBackground else Color.Transparent,
        border = if (selected) null else BorderStroke(1.dp, extended.cardBorder),
        modifier = modifier.heightIn(min = 40.dp).semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (selected) extended.chipSelectedText else extended.accent,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (selected) extended.chipSelectedText else extended.textPrimary,
            )
        }
    }
}

@Composable
fun KryptoFab(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.Add,
    contentDescription: String? = null,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primary,
        shadowElevation = 6.dp,
        modifier = modifier.size(58.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = contentDescription ?: s(R.string.new_entry), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(28.dp))
        }
    }
}

@Composable
fun ActionRow(
    title: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    iconTint: Color? = null,
    onClick: () -> Unit,
) {
    val extended = LocalKryptoColors.current
    KryptoRowCard(onClick = onClick) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = iconTint ?: extended.textPrimary,
                modifier = Modifier.size(24.dp),
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontSize = 15.sp,
                fontWeight = FontWeight.Normal,
                color = extended.textPrimary,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 13.sp,
                    color = extended.textSecondary,
                )
            }
        }
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = extended.textSecondary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, enabled: Boolean = true, onChecked: (Boolean) -> Unit) {
    val extended = LocalKryptoColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChecked).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) extended.textPrimary else extended.textPrimary.copy(alpha = 0.5f),
            )
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
fun ChoiceRow(title: String, selected: Boolean, subtitle: String? = null, onClick: () -> Unit) {
    val extended = LocalKryptoColors.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        RadioButton(selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(title, color = extended.textPrimary)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = extended.textSecondary)
        }
    }
}

@Composable
fun KryptoAssistChip(
    text: String,
    icon: ImageVector? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconColor: Color? = null,
) {
    val extended = LocalKryptoColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = iconColor ?: extended.accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            Text(
                text = text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = extended.textPrimary,
            )
        }
    }
}

@Composable
fun FormField(
    field: PreviewField, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, error: String? = null,
) {
    var visible by remember { mutableStateOf(false) }
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark
    val containerBg = if (isDark) Color(0xFF202024) else Color.White
    val normalBorder = if (isDark) Color(0xFF3F3F46) else Color(0xFFCAC4D0)

    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(field.customLabel ?: s(field.label)) },
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        isError = error != null,
        supportingText = error?.let { message -> { Text(message) } },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = !field.secret,
            keyboardType = if (field.secret) KeyboardType.Password else KeyboardType.Text,
        ),
        shape = RoundedCornerShape(12.dp),
        singleLine = !field.multiline,
        minLines = if (field.multiline) 3 else 1,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = containerBg,
            unfocusedContainerColor = containerBg,
            focusedBorderColor = extended.accent,
            unfocusedBorderColor = normalBorder,
            focusedTextColor = extended.textPrimary,
            unfocusedTextColor = extended.textPrimary,
            focusedLabelColor = extended.accent,
            unfocusedLabelColor = extended.textSecondary,
        ),
        visualTransformation = if (field.secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (field.secret) {{
            HintIconButton(
                s(if (visible) R.string.hide_field else R.string.show_field, field.customLabel ?: s(field.label)),
                if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                enabled = enabled,
            ) { visible = !visible }
        }} else null,
    )
}

/** Informational label: has no click action or disabled-button semantics. */
@Composable
fun StatusChip(text: String, icon: ImageVector? = null) {
    val colors = LocalKryptoColors.current
    Surface(
        shape = RoundedCornerShape(8.dp), color = colors.chipSelectedBackground,
        modifier = Modifier.heightIn(min = 34.dp),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = colors.chipSelectedText)
            Text(text, style = MaterialTheme.typography.labelMedium, color = colors.chipSelectedText)
        }
    }
}

@Composable
fun ValueCard(field: PreviewField, actions: UiActions) {
    var visible by remember(field) { mutableStateOf(false) }
    val extended = LocalKryptoColors.current
    KryptoCard(contentPadding = FieldCardPadding) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = field.customLabel ?: s(field.label),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = extended.textSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (field.secret && !visible) "••••••••••••" else field.value.ifEmpty { "—" },
                    fontSize = 16.sp,
                    color = extended.textPrimary,
                    fontFamily = if (field.secret || field.multiline) FontFamily.Monospace else FontFamily.Default,
                    letterSpacing = if (field.secret && !visible) 2.sp else 0.sp,
                )
            }
            if (field.secret) {
                IconButton(
                    onClick = { visible = !visible },
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = s(if (visible) R.string.hide_field else R.string.show_field, field.customLabel ?: s(field.label)),
                        tint = extended.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            IconButton(
                onClick = actions.preview,
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = s(R.string.copy_field, field.customLabel ?: s(field.label)),
                    tint = extended.textPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
fun TotpDisplayCard(
    code: String = "123  456",
    progress: Float = 0.65f,
    actions: UiActions? = null,
    onQrClick: () -> Unit = { actions?.preview?.invoke() },
    onCopySeedClick: () -> Unit = { actions?.preview?.invoke() },
) {
    val extended = LocalKryptoColors.current
    val isDark = extended.isDark

    val cardBg = if (isDark) Color(0xFF1E3050) else Color(0xFFDBE4F6)
    val cardBorder = if (isDark) Color.Transparent else Color(0xFFBFDBFE)
    val titleColor = if (isDark) Color(0xFF93C5FD) else Color(0xFF1D4ED8)
    val codeColor = if (isDark) Color.White else Color(0xFF0F172A)
    val trackColor = if (isDark) Color.White.copy(alpha = 0.15f) else Color.Black.copy(alpha = 0.1f)
    val subtitleColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = cardBg,
        border = if (isDark) null else BorderStroke(1.dp, cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "Código de ejemplo",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = titleColor,
            )
            Text(
                text = code,
                fontSize = 34.sp,
                fontWeight = FontWeight.Normal,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 2.sp,
                color = codeColor,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(trackColor, RoundedCornerShape(2.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction = progress)
                        .fillMaxHeight()
                        .background(extended.accent, RoundedCornerShape(2.dp)),
                )
            }
            Text(
                "Vista estática. No es un código de autenticación válido.",
                fontSize = 12.sp,
                color = subtitleColor,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                KryptoAssistChip(
                    text = "Ver código QR",
                    icon = Icons.Outlined.QrCode,
                    onClick = onQrClick,
                )
                KryptoAssistChip(
                    text = "Copiar semilla",
                    icon = Icons.Outlined.ContentCopy,
                    onClick = onCopySeedClick,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TypeChooserBottomSheet(
    onDismissRequest: () -> Unit,
    enabledKinds: Set<EntryKind> = EntryKind.entries.toSet(),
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
                    val available = kind in enabledKinds
                    Surface(
                        onClick = { onSelectKind(kind) },
                        enabled = available,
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
                                    color = if (available) extended.textPrimary else extended.textSecondary,
                                )
                                Text(
                                    text = kind.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = extended.textSecondary,
                                )
                                if (!available) {
                                    Text("Creación no disponible en Android", style = MaterialTheme.typography.labelSmall,
                                        color = extended.textSecondary)
                                }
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

/** Emphasis of a [KryptoButton]: one [Primary] per view, [Secondary] for the rest, [Danger] for destructive actions. */
enum class ButtonKind { Primary, Secondary, Danger }

/**
 * The app's only full-width action button. Screens never build their own `Button`, so shape,
 * type, height and colors stay identical everywhere; pass a [kind] instead of styling.
 */
@Composable
fun KryptoButton(
    label: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    busy: Boolean = false,
    kind: ButtonKind = ButtonKind.Secondary,
    onClick: () -> Unit,
) {
    val colors = LocalKryptoColors.current
    val danger = lerp(MaterialTheme.colorScheme.error, colors.textPrimary, 0.2f)
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        border = if (kind == ButtonKind.Danger && enabled) BorderStroke(1.dp, danger.copy(alpha = 0.25f)) else null,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = when (kind) {
                ButtonKind.Primary -> lerp(colors.accent, Color.Black, 0.1f)
                ButtonKind.Secondary -> lerp(colors.cardBackground, colors.textPrimary, 0.08f)
                ButtonKind.Danger -> lerp(colors.cardBackground, danger, 0.14f)
            },
            contentColor = when (kind) {
                ButtonKind.Primary -> Color.White
                ButtonKind.Secondary -> colors.textPrimary
                ButtonKind.Danger -> danger
            },
            disabledContainerColor = colors.cardBackgroundPressed,
            disabledContentColor = colors.textSecondary,
        ),
    ) {
        if (busy) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
        } else {
            if (icon != null) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** A button under an [EmptyState]. Every action has an icon, and only one per state is [primary]. */
data class EmptyStateAction(
    val label: String,
    val icon: ImageVector,
    val primary: Boolean = false,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * The one empty, blocked or loading state of the app: a large icon (or a spinner while [busy]),
 * a title, a message and up to two actions. Centered and width-limited so it reads the same
 * inside a list, a card or a whole page. Pass [error] to tint the icon as a failure.
 */
@Composable
fun EmptyState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = Icons.Outlined.Inventory2,
    busy: Boolean = false,
    error: Boolean = false,
    action: EmptyStateAction? = null,
    secondaryAction: EmptyStateAction? = null,
    contentSpacing: Dp = 16.dp,
    iconSize: Dp = 64.dp,
    titleStyle: TextStyle = MaterialTheme.typography.titleLarge,
) {
    val colors = LocalKryptoColors.current
    Column(
        modifier = modifier.fillMaxWidth().padding(vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(contentSpacing),
    ) {
        when {
            busy -> CircularProgressIndicator(Modifier.size(48.dp))
            icon != null -> Icon(
                icon,
                contentDescription = null,
                modifier = Modifier.size(iconSize),
                tint = if (error) MaterialTheme.colorScheme.error else colors.accent,
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                title,
                style = titleStyle,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                message,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
        val buttons = listOfNotNull(action, secondaryAction)
        if (buttons.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                buttons.forEach { button ->
                    KryptoButton(
                        button.label,
                        button.icon,
                        enabled = button.enabled,
                        kind = if (button.primary) ButtonKind.Primary else ButtonKind.Secondary,
                        onClick = button.onClick,
                    )
                }
            }
        }
    }
}

/** Single-action shorthand kept for the search/clear and first-entry call sites. */
@Composable
fun EmptyPanel(
    title: String,
    message: String,
    action: String,
    actionIcon: ImageVector,
    icon: ImageVector = Icons.Outlined.Inventory2,
    onAction: () -> Unit,
) = EmptyState(title, message, icon = icon, action = EmptyStateAction(action, actionIcon, primary = true, onClick = onAction))

@Composable
fun ConfirmDialog(title: String, message: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
        title = { Text(title) }, text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(s(R.string.cancel)) } })
}

@Composable
fun SearchField(
    value: String,
    modifier: Modifier = Modifier,
    placeholder: String = "Buscar",
    onValue: (String) -> Unit,
) {
    val extended = LocalKryptoColors.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = MaterialTheme.shapes.large,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onSearch = {
            keyboard?.hide()
            focusManager.clearFocus()
        }),
        label = { Text(s(R.string.search)) },
        placeholder = { Text(placeholder, color = extended.textSecondary, fontSize = 16.sp) },
        leadingIcon = {
            Icon(
                Icons.Outlined.Search,
                contentDescription = null,
                tint = extended.textPrimary,
                modifier = Modifier.size(24.dp),
            )
        },
        trailingIcon = if (value.isNotEmpty()) {
            {
                IconButton(onClick = { onValue("") }) {
                    Icon(Icons.Outlined.Close, contentDescription = s(R.string.clear_search), tint = extended.textSecondary)
                }
            }
        } else null,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = extended.accent,
            unfocusedBorderColor = MaterialTheme.colorScheme.outline,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedTextColor = extended.textPrimary,
            unfocusedTextColor = extended.textPrimary,
        ),
    )
}

@Composable
fun ScreenHeader(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val extended = LocalKryptoColors.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold),
            color = extended.textPrimary,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
            color = extended.textSecondary,
        )
    }
}

@Composable
fun SearchHeaderSection(
    title: String,
    subtitle: String,
    search: String,
    onSearchChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    searchPlaceholder: String = "Buscar",
    filterChips: @Composable RowScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ScreenHeader(title = title, subtitle = subtitle)
        Spacer(Modifier.height(4.dp))
        SearchField(
            value = search,
            placeholder = searchPlaceholder,
            onValue = onSearchChange,
        )
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = filterChips,
        )
    }
}


