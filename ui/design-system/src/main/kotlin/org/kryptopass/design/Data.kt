package org.kryptopass.design

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The face of an element: its picture and, without one, its initial, or an icon when the kind says more than the name.
 * Decorative, because the name is always next to it.
 *
 * @param picture the one of the element, for a square of that side. It is asked for with the colours of the tile around.
 */
@Composable
fun KAvatar(
    initial: String?, icon: KdeIcon, modifier: Modifier = Modifier, size: Dp = 36.dp, picture: @Composable (side: Dp) -> ImageBitmap? = { null },
) = KColorSet(ColorSet.Button) {
    val colors = Kirigami.Theme
    Box(
        modifier.size(size).clip(Kirigami.Shapes.card).background(colors.backgroundColor)
            .border(Kirigami.Units.border, colors.separatorColor, Kirigami.Shapes.card).clearAndSetSemantics {},
        Alignment.Center,
    ) {
        val side = size * 0.7f
        val own = picture(side)
        // The tile does not grow with the font, so its letter does not either.
        if (own != null) Image(own, null, Modifier.size(side))
        else if (initial == null) KIcon(icon, null, size = size * 0.6f)
        else KText(initial, style = Kirigami.Fonts.defaultFontBold.fixedTo(size * 0.45f), maxLines = 1)
    }
}

@Composable
private fun TextStyle.fixedTo(height: Dp): TextStyle {
    val size = with(LocalDensity.current) { height.toSp() }
    return copy(fontSize = size, lineHeight = size * 1.36f)
}

/**
 * One piece of data under its name: tapping anywhere on the row is its action, usually copying.
 *
 * @param issue something wrong with this very datum, in one line.
 * @param clickLabel the action in words, for TalkBack.
 * @param trailing a second action, such as showing a secret. It is a stop of its own.
 */
@Composable
fun KFieldRow(
    label: String, clickLabel: String, onClick: () -> Unit, modifier: Modifier = Modifier, issue: String? = null,
    onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null,
    leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null, value: @Composable () -> Unit,
) {
    val colors = Kirigami.Theme
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth().padding(horizontal = Kirigami.Units.smallSpacing, vertical = Kirigami.Units.smallSpacing / 2)
            .focusRing(source, INNER_RING).clip(Kirigami.Shapes.corner)
            .combinedClickable(
                source, KirigamiIndication(colors.highlightColor), role = Role.Button, onClickLabel = clickLabel,
                onLongClick = onLongClick, onLongClickLabel = onLongClickLabel, onClick = onClick,
            )
            .heightIn(min = 56.dp).padding(start = Kirigami.Units.largeSpacing * 1.5f, end = Kirigami.Units.smallSpacing)
            .padding(vertical = Kirigami.Units.smallSpacing),
        Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), Alignment.CenterVertically,
    ) {
        leading?.invoke()
        Column(Modifier.weight(1f), Arrangement.spacedBy(Kirigami.Units.smallSpacing / 2)) {
            KText(label, style = Kirigami.Fonts.smallFont, color = colors.secondaryTextColor)
            value()
            if (issue != null) Row(horizontalArrangement = Arrangement.spacedBy(Kirigami.Units.smallSpacing), verticalAlignment = Alignment.CenterVertically) {
                KIcon(KdeIcons.EmblemWarning, null, size = Kirigami.Units.iconSizes.small)
                KText(issue, style = Kirigami.Fonts.smallFont)
            }
        }
        trailing?.invoke()
    }
}

/** What stands for a hidden secret. Always the same, because its length is information too. */
const val CONCEALED = "••••••••"

/** A secret in sight, with digits and symbols in other colours, so that O and 0 or l and 1 are told apart. */
@Composable
fun KSecretText(secret: String, modifier: Modifier = Modifier, style: TextStyle = Kirigami.Fonts.fixedWidthFont) {
    val colors = Kirigami.Theme
    // KDE's link colours fall short of 4.5:1 as text, so they borrow some of the text's.
    val digit = lerp(colors.linkColor, colors.textColor, 0.25f)
    val symbol = lerp(colors.visitedLinkColor, colors.textColor, 0.4f)
    Text(
        buildAnnotatedString {
            secret.forEachIndexed { index, character ->
                withStyle(SpanStyle(color = when { character.isDigit() -> digit; character.isLetter() || character.isWhitespace() -> colors.textColor; else -> symbol })) { append(character) }
                // Android does not cut a line at a hyphen between letters: it cuts the word. This is not seen nor read.
                if (character == '-' && secret.getOrNull(index - 1)?.isLetter() == true && secret.getOrNull(index + 1)?.isLetter() == true) append('\u200B')
            }
        },
        modifier, style = style,
    )
}

/** What a page is about, at its top: its face, its name and one line that places it. */
@Composable
fun KPageHeader(title: String, modifier: Modifier = Modifier, subtitle: String? = null, avatar: @Composable () -> Unit) =
    Row(modifier.fillMaxWidth(), Arrangement.spacedBy(Kirigami.Units.largeSpacing * 1.5f), Alignment.CenterVertically) {
        avatar()
        Column(Modifier.weight(1f)) {
            KHeading(title, level = 1, primary = true)
            subtitle.withoutGaps()?.let { KText(it, style = Kirigami.Fonts.smallFont, color = Kirigami.Theme.secondaryTextColor) }
        }
    }
