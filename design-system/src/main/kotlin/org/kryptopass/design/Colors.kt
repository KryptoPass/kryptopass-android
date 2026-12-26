package org.kryptopass.design

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

/** Kirigami's colour sets: the same role (text, background) has another value in each kind of surface. */
enum class ColorSet { View, Window, Button, Selection, Tooltip, Complementary, Header }

/** The colours of one [ColorSet], with the names of `Kirigami.Theme` in QML. */
@Immutable
data class KirigamiColors(
    val colorSet: ColorSet,
    val textColor: Color,
    val disabledTextColor: Color,
    val activeTextColor: Color,
    val linkColor: Color,
    val visitedLinkColor: Color,
    val negativeTextColor: Color,
    val neutralTextColor: Color,
    val positiveTextColor: Color,
    val backgroundColor: Color,
    val alternateBackgroundColor: Color,
    val highlightColor: Color,
    val highlightedTextColor: Color,
    val focusColor: Color,
    val hoverColor: Color,
    /** Extra contrast asked in Android's settings, from 0 to 1. */
    val contrast: Float = 0f,
) {
    val isDark: Boolean get() = backgroundColor.luminance() < 0.5f

    /**
     * Text that supports the main one, at the 75 % of Kirigami's secondary headings. Breeze's
     * `disabledTextColor` falls to 3.2:1 on light headers, too little for small text that must be read.
     */
    val secondaryTextColor: Color get() = lerp(backgroundColor, textColor, 0.75f + 0.25f * contrast)

    /** Breeze's frames and lines: the text colour mixed into the background, half as strong on dark. */
    val separatorColor: Color
        get() {
            val ratio = if (colorSet == ColorSet.Button) 0.3f else 0.2f
            val base = if (isDark) ratio / 2 else ratio
            return lerp(backgroundColor, textColor, base + (0.6f - base) * contrast)
        }

    /**
     * Breeze's focus blue only reaches 1.9:1 on light headers. This starts from it, or from the link blue,
     * and darkens until it has the 3:1 that WCAG asks for, both on the surface and on a selected element.
     */
    val focusRingColor: Color
        get() {
            val surfaces = listOf(backgroundColor, lerp(backgroundColor, highlightColor, 0.2f))
            fun Color.passes() = surfaces.all { contrastWith(it) >= 3f }
            if (focusColor.passes()) return focusColor
            val base = if (highlightColor == focusColor && isDark) focusColor else linkColor
            return (0..10).map { lerp(base, textColor, it / 10f) }.firstOrNull { it.passes() } ?: textColor
        }

    val negativeBackgroundColor: Color get() = lerp(backgroundColor, negativeTextColor, TINT)
    val neutralBackgroundColor: Color get() = lerp(backgroundColor, neutralTextColor, TINT)
    val positiveBackgroundColor: Color get() = lerp(backgroundColor, positiveTextColor, TINT)
    val activeBackgroundColor: Color get() = lerp(backgroundColor, activeTextColor, TINT)

    private companion object {
        /** Same strength as the fill of Kirigami's InlineMessage. */
        const val TINT = 0.2f
    }
}

/** A full KDE colour scheme, generated from its `.colors` file. */
@Immutable
data class KdeColorScheme(
    val view: KirigamiColors,
    val window: KirigamiColors,
    val button: KirigamiColors,
    val selection: KirigamiColors,
    val tooltip: KirigamiColors,
    val complementary: KirigamiColors,
    val header: KirigamiColors,
) {
    operator fun get(set: ColorSet): KirigamiColors = when (set) {
        ColorSet.View -> view
        ColorSet.Window -> window
        ColorSet.Button -> button
        ColorSet.Selection -> selection
        ColorSet.Tooltip -> tooltip
        ColorSet.Complementary -> complementary
        ColorSet.Header -> header
    }

    internal fun withContrast(contrast: Float): KdeColorScheme = if (contrast == 0f) this else KdeColorScheme(
        view.copy(contrast = contrast), window.copy(contrast = contrast), button.copy(contrast = contrast),
        selection.copy(contrast = contrast), tooltip.copy(contrast = contrast),
        complementary.copy(contrast = contrast), header.copy(contrast = contrast),
    )

    /** Plasma's accent colour: only highlights change, so surfaces and text keep Breeze's contrast. */
    fun withAccent(accent: Color): KdeColorScheme {
        fun KirigamiColors.accented() = copy(
            activeTextColor = accent, linkColor = accent, highlightColor = accent, focusColor = accent, hoverColor = accent,
            highlightedTextColor = if (accent.luminance() > 0.4f) Color(0xFF232629) else Color(0xFFFCFCFC),
        )
        return KdeColorScheme(
            view = view.accented(), window = window.accented(),
            button = button.accented().copy(alternateBackgroundColor = lerp(button.backgroundColor, accent, 0.4f)),
            selection = selection.copy(backgroundColor = accent),
            tooltip = tooltip.accented(), complementary = complementary.accented(), header = header.accented(),
        )
    }

    companion object {
        val Light: KdeColorScheme get() = BreezeLight
        val Dark: KdeColorScheme get() = BreezeDark
    }
}

internal fun Color.contrastWith(other: Color): Float {
    val a = luminance() + 0.05f
    val b = other.luminance() + 0.05f
    return maxOf(a, b) / minOf(a, b)
}

internal fun kirigamiColors(
    set: ColorSet, text: Color, disabledText: Color, activeText: Color, link: Color, visitedLink: Color,
    negative: Color, neutral: Color, positive: Color, background: Color, alternateBackground: Color,
    highlight: Color, highlightedText: Color, focus: Color, hover: Color,
) = KirigamiColors(
    set, text, disabledText, activeText, link, visitedLink, negative, neutral, positive,
    background, alternateBackground, highlight, highlightedText, focus, hover,
)
