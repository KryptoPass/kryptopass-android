package org.kryptopass.design

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A one-time code and the time it has left. Tapping it is its action, usually copying; without [onClick] it is only drawn.
 *
 * @param code already grouped, as it should be read: "482 913".
 * @param left from 1, just issued, to 0. The ring turns to the warning colour near the end.
 * @param label the action in words, for TalkBack. The code is not read unless it is part of it.
 */
@Composable
fun KOneTimeCode(code: String, left: Float, label: String, onClick: (() -> Unit)?, modifier: Modifier = Modifier) {
    val colors = Kirigami.Theme
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.then(
            if (onClick == null) Modifier.clearAndSetSemantics { contentDescription = label }
            else Modifier.focusRing(source).clip(Kirigami.Shapes.corner).clickable(source, KirigamiIndication(colors.highlightColor), onClick = onClick)
                .clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick { onClick(); true } }
                .heightIn(min = Kirigami.Touch.target).padding(horizontal = Kirigami.Units.largeSpacing),
        ),
        Arrangement.spacedBy(Kirigami.Units.largeSpacing), Alignment.CenterVertically,
    ) {
        Row {
            code.forEach { digit ->
                // Only the digits that change roll, like a counter.
                AnimatedContent(digit, transitionSpec = {
                    (slideInVertically(Kirigami.Motion.medium()) { it } + fadeIn(Kirigami.Motion.color())) togetherWith
                        (slideOutVertically(Kirigami.Motion.medium()) { -it } + fadeOut(Kirigami.Motion.color()))
                }, label = "digit") { KText(it.toString(), style = Kirigami.Fonts.fixedWidthFont) }
            }
        }
        KTimeRing(left)
    }
}

/**
 * The time that something has left, as a ring that empties. Only a drawing: put the time in the words next to it.
 *
 * @param left from 1 to 0. It turns to the warning colour near the end.
 */
@Composable
fun KTimeRing(left: Float, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    val colors = Kirigami.Theme
    val arc by animateFloatAsState(left.coerceIn(0f, 1f), Kirigami.Motion.slow(), label = "left")
    Canvas(modifier.size(size)) {
        val line = 2.5.dp.toPx()
        val corner = Offset(line / 2, line / 2)
        val area = Size(this.size.width - line, this.size.height - line)
        drawArc(colors.separatorColor, 0f, 360f, false, corner, area, style = Stroke(line))
        drawArc(
            if (left <= ENDING) colors.neutralTextColor else colors.highlightColor,
            -90f, 360f * arc.coerceIn(0f, 1f), false, corner, area, style = Stroke(line, cap = StrokeCap.Round),
        )
    }
}

/** Five seconds of the usual thirty. */
private const val ENDING = 5f / 30
