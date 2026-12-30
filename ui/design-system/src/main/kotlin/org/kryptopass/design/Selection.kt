package org.kryptopass.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/*
 * Drawn as qqc2-breeze-style does. Pass a null callback inside a row that already handles the tap:
 * the control is then only a picture, and TalkBack reads the row once.
 */

@Composable
fun KSwitch(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val haptics = rememberKHaptics()
    val change: ((Boolean) -> Unit)? = onCheckedChange?.let { { on -> haptics.toggle(on); it(on) } }
    val touch = if (change == null) Modifier else Modifier.minimumInteractiveComponentSize().focusRing(source, corner = switchHeight / 2)
        .toggleable(checked, source, indication = null, enabled = enabled, role = Role.Switch, onValueChange = change)
    SwitchHandle(checked, source, change, modifier.then(touch).alpha(if (enabled) 1f else DISABLED_ALPHA), enabled)
}

/**
 * The drawing of a switch. Its handle grows while [source] is pressed and follows a sideways drag; taps
 * and semantics belong to whoever owns [source], which can be a whole row.
 */
@Composable
internal fun SwitchHandle(
    checked: Boolean, source: MutableInteractionSource, onDragged: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier, enabled: Boolean = true,
) = KColorSet(ColorSet.Button) {
    val colors = Kirigami.Theme
    val press = rememberPress(source)
    val position = remember { Animatable(if (checked) 1f else 0f, FRACTION_THRESHOLD) }
    val current by rememberUpdatedState(checked)
    val scope = rememberCoroutineScope()
    val travel = with(LocalDensity.current) { (switchWidth - switchHeight).toPx() }
    LaunchedEffect(checked) { position.animateTo(if (checked) 1f else 0f, Kirigami.Motion.fast()) }
    val drag = if (onDragged == null) Modifier else Modifier.draggable(
        rememberDraggableState { delta -> scope.launch { position.snapTo((position.value + delta / travel).coerceIn(0f, 1f)) } },
        Orientation.Horizontal, enabled, source, reverseDirection = LocalLayoutDirection.current == LayoutDirection.Rtl,
        onDragStopped = { velocity ->
            val speed = velocity / travel
            val on = if (abs(speed) > FLING) speed > 0 else position.value > 0.5f
            if (on != current) onDragged(on)
            position.animateTo(if (on) 1f else 0f, Kirigami.Motion.fast(), speed)
            // Whoever owns the state may have refused the change.
            if (on != current) position.animateTo(if (current) 1f else 0f, Kirigami.Motion.fast())
        },
    )
    Canvas(modifier.then(drag).size(switchWidth, switchHeight)) {
        val margin = size.height / 6
        val groove = Size(size.width, size.height - margin * 2)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val at = position.value.coerceIn(0f, 1f)
        val stretch = 5.dp.toPx() * press.value.coerceAtLeast(0f)
        val handle = Size(size.height + stretch, size.height)
        // The handle grows towards the free side, so its outer edge never leaves the switch.
        val left = (size.width - handle.width) * if (rtl) 1 - at else at
        val centre = left + handle.width / 2
        framedRect(Offset(0f, margin), groove, groove.height / 2, colors.backgroundColor, colors.separatorColor)
        if (at > 0f) clipRect(left = if (rtl) centre else 0f, right = if (rtl) size.width else centre) {
            framedRect(Offset(0f, margin), groove, groove.height / 2, colors.alternateBackgroundColor, colors.focusColor)
        }
        framedRect(
            Offset(left, 0f), handle, size.height / 2, colors.backgroundColor,
            lerp(colors.separatorColor, colors.focusColor, maxOf(at, press.value.coerceIn(0f, 1f))),
        )
    }
}

private val switchWidth = 46.dp
private val switchHeight = 24.dp
/** Widths of the switch per second from which a flick decides, whatever the position. */
private const val FLING = 4f

@Composable
fun KCheckBox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    KColorSet(ColorSet.Button) {
        val colors = Kirigami.Theme
        val source = remember { MutableInteractionSource() }
        val mark by animateFloatAsState(if (checked) 1f else 0f, Kirigami.Motion.fast(), label = "mark")
        val fill by animateColorAsState(if (checked) colors.alternateBackgroundColor else colors.backgroundColor, Kirigami.Motion.color(), label = "fill")
        val touch = if (onCheckedChange == null) Modifier else
            Modifier.minimumInteractiveComponentSize().focusRing(source)
                .toggleable(checked, source, LocalIndication.current, enabled, Role.Checkbox, onCheckedChange)
        Canvas(modifier.then(touch).alpha(if (enabled) 1f else DISABLED_ALPHA).size(Kirigami.Units.iconSizes.smallMedium)) {
            framedRect(Offset.Zero, size, Kirigami.Units.cornerRadius.toPx(), fill, if (checked) colors.focusColor else colors.separatorColor)
            // The mark is uncovered from left to right, as in Breeze.
            clipRect(right = size.width * mark.coerceIn(0f, 1f)) {
                val path = Path().apply {
                    moveTo(size.width * 0.26f, size.height * 0.52f)
                    lineTo(size.width * 0.43f, size.height * 0.69f)
                    lineTo(size.width * 0.74f, size.height * 0.34f)
                }
                drawPath(path, colors.textColor, style = Stroke(2.dp.toPx(), cap = StrokeCap.Square, join = StrokeJoin.Miter))
            }
        }
    }

