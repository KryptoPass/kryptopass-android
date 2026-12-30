package org.kryptopass.design

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Pulling a page down from its top to bring it up to date. The page stretches like rubber, [KRefreshArrows]
 * complete themselves in the gap and the line of [KBusyHeader] grows. Letting go when they are complete starts the work.
 * The arrows only ask: from then on the line tells.
 *
 * Give it to the header and, with [pullDown], to the content that scrolls. A gesture cannot be seen, so offer the
 * same action once in a menu too.
 */
@Stable
class KPullDown internal constructor(private val scope: CoroutineScope, private val haptics: KHaptics, private val full: Float) {
    internal var enabled by mutableStateOf(true)
    internal var onPull: () -> Unit = {}
    /** The person asked for it, so its result is shown however short it is. */
    internal var asked = false
    /** It was let go in time: the line stays whole while it hands over to the work. */
    internal var fired by mutableStateOf(false)
        private set
    private var dragged by mutableFloatStateOf(0f)
    private var release: Job? = null

    /** From 0 to 1, where letting go starts it. */
    internal val amount get() = (dragged / full).coerceIn(0f, 1f)

    /** From 0 to 1, how far the page has given way: a lot at first and less and less. Just below 0 while it bounces. */
    internal val stretch get() = 1 - exp(-1.2f * dragged / full)

    private fun drag(by: Float) {
        release?.cancel()
        fired = false
        val before = amount == 1f
        dragged = (dragged + by).coerceIn(0f, full * 2f)
        if ((amount == 1f) != before) haptics.threshold(!before)
    }

    internal val connection = object : NestedScrollConnection {
        // On the way back the line empties first, and only then the page scrolls.
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y >= 0f || dragged <= 0f) return Offset.Zero
            val taken = maxOf(available.y, -dragged)
            drag(taken)
            return Offset(0f, taken)
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // Arriving at the top with a fling is not asking for anything.
            if (source != NestedScrollSource.UserInput || available.y <= 0f || !enabled) return Offset.Zero
            drag(available.y)
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            if (dragged <= 0f) return Velocity.Zero
            if (amount == 1f && enabled) { asked = true; fired = true; onPull() }
            release = scope.launch {
                animate(dragged, 0f, animationSpec = Kirigami.Motion.elastic()) { value, _ -> dragged = value }
                fired = false
            }
            return available
        }
    }
}

/** @param enabled false while it is already working. */
@Composable
fun rememberKPullDown(enabled: Boolean = true, onPull: () -> Unit): KPullDown {
    val scope = rememberCoroutineScope()
    val haptics = rememberKHaptics()
    val full = with(LocalDensity.current) { 190.dp.toPx() }
    return remember(scope, haptics, full) { KPullDown(scope, haptics, full) }.also { SideEffect { it.enabled = enabled; it.onPull = onPull } }
}

/** For the parent of what scrolls. */
fun Modifier.pullDown(state: KPullDown): Modifier =
    nestedScroll(state.connection).graphicsLayer { translationY = state.stretch * GAP.toPx() }

/** The arrows in the gap. They take no room in the header, so that nothing else moves because of them. */
@Composable
internal fun PullArrows(state: KPullDown) {
    val pulling by remember(state) { derivedStateOf { state.amount > 0f } }
    if (!pulling) return
    val full by remember(state) { derivedStateOf { state.amount == 1f || state.fired } }
    val room = Modifier.layout { measurable, limits ->
        val arrows = measurable.measure(limits)
        layout(arrows.width, 0) { arrows.place(0, 0) }
    }
    Box(room.fillMaxWidth().height(GAP), Alignment.TopCenter) {
        KRefreshArrows(
            { state.amount }, full,
            Modifier.graphicsLayer {
                val gap = state.stretch * GAP.toPx()
                translationY = (gap - size.height) / 2
                val scale = (gap / 40.dp.toPx()).coerceIn(0f, 1f)
                scaleX = scale; scaleY = scale
            },
        )
    }
}

/**
 * Two arrows that chase each other, after Breeze's `view-refresh`. They are drawn while they turn into place; once
 * [complete] they light up, grow a little and make one more half turn. Only a drawing: it says nothing to a screen
 * reader, so whoever uses it tells what is happening.
 *
 * @param amount from 0 to 1, how much of them is drawn. Read while drawing, so that a finger can drive it.
 */
@Composable
fun KRefreshArrows(amount: () -> Float, complete: Boolean, modifier: Modifier = Modifier, size: Dp = 24.dp) {
    val colors = Kirigami.Theme
    val ready by animateFloatAsState(if (complete) 1f else 0f, Kirigami.Motion.elastic(), label = "ready")
    Canvas(modifier.size(size)) {
        val drawn = amount().coerceIn(0f, 1f)
        if (drawn <= 0f) return@Canvas
        // Drawn on 22 pixels, as the icons of Breeze.
        val unit = this.size.minDimension / 22 * (1 + ready / 6)
        val color = lerp(colors.secondaryTextColor, colors.highlightColor, ready.coerceIn(0f, 1f))
        val stroke = Stroke(1.5f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val radius = 7.5f * unit
        val head = ((drawn - 0.6f) / 0.4f).coerceIn(0f, 1f) * 4f * unit
        // Each arrow stops well short of the other one's tail, so that the two never touch.
        val sweep = 144f * drawn
        val angle = 212f + sweep
        val tip = center + Offset(cos(angle * PI.toFloat() / 180), sin(angle * PI.toFloat() / 180)) * radius
        for (half in 0..1) rotate(-220f * (1 - drawn) + 180f * (half + ready)) {
            drawArc(color, 212f, sweep, false, center - Offset(radius, radius), Size(radius * 2, radius * 2), style = stroke)
            // The head rides on the end of its line, opened a little outwards to stay clear of it.
            if (head > 0f) rotate(angle + 25f, tip) {
                drawPath(Path().apply { moveTo(tip.x - head, tip.y); lineTo(tip.x, tip.y); lineTo(tip.x, tip.y - head) }, color, style = stroke)
            }
        }
    }
}

/** What the page can give way at most. */
private val GAP = 96.dp
