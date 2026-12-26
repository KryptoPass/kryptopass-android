package org.kryptopass.design

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val LocalScheme = staticCompositionLocalOf<KdeColorScheme> { error("Wrap the content in KirigamiTheme") }
internal val LocalKirigamiColors = staticCompositionLocalOf<KirigamiColors> { error("Wrap the content in KirigamiTheme") }

/** Design tokens, spelled as in QML: `Kirigami.Units.largeSpacing`, `Kirigami.Theme.textColor`. */
object Kirigami {
    /** Colours of the current [ColorSet]; change it with [KColorSet] or [KSurface]. */
    val Theme: KirigamiColors
        @Composable @ReadOnlyComposable get() = LocalKirigamiColors.current

    /** Values of Kirigami's `units.cpp`, one QML pixel per dp. */
    object Units {
        val smallSpacing = 4.dp
        val mediumSpacing = 6.dp
        val largeSpacing = 8.dp
        val gridUnit = 18.dp
        val cornerRadius = 5.dp
        val border = 1.dp

        object iconSizes {
            val small = 16.dp
            val smallMedium = 22.dp
            val medium = 32.dp
            val large = 48.dp
            val huge = 64.dp
            val enormous = 128.dp
        }
    }

    /** What a phone needs and Kirigami does not define. */
    object Touch {
        /** Smallest area that reacts to a finger. */
        val target = 48.dp
        /** Drawn height of a button inside its touch area. */
        val button = 40.dp
        val pageMargin = 16.dp
        val maxPageWidth = 640.dp
    }

    /** The larger the surface, the rounder: one radius for everything looks stiff on big ones. */
    object Shapes {
        /** Kirigami's own: buttons, fields, rows. */
        val corner = RoundedCornerShape(Units.cornerRadius)
        /** Cards, messages and menus. */
        val card = RoundedCornerShape(8.dp)
        val dialog = RoundedCornerShape(14.dp)
        /** Sheets rise from the edge of the screen, so only their top is rounded. */
        val sheet = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
    }

    /**
     * Springs instead of Breeze's fixed times: they keep the speed of whatever they interrupt, so changing
     * one's mind halfway never looks like a cut. Choose by the distance covered. Android's setting that
     * removes animations is respected without further work.
     */
    object Motion {
        /** Small parts: a pressed button, the handle of a switch. */
        fun <T> fast(): SpringSpec<T> = spring(dampingRatio = 0.75f, stiffness = 1400f)
        /** Something that crosses part of the screen: a selection, a card that grows. */
        fun <T> medium(): SpringSpec<T> = spring(dampingRatio = 0.85f, stiffness = 700f)
        /** Whole screens. */
        fun <T> slow(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 300f)
        /** An icon that turns over to show its other side: slow enough to be seen turning. */
        fun <T> turn(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 130f)
        /** Something stretched that is let go: it goes past its place a little and comes back. */
        fun <T> elastic(): SpringSpec<T> = spring(dampingRatio = 0.55f, stiffness = 420f)
        /** Colour and opacity, which must never go past their target. */
        fun <T> color(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)
    }

    /** Kirigami's type scale (Heading.qml) over a base size meant to be read on a phone. */
    object Fonts {
        val sans = FontFamily(
            Font(R.font.noto_sans_regular, FontWeight.Normal),
            Font(R.font.noto_sans_semibold, FontWeight.SemiBold),
        )
        val mono = FontFamily(Font(R.font.hack_regular, FontWeight.Normal))

        private const val BASE = 15f
        private fun scaled(factor: Float, weight: FontWeight = FontWeight.Normal, family: FontFamily = sans) = TextStyle(
            fontFamily = family, fontWeight = weight,
            fontSize = (BASE * factor).sp, lineHeight = (BASE * factor * 1.36f).sp, letterSpacing = 0.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
        )

        val defaultFont = scaled(1f)
        val defaultFontBold = scaled(1f, FontWeight.SemiBold)
        /** KDE's small font is 8 pt next to a 10 pt default; 0.85 keeps it readable at arm's length. */
        val smallFont = scaled(0.85f)
        val fixedWidthFont = scaled(1f, family = mono)

        fun heading(level: Int, primary: Boolean = false) = scaled(
            when (level) { 1 -> 1.35f; 2 -> 1.20f; 3 -> 1.15f; 4 -> 1.10f; else -> 1f },
            if (primary) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