@Composable
fun KRadioButton(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true) =
    KColorSet(ColorSet.Button) {
        val colors = Kirigami.Theme
        val source = remember { MutableInteractionSource() }
        val dot by animateFloatAsState(if (selected) 1f else 0f, Kirigami.Motion.fast(), label = "dot")
        val touch = if (onClick == null) Modifier else
            Modifier.minimumInteractiveComponentSize().focusRing(source, corner = Kirigami.Units.iconSizes.smallMedium / 2)
                .selectable(selected, source, LocalIndication.current, enabled, Role.RadioButton, onClick)
        Canvas(modifier.then(touch).alpha(if (enabled) 1f else DISABLED_ALPHA).size(Kirigami.Units.iconSizes.smallMedium)) {
            framedRect(
                Offset.Zero, size, size.height / 2,
                if (selected) colors.alternateBackgroundColor else colors.backgroundColor,
                if (selected) colors.focusColor else colors.separatorColor,
            )
            if (dot > 0f) drawCircle(colors.textColor, size.height * 0.2f * dot)
        }
    }

/** A filled rounded rectangle whose frame stays inside its bounds. */
private fun DrawScope.framedRect(at: Offset, area: Size, radius: Float, fill: Color, frame: Color) {
    val line = Kirigami.Units.border.toPx()
    drawRoundRect(fill, at, area, CornerRadius(radius))
    drawRoundRect(
        frame, at + Offset(line / 2, line / 2), Size(area.width - line, area.height - line),
        CornerRadius(radius - line / 2), style = Stroke(line),
    )
}

/** A number chosen by dragging. [label] names it for TalkBack; write the value next to it, on the screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KSlider(value: Int, onValueChange: (Int) -> Unit, range: IntRange, label: String, modifier: Modifier = Modifier) = KColorSet(ColorSet.Button) {
    val colors = Kirigami.Theme
    val source = remember { MutableInteractionSource() }
    val press = rememberPress(source)
    val part = (value - range.first) / (range.last - range.first).toFloat()
    Slider(
        value.toFloat(), { onValueChange(it.roundToInt()) }, modifier.semantics { contentDescription = label },
        valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1, interactionSource = source,
        thumb = {
            Box(
                Modifier.focusRing(source, corner = 11.dp).size(22.dp).sink(press).background(colors.backgroundColor, CircleShape)
                    .border(Kirigami.Units.border, colors.focusColor, CircleShape),
            )
        },
        track = {
            Box(
                Modifier.fillMaxWidth().height(Kirigami.Units.mediumSpacing).clip(CircleShape).background(colors.separatorColor).drawBehind {
                    val width = size.width * part
                    drawRect(colors.highlightColor, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f), Size(width, size.height))
                },
            )
        },
    )
}

/**
 * One of a few, chosen by how it looks, as the themes in Plasma's settings. Three at most fit across a phone.
 *
 * @param preview fills a tile, which gives it its shape and its frame.
 */
@Composable
fun <T> KChoiceTiles(options: List<T>, selected: T, name: @Composable (T) -> String, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, preview: @Composable (T) -> Unit) =
    Row(modifier.fillMaxWidth().alpha(if (enabled) 1f else DISABLED_ALPHA).selectableGroup(), Arrangement.spacedBy(Kirigami.Units.largeSpacing)) {
        options.forEach { option ->
            val own = option == selected
            val source = remember { MutableInteractionSource() }
            val edge by animateColorAsState(if (own) Kirigami.Theme.highlightColor else Kirigami.Theme.separatorColor, Kirigami.Motion.color(), label = "edge")
            Column(
                Modifier.weight(1f).sink(rememberPress(source)).focusRing(source).selectable(own, source, null, enabled, Role.RadioButton) { onSelect(option) }.padding(Kirigami.Units.smallSpacing),
                Arrangement.spacedBy(Kirigami.Units.smallSpacing), Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(0.8f).clip(Kirigami.Shapes.card)) {
                    preview(option)
                    // Over the drawing, so that no drawing can cover it.
                    Box(Modifier.matchParentSize().border(if (own) 2.dp else Kirigami.Units.border, edge, Kirigami.Shapes.card))
                }
                KText(name(option), style = if (own) Kirigami.Fonts.defaultFontBold else Kirigami.Fonts.defaultFont, maxLines = 1)
            }
        }
    }
