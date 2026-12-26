package org.kryptopass.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Short, clear vibrations for the few moments that deserve one. Phones without a good motor may stay still. */
@Stable
class KHaptics internal constructor(private val feedback: HapticFeedback) {
    /** Something the user asked for is done: copied, unlocked, saved. */
    fun confirm() = feedback.performHapticFeedback(HapticFeedbackType.Confirm)

    /** It was refused: wrong password, invalid data. Always next to a text that explains it. */
    fun reject() = feedback.performHapticFeedback(HapticFeedbackType.Reject)

    /** A drag went past the point where letting go does something, or came back from it. */
    internal fun threshold(passed: Boolean) = feedback.performHapticFeedback(
        if (passed) HapticFeedbackType.GestureThresholdActivate else HapticFeedbackType.SegmentTick,
    )

    internal fun toggle(on: Boolean) =
        feedback.performHapticFeedback(if (on) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
}

@Composable
fun rememberKHaptics(): KHaptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { KHaptics(feedback) }
}

/**
 * From 0 at rest to 1 while pressed or dragged. A tap shorter than the animation still completes its
 * way in before coming back, so quick taps are seen too. It can pass its ends slightly: clamp it for colours.
 */
@Composable
internal fun rememberPress(source: InteractionSource): Animatable<Float, AnimationVector1D> {
    val press = remember(source) { Animatable(0f, FRACTION_THRESHOLD) }
    LaunchedEffect(source) {
        val active = mutableSetOf<Interaction>()
        var running: Job? = null
        source.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press, is DragInteraction.Start -> active += interaction
                is PressInteraction.Release -> active -= interaction.press
                is PressInteraction.Cancel -> active -= interaction.press
                is DragInteraction.Stop -> active -= interaction.start
                is DragInteraction.Cancel -> active -= interaction.start
                else -> return@collect
            }
            val entering = running
            if (active.isNotEmpty()) {
                entering?.cancel()
                running = launch { press.animateTo(1f, Kirigami.Motion.fast()) }
            } else running = launch {
                if (interaction is PressInteraction.Release) entering?.join()
                press.animateTo(0f, Kirigami.Motion.fast())
            }
        }
    }
    return press
}

internal const val FRACTION_THRESHOLD = 0.001f

/** Sinks under the finger by about [depth] on each side, so wide and narrow buttons feel alike. */
internal fun Modifier.sink(press: Animatable<Float, AnimationVector1D>, depth: Dp = 2.dp): Modifier = graphicsLayer {
    if (size.width > 0f) {
        val scale = 1f - press.value * (2 * depth.toPx() / size.width).coerceAtMost(0.12f)
        scaleX = scale
        scaleY = scale
    }
}

/**
 * The mark of the selected item, which slides to the next one instead of jumping, and the glow of the
 * item under the finger. Both are painted here, as one: on release the glow waits where it is and the
 * mark absorbs it. Painted apart they add up while they cross, and that flash looks like a dropped frame.
 */
@Stable
internal class SlidingSelection {
    private val left = Animatable(0f)
    private val right = Animatable(0f)
    private var top = 0f
    private var bottom = 0f
    private var owner: Any? = null
    private var placed by mutableStateOf(false)
    private val glow = Animatable(0f, FRACTION_THRESHOLD)
    private var glowOwner: Any? = null
    private var glowBounds by mutableStateOf(Rect.Zero)

    /** Where the mark is now, or null before the first layout. */
    val mark: Rect? get() = if (placed) Rect(left.value, top, right.value, bottom) else null

    suspend fun moveTo(item: Any, bounds: Rect) {
        top = bounds.top
        bottom = bounds.bottom
        if (!placed || owner === item) {
            // First layout, rotation or a new text size: there is nothing to travel.
            owner = item
            left.snapTo(bounds.left)
            right.snapTo(bounds.right)
            placed = true
            return
        }
        owner = item
        // The edge that goes ahead is quicker, so the mark stretches on its way.
        val forward = bounds.left > left.value
        coroutineScope {
            launch { left.animateTo(bounds.left, if (forward) Kirigami.Motion.medium() else Kirigami.Motion.fast()) }
            launch { right.animateTo(bounds.right, if (forward) Kirigami.Motion.fast() else Kirigami.Motion.medium()) }
        }
    }

    suspend fun press(item: Any, bounds: Rect) {
        if (glowOwner !== item) glow.snapTo(0f)
        glowOwner = item
        glowBounds = bounds
        glow.animateTo(1f, Kirigami.Motion.color())
    }

    /** @param absorbed the mark covers the whole item, so its glow can wait for it. */
    suspend fun release(item: Any, absorbed: Boolean) {
        if (glowOwner !== item) return
        // A quick tap stops the glow where it is: growing now would light the item twice.
        glow.stop()
        if (absorbed) {
            repeat(FRAMES_TO_SELECT) { if (owner !== item) withFrameNanos {} }
            if (owner === item) {
                snapshotFlow { mark?.let { it.left <= glowBounds.left + 1 && it.right >= glowBounds.right - 1 } == true }.first { it }
                glow.snapTo(0f)
                return
            }
        }
        glow.animateTo(0f, Kirigami.Motion.color())
    }

    /** Paints the glow only outside [covered], so it never adds up with the mark. */
    fun DrawScope.drawGlow(color: Color, covered: Rect?) {
        val strength = glow.value.coerceIn(0f, 1f)
        if (strength == 0f) return
        val radius = CornerRadius(Kirigami.Units.cornerRadius.toPx())
        val hole = Path().apply { if (covered != null) addRoundRect(RoundRect(covered, radius)) }
        clipPath(hole, ClipOp.Difference) {
            drawRoundRect(color.copy(alpha = color.alpha * strength), glowBounds.topLeft, glowBounds.size, radius)
        }
    }

    private companion object {
        /** From the release to the new selection: the click, its recomposition and its effect. */
        const val FRAMES_TO_SELECT = 3
    }
}

internal val LocalSlidingSelection = staticCompositionLocalOf<SlidingSelection?> { null }

/** Tells [selection] where this item is, when it is under the finger and when it becomes the selected one. */
@Composable
internal fun Modifier.selectionTarget(
    selection: SlidingSelection, selected: Boolean, source: InteractionSource, absorbed: Boolean,
): Modifier {
    val item = remember { Any() }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    LaunchedEffect(selection, selected, bounds) {
        val area = bounds
        if (selected && area != null) selection.moveTo(item, area)
    }
    LaunchedEffect(selection, source) {
        source.interactions.collectLatest { interaction ->
            when (interaction) {
                is PressInteraction.Press -> bounds?.let { selection.press(item, it) }
                is PressInteraction.Release -> selection.release(item, absorbed)
                is PressInteraction.Cancel -> selection.release(item, false)
            }
        }
    }
    return onPlaced { bounds = it.boundsInParent() }
}
