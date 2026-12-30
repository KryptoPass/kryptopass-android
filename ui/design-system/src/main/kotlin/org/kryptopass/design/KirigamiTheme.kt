package org.kryptopass.design

import android.app.UiModeManager
import android.os.Build
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Root of every screen. Material 3 components also pick up KDE's colours, type and corners from here,
 * so screens can be moved to this library one at a time.
 *
 * @param accent replaces Breeze's blue, as Plasma's accent colour does (for example, the wallpaper's).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KirigamiTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    accent: Color? = null,
    content: @Composable () -> Unit,
) {
    val contrast = rememberSystemContrast()
    val scheme = remember(darkTheme, accent, contrast) {
        val base = if (darkTheme) KdeColorScheme.Dark else KdeColorScheme.Light
        (if (accent == null) base else base.withAccent(accent)).withContrast(contrast)
    }
    MaterialTheme(colorScheme = remember(scheme) { scheme.toMaterial(darkTheme) }, shapes = materialShapes, typography = materialTypography) {
        CompositionLocalProvider(
            LocalScheme provides scheme,
            // Material's ripple is the most recognisable part of its look: KDE tints the whole surface instead.
            LocalRippleConfiguration provides null,
            LocalIndication provides KirigamiIndication(scheme.window.highlightColor),
            LocalTextStyle provides Kirigami.Fonts.defaultFont,
        ) { KColorSet(ColorSet.Window, content) }
    }
}

/** Android's contrast slider (14 and later) and its high contrast text (16 and later), as a value from 0 to 1. */
@Composable
private fun rememberSystemContrast(): Float {
    val context = LocalContext.current
    if (LocalInspectionMode.current || Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return 0f
    val modes = remember(context) { context.getSystemService(UiModeManager::class.java) }
    val services = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    fun read(): Float {
        val outlined = Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && services.isHighContrastTextEnabled
        return if (outlined) 1f else modes.contrast.coerceIn(0f, 1f)
    }
    var contrast by remember(context) { mutableFloatStateOf(read()) }
    DisposableEffect(context) {
        val slider = UiModeManager.ContrastChangeListener { contrast = read() }
        modes.addContrastChangeListener(context.mainExecutor, slider)
        val stopText = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            val text = AccessibilityManager.HighContrastTextStateChangeListener { contrast = read() }
            services.addHighContrastTextStateChangeListener(context.mainExecutor, text);
            { services.removeHighContrastTextStateChangeListener(text) }
        } else null
        onDispose {
            modes.removeContrastChangeListener(slider)
            stopText?.invoke()
        }
    }
    return contrast
}

/** Uses the colours of [set] for [content], like `Kirigami.Theme.colorSet` with `inherit: false`. */
@Composable
fun KColorSet(set: ColorSet, content: @Composable () -> Unit) {
    val colors = LocalScheme.current[set]
    CompositionLocalProvider(LocalKirigamiColors provides colors, LocalContentColor provides colors.textColor, content = content)
}

/**
 * Pressed 0.3 and hovered 0.1 of the highlight colour: the values of Kirigami's cards. Focus is [focusRing].
 *
 * @param press false when the component paints its own press together with its selection.
 */
internal data class KirigamiIndication(private val color: Color, private val press: Boolean = true) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = Node(interactionSource, color, press)

    private class Node(private val interactions: InteractionSource, private val color: Color, private val showsPress: Boolean) : Modifier.Node(), DrawModifierNode {
        private val strength = Animatable(0f)
        private var hovered = false
        private var press: Job? = null

        override fun onAttach() {
            coroutineScope.launch {
                interactions.interactions.collect { interaction ->
                    if (!showsPress && interaction is PressInteraction) return@collect
                    when (interaction) {
                        is PressInteraction.Press -> {
                            press?.cancel()
                            press = coroutineScope.launch { strength.animateTo(0.3f, Kirigami.Motion.color()) }
                            return@collect
                        }
                        is FocusInteraction -> return@collect
                        is HoverInteraction.Enter -> hovered = true
                        is HoverInteraction.Exit -> hovered = false
                    }
                    val running = press
                    press = coroutineScope.launch {
                        // A quick tap still shows its press before fading.
                        if (interaction is PressInteraction.Release) running?.join() else running?.cancel()
                        strength.animateTo(if (hovered) 0.1f else 0f, Kirigami.Motion.color())
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            val radius = CornerRadius(Kirigami.Units.cornerRadius.toPx())
            // Behind the content, so a pressed row keeps the contrast of its text.
            if (strength.value > 0f) drawRoundRect(color, alpha = strength.value, cornerRadius = radius)
            drawContent()
        }
    }
}

private val materialShapes = with(Kirigami.Shapes) { Shapes(corner, corner, card, dialog, dialog) }

private val materialTypography = with(Kirigami.Fonts) {
    Typography(
        displayLarge = heading(1), displayMedium = heading(1), displaySmall = heading(1),
        headlineLarge = heading(1), headlineMedium = heading(1), headlineSmall = heading(2),
        titleLarge = heading(1), titleMedium = heading(4, primary = true), titleSmall = defaultFontBold,
        bodyLarge = defaultFont, bodyMedium = defaultFont, bodySmall = smallFont,
        labelLarge = defaultFont, labelMedium = smallFont, labelSmall = smallFont,
    )
}

/** Material's roles filled from Breeze, for the Material parts this library uses inside. */
private fun KdeColorScheme.toMaterial(dark: Boolean): ColorScheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
    primary = view.highlightColor, onPrimary = view.highlightedTextColor,
    primaryContainer = button.alternateBackgroundColor, onPrimaryContainer = button.textColor,
    inversePrimary = complementary.highlightColor,
    secondary = view.highlightColor, onSecondary = view.highlightedTextColor,
    secondaryContainer = button.alternateBackgroundColor, onSecondaryContainer = button.textColor,
    tertiary = view.visitedLinkColor, onTertiary = Color(0xFFFCFCFC),
    tertiaryContainer = view.alternateBackgroundColor, onTertiaryContainer = view.textColor,
    background = window.backgroundColor, onBackground = window.textColor,
    surface = window.backgroundColor, onSurface = window.textColor,
    surfaceVariant = window.alternateBackgroundColor, onSurfaceVariant = window.disabledTextColor,
    // Breeze separates planes with lines, never with a tint of the accent colour.
    surfaceTint = Color.Transparent,
    surfaceBright = view.backgroundColor, surfaceDim = window.alternateBackgroundColor,
    surfaceContainerLowest = view.backgroundColor, surfaceContainerLow = view.backgroundColor,
    surfaceContainer = view.backgroundColor, surfaceContainerHigh = window.backgroundColor,
    surfaceContainerHighest = window.alternateBackgroundColor,
    inverseSurface = complementary.backgroundColor, inverseOnSurface = complementary.textColor,
    error = view.negativeTextColor, onError = Color(0xFFFCFCFC),
    errorContainer = view.negativeBackgroundColor, onErrorContainer = view.textColor,
    outline = button.separatorColor, outlineVariant = window.separatorColor, scrim = Color.Black,
)
