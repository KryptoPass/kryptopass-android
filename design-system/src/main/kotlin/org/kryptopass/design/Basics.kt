package org.kryptopass.design

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

/** A Breeze icon. [tinted] ones take the text colour; the rest keep KDE's colours. */
@Immutable
class KdeIcon(@param:DrawableRes val light: Int, @param:DrawableRes val dark: Int, val tinted: Boolean)

/** @param label read by TalkBack; null when the text beside the icon already says it. */
@Composable
fun KIcon(
    icon: KdeIcon, label: String?, modifier: Modifier = Modifier,
    size: Dp = Kirigami.Units.iconSizes.smallMedium, tint: Color = LocalContentColor.current,
) {
    val painter = painterResource(if (Kirigami.Theme.isDark) icon.dark else icon.light)
    if (icon.tinted) Icon(painter, label, modifier.size(size), tint)
    else Image(painter, label, modifier.size(size), alpha = tint.alpha)
}

@Composable
fun KText(
    text: String, modifier: Modifier = Modifier, style: TextStyle = Kirigami.Fonts.defaultFont,
    color: Color = LocalContentColor.current, align: TextAlign? = null, maxLines: Int = Int.MAX_VALUE,
) = Text(text, modifier, color = color, style = style, textAlign = align, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** `Kirigami.Heading`: level 1 for a page, 4 for a section. Announced as a heading. */
@Composable
fun KHeading(text: String, modifier: Modifier = Modifier, level: Int = 1, primary: Boolean = false) =
    KText(text, modifier.semantics { heading() }, Kirigami.Fonts.heading(level, primary))

@Composable
fun KSeparator(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxWidth().height(Kirigami.Units.border).background(Kirigami.Theme.separatorColor))

/** A plane of the interface: background, thin frame and colours of one [ColorSet], without shadow. */
@Composable
fun KSurface(
    modifier: Modifier = Modifier, colorSet: ColorSet = ColorSet.View, framed: Boolean = true,
    // Without a frame it is the background of a whole page, which reaches the edges.
    shape: Shape = if (framed) Kirigami.Shapes.card else RectangleShape, contentAlignment: Alignment = Alignment.TopStart, content: @Composable () -> Unit,
) = KColorSet(colorSet) {
    val colors = Kirigami.Theme
    val frame = if (framed) Modifier.border(BorderStroke(Kirigami.Units.border, colors.separatorColor), shape) else Modifier
    Box(modifier.clip(shape).background(colors.backgroundColor).then(frame), contentAlignment) { content() }
}
