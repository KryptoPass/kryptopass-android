package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** [Primary] is the one main action of a screen; [Flat] is for actions beside content. */
enum class KButtonStyle { Normal, Primary, Flat, Danger }

internal const val DISABLED_ALPHA = 0.5f

/** Breeze's button: framed, and filled with the highlight while pressed or when it is the main action. */
@Composable
fun KButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    icon: KdeIcon? = null, style: KButtonStyle = KButtonStyle.Normal, enabled: Boolean = true, busy: Boolean = false,
) = KColorSet(ColorSet.Button) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    val colors = Kirigami.Theme
    val rest = when (style) {
        KButtonStyle.Normal -> colors.backgroundColor
        KButtonStyle.Primary -> colors.alternateBackgroundColor
        KButtonStyle.Flat -> colors.backgroundColor.copy(alpha = 0f)
        KButtonStyle.Danger -> colors.negativeBackgroundColor
    }
    val down = when (style) {
        KButtonStyle.Primary -> lerp(rest, colors.focusColor, 0.35f)
        KButtonStyle.Danger -> lerp(rest, colors.negativeTextColor, 0.35f)
        else -> colors.alternateBackgroundColor
    }
    val frame by animateColorAsState(
        when {
            style == KButtonStyle.Danger -> colors.negativeTextColor
            style == KButtonStyle.Primary -> colors.focusColor
            style == KButtonStyle.Flat -> Color.Transparent
            else -> colors.separatorColor
        }, Kirigami.Motion.color(), label = "frame",
    )
    Row(
        modifier.minimumInteractiveComponentSize().sink(press).focusRing(source).alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clip(Kirigami.Shapes.corner).drawBehind { drawRect(lerp(rest, down, press.value.coerceIn(0f, 1f))) }
            .border(Kirigami.Units.border, frame, Kirigami.Shapes.corner)
            .clickable(source, indication = null, enabled = enabled && !busy, role = Role.Button, onClick = onClick)
            .defaultMinSize(minHeight = Kirigami.Touch.button)
            .padding(horizontal = Kirigami.Touch.pageMargin, vertical = Kirigami.Units.mediumSpacing),
        Arrangement.spacedBy(Kirigami.Units.largeSpacing, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (busy) KSpinner(size = Kirigami.Units.iconSizes.small) else if (icon != null) KIcon(icon, null)
        KText(text)
    }
}

/**
 * A new [icon] is the other side of the same button: it turns over like a coin.
 *
 * @param label read by TalkBack and shown on long press.
 */
@Composable
fun KIconButton(
    icon: KdeIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, tint: Color = Kirigami.Theme.textColor,
) = KTooltip(label) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    Box(
        modifier.size(Kirigami.Touch.target).focusRing(source, INNER_RING).alpha(if (enabled) 1f else DISABLED_ALPHA).clip(Kirigami.Shapes.corner)
            .clickable(source, LocalIndication.current, enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center,
    ) {
        val coin = remember { Coin(icon) }
        LaunchedEffect(icon) { coin.show(icon) }
        KIcon(coin.face, null, Modifier.sink(press).graphicsLayer { rotationY = coin.angle; cameraDistance = 16f }, tint = tint)
    }
}

/** Two faces and one turn between them. Changing again halfway goes on from where it was. */
@Stable
private class Coin(first: KdeIcon) {
    private var back by mutableStateOf(first)
    private var front by mutableStateOf(first)
    /** From 0, the back is in sight, to 180, the front is. */
    private val turn = Animatable(180f)
    private val turned by derivedStateOf { turn.value >= 90f }
    val face get() = if (turned) front else back
    val angle get() = if (turned) turn.value - 180f else turn.value

    suspend fun show(icon: KdeIcon) {
        if (icon == front) return
        if (turned) { back = front; turn.snapTo(turn.value - 180f) }
        front = icon
        turn.animateTo(180f, Kirigami.Motion.turn())
    }
}

/** A filter or tag that stays on or off (`Kirigami.Chip`). */
@Composable
fun KChip(
    text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier,
    icon: KdeIcon? = null, enabled: Boolean = true,
) = KColorSet(ColorSet.Header) {
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    val colors = Kirigami.Theme
    val rest by animateColorAsState(
        if (checked) lerp(colors.backgroundColor, colors.highlightColor, 0.2f) else colors.backgroundColor,
        Kirigami.Motion.color(), label = "fill",
    )
    val down = lerp(colors.backgroundColor, colors.highlightColor, 0.3f)
    val frame by animateColorAsState(if (checked) colors.highlightColor else colors.separatorColor, Kirigami.Motion.color(), label = "frame")
    Row(
        modifier.minimumInteractiveComponentSize().sink(press).focusRing(source).alpha(if (enabled) 1f else DISABLED_ALPHA)
            .clip(Kirigami.Shapes.corner).drawBehind { drawRect(lerp(rest, down, press.value.coerceIn(0f, 1f))) }.border(Kirigami.Units.border, frame, Kirigami.Shapes.corner)
            .toggleable(checked, source, indication = null, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)
            .defaultMinSize(minHeight = Kirigami.Units.iconSizes.medium)
            .padding(horizontal = Kirigami.Units.largeSpacing * 1.5f),
        Arrangement.spacedBy(Kirigami.Units.mediumSpacing), Alignment.CenterVertically,
    ) {
        if (icon != null) KIcon(icon, null, size = Kirigami.Units.iconSizes.small)
        KText(text, style = Kirigami.Fonts.smallFont, maxLines = 1)
    }
}

/** The main action floating over a list. */
@Composable
fun KFloatingButton(icon: KdeIcon, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) = KColorSet(ColorSet.Button) {
    val colors = Kirigami.Theme
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.size(Kirigami.Units.gridUnit * 3).sink(rememberPress(source)).focusRing(source, corner = 8.dp).clip(Kirigami.Shapes.card).background(colors.alternateBackgroundColor)
            .border(Kirigami.Units.border, colors.focusColor, Kirigami.Shapes.card)
            .clickable(source, LocalIndication.current, role = Role.Button, onClick = onClick),
        Alignment.Center,
    ) { KIcon(icon, label) }
}
