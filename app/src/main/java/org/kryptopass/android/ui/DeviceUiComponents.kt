package org.kryptopass.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class DeviceTone { NEUTRAL, ACCENT, POSITIVE, NEGATIVE }

@Composable
internal fun deviceToneColor(tone: DeviceTone): Color {
    val colors = LocalKryptoColors.current
    return when (tone) {
        DeviceTone.NEUTRAL -> colors.textSecondary
        DeviceTone.ACCENT -> lerp(colors.accent, colors.textPrimary, 0.2f)
        DeviceTone.POSITIVE -> if (colors.isDark) Color(0xFF69D9AD) else Color(0xFF0F7251)
        DeviceTone.NEGATIVE -> lerp(MaterialTheme.colorScheme.error, colors.textPrimary, 0.2f)
    }
}

@Composable
internal fun DeviceActionButton(
    label: String,
    icon: ImageVector? = null,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    tone: DeviceTone = DeviceTone.NEUTRAL,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalKryptoColors.current
    val tint = deviceToneColor(tone)
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(12.dp),
        border = if (tone == DeviceTone.NEGATIVE && enabled) BorderStroke(1.dp, tint.copy(alpha = 0.25f)) else null,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) lerp(colors.accent, Color.Black, 0.1f)
                else if (tone == DeviceTone.NEUTRAL) lerp(colors.cardBackground, colors.textPrimary, 0.08f)
                else lerp(colors.cardBackground, tint, 0.14f),
            contentColor = if (primary) Color.White else if (tone == DeviceTone.NEUTRAL) colors.textPrimary else tint,
            disabledContainerColor = colors.cardBackgroundPressed,
            disabledContentColor = colors.textSecondary,
        ),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
internal fun DeviceStateHeader(
    title: String,
    icon: ImageVector,
    tone: DeviceTone,
    subtitle: String? = null,
    busy: Boolean = false,
) {
    val colors = LocalKryptoColors.current
    val tint = deviceToneColor(tone)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(modifier = Modifier.size(56.dp), shape = RoundedCornerShape(14.dp),
            color = lerp(colors.cardBackground, tint, 0.14f)) {
            Box(contentAlignment = Alignment.Center) {
                if (busy) CircularProgressIndicator(modifier = Modifier.size(44.dp), strokeWidth = 2.dp, color = tint)
                Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp), tint = tint)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
        }
    }
}

@Composable
internal fun DeviceStateBadge(label: String, icon: ImageVector, tone: DeviceTone) {
    val colors = LocalKryptoColors.current
    val tint = deviceToneColor(tone)
    Surface(shape = RoundedCornerShape(8.dp), color = lerp(colors.cardBackground, tint, 0.13f)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = tint)
            Text(label, style = MaterialTheme.typography.labelMedium, color = tint)
        }
    }
}
