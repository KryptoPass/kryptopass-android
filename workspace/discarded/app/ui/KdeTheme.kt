package org.kryptopass.android.ui

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.view.WindowCompat
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape

@Immutable
data class KryptoExtendedColors(
    val isDark: Boolean,
    val cardBackground: Color,
    val cardBackgroundPressed: Color,
    val cardBorder: Color,
    val topBarBackground: Color,
    val bottomNavBackground: Color,
    val totpCardBackground: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val accent: Color,
    val chipSelectedBackground: Color,
    val chipSelectedText: Color,
)

val KryptoDarkExtended = KryptoExtendedColors(
    isDark = true,
    cardBackground = Color(0xFF252528),
    cardBackgroundPressed = Color(0xFF2A2932),
    cardBorder = Color(0xFF2C2B33),
    topBarBackground = Color(0xFF17171A),
    bottomNavBackground = Color(0xFF17171A),
    totpCardBackground = Color(0xFF1E3050),
    textPrimary = Color(0xFFEFF0F1),
    textSecondary = Color(0xFF8F909A),
    accent = Color(0xFF3B7BFF),
    chipSelectedBackground = Color(0xFF33323B),
    chipSelectedText = Color(0xFFFFFFFF),
)

val KryptoLightExtended = KryptoExtendedColors(
    isDark = false,
    cardBackground = Color(0xFFFFFFFF),
    cardBackgroundPressed = Color(0xFFEDEAF5),
    cardBorder = Color(0xFFE8E7EF),
    topBarBackground = Color(0xFFF3F1F6),
    bottomNavBackground = Color(0xFFF3F1F6),
    totpCardBackground = Color(0xFFDBE4F6),
    textPrimary = Color(0xFF232629),
    textSecondary = Color(0xFF666666),
    accent = Color(0xFF3B7BFF),
    chipSelectedBackground = Color(0xFFDCE2F9),
    chipSelectedText = Color(0xFF1E3A8A),
)

val LocalKryptoColors = staticCompositionLocalOf { KryptoDarkExtended }

private val KryptoDarkColorScheme = darkColorScheme(
    primary = Color(0xFF3B7BFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDCE2F9),
    background = Color(0xFF000000), // Pure AMOLED black
    onBackground = Color(0xFFEFF0F1),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFEFF0F1),
    surfaceVariant = Color(0xFF252528),
    onSurfaceVariant = Color(0xFFD4D5DE),
    surfaceContainer = Color(0xFF252528),
    surfaceContainerLow = Color(0xFF201F25),
    surfaceContainerHigh = Color(0xFF2C2C34),
    surfaceContainerHighest = Color(0xFF3B3B40),
    outline = Color(0xFF46474F),
    outlineVariant = Color(0xFF2C2B33),
    error = Color(0xFFDA4453),
    onError = Color(0xFFFFFFFF),
)

private val KryptoLightColorScheme = lightColorScheme(
    primary = Color(0xFF3B7BFF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE2F9),
    onPrimaryContainer = Color(0xFF1E3A8A),
    background = Color(0xFFFAF9FD),
    onBackground = Color(0xFF232629),
    surface = Color(0xFFFAF9FD),
    onSurface = Color(0xFF232629),
    surfaceVariant = Color(0xFFF6F5FB),
    onSurfaceVariant = Color(0xFF46464F),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF6F5FB),
    surfaceContainerHigh = Color(0xFFECEBF2),
    surfaceContainerHighest = Color(0xFFE5E4ED),
    outline = Color(0xFF797981),
    outlineVariant = Color(0xFFE8E7EF),
    error = Color(0xFFDA4453),
    onError = Color(0xFFFFFFFF),
)

val KryptoShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun KdeTheme(context: Context, theme: Int = 0, dynamic: Boolean = false, content: @Composable () -> Unit) {
    val dark = when (theme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    SideEffect {
        context.fragmentActivity()?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    val colors = if (dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) KryptoDarkColorScheme else KryptoLightColorScheme
    }
    val base = if (dark) KryptoDarkExtended else KryptoLightExtended
    val extendedColors = if (dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) base.copy(
        cardBackground = colors.surfaceContainer,
        cardBackgroundPressed = colors.surfaceContainerHigh,
        cardBorder = colors.outlineVariant,
        topBarBackground = colors.surfaceContainerLow,
        bottomNavBackground = colors.surfaceContainerLow,
        totpCardBackground = colors.primaryContainer,
        textPrimary = colors.onSurface,
        textSecondary = colors.onSurfaceVariant,
        accent = colors.primary,
        chipSelectedBackground = colors.secondaryContainer,
        chipSelectedText = colors.onSecondaryContainer,
    ) else base

    CompositionLocalProvider(LocalKryptoColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colors,
            shapes = KryptoShapes,
            content = content,
        )
    }
}

