package org.kryptopass.design

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What a row gives when it is pulled.
 *
 * @param preview uncovered piece by piece as the row moves. Never a password: use dots, always the same number.
 * @param actionLabel the whole action in words, for TalkBack.
 */
@Immutable
class KPull(val label: String, val preview: String, val actionLabel: String, val onPull: () -> Unit)

enum class KPullSide { ToEnd, ToStart }

/** An order to open the row by itself, once for each instance. */
class KPullReplay(val side: KPullSide)

/**
 * A row that is pulled sideways to take something out of it, one thing on each side. It stretches like a rubber
 * band, clicks into place and stays locked there: from then on only going back a good part of the way frees it.
 * It acts on release, never before, so going back cancels it.
 *
 * The gesture is a shortcut: the screen must offer the same action in a visible place too.
 *
 * @param hint when it becomes a side, the row opens a little that way once and closes, to show that it can be
 * pulled. Pass null as soon as the user knows the gesture: a hint that never stops becomes noise.
 * @param replay opens the row as if it had been pulled, without acting: when a button did the same thing, it shows
 * what was taken and teaches the gesture.
 * @param onGrab a new pull begins: the time to clear what the last one left on the row.
 * @param content the row. It must apply the modifier it receives, which moves it and gives TalkBack the actions.
 */
@Composable
fun KPullRow(
    toEnd: KPull?, toStart: KPull?, modifier: Modifier = Modifier,
    hint: KPullSide? = null, replay: KPullReplay? = null, onGrab: () -> Unit = {}, content: @Composable (Modifier) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberKHaptics()
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val row = remember(density) { with(density) { PullState(PullCurve(boxWidth().toPx() + (EDGE + BESIDE).toPx(), travel.toPx())) } }
    val end by rememberUpdatedState(toEnd)
    val start by rememberUpdatedState(toStart)
    fun at(side: KPullSide) = if (side == KPullSide.ToEnd) end else start

    LaunchedEffect(row, replay) { if (replay != null) at(replay.side)?.let { row.replay(replay.side, it) } }
    LaunchedEffect(row, hint) {
        // The previous hint may have been cut halfway: the row always closes before anything else.
        row.close()
        if (hint != null && at(hint) != null) row.peek(hint)
    }

    val drag = Modifier.draggable(
        rememberDraggableState { delta -> row.drag(delta, start != null, end != null, scope, haptics) },
        Orientation.Horizontal, enabled = toEnd != null || toStart != null, reverseDirection = rtl,
        onDragStarted = { onGrab(); row.grab() },
        onDragStopped = { velocity -> row.release(velocity, at(row.side)) },
    )
    val actions = listOfNotNull(toEnd, toStart).map { pull -> CustomAccessibilityAction(pull.actionLabel) { pull.onPull(); true } }
    Box(modifier.then(drag)) {
        val open by remember(row) { derivedStateOf { row.gap > 1f } }
        val pull = row.taken ?: if (row.side == KPullSide.ToEnd) toEnd else toStart
        if (open && pull != null) PulledOut(
            pull, row,
            Modifier.matchParentSize().layout { measurable, constraints ->
                val width = row.gap.roundToInt().coerceIn(0, constraints.maxWidth)
                val placeable = measurable.measure(Constraints.fixed(width, constraints.maxHeight))
                layout(constraints.maxWidth, constraints.maxHeight) {
                    placeable.placeRelative(if (row.side == KPullSide.ToEnd) 0 else constraints.maxWidth - width, 0)
                }
            },
        )
        Box(Modifier.fadeOut { row.offset * if (rtl) -1 else 1 }, propagateMinConstraints = true) {
            content(
                Modifier.semantics { if (actions.isNotEmpty()) customActions = actions }
                    .graphicsLayer { translationX = row.offset * if (rtl) -1 else 1 },
            )
        }
    }
}

/** What leaves by one edge fades away there, instead of being cut. It comes in little by little with [shift], in pixels. */
private fun Modifier.fadeOut(shift: () -> Float) = graphicsLayer {
    // A layer of its own only while it moves: rows at rest cost nothing.
    compositingStrategy = if (shift() == 0f) CompositingStrategy.Auto else CompositingStrategy.Offscreen
}.drawWithContent {
    drawContent()
    val moved = shift()
    if (moved == 0f) return@drawWithContent
    val reach = FADE.toPx()
    val edge = Color.Black.copy(alpha = 1 - (abs(moved) / reach).coerceIn(0f, 1f))
    val brush = if (moved < 0f) Brush.horizontalGradient(listOf(edge, Color.Black), 0f, reach)
    else Brush.horizontalGradient(listOf(Color.Black, edge), size.width - reach, size.width)
    drawRect(brush, blendMode = BlendMode.DstIn)
}

/**
 * Distances of a pull, always positive: from how far the finger went to how far the row goes.
 *
 * @param open what the row leaves open once locked. @param travel what the finger covers to lock it.
 */
internal class PullCurve(val open: Float, val travel: Float) {
    fun row(finger: Float, locked: Boolean): Float =
        if (locked) open + rubber(finger - travel, open * GIVE) else rubber(finger, open * STRETCH)

    /** Leaving takes a good part of the way back: that is what locks it. */
    fun locks(finger: Float, locked: Boolean): Boolean = finger >= if (locked) travel * (1 - LOCK) else travel

    /** The finger that would leave the row at [row], short of locking: to catch it while it returns. */
    fun fingerFor(row: Float): Float {
        val end = open * STRETCH
        return (if (row < end) row * end / (end - row) else travel).coerceIn(0f, travel * 0.9f)
    }

    /** The band of iOS's scroll views, both ways: it starts with the finger and each step moves it less, up to [end]. */
    private fun rubber(finger: Float, end: Float) = finger / (abs(finger) / end + 1f)

    private companion object {
        /** Openings that the free row would stretch to, if it never locked. */
        const val STRETCH = 1.6f
        /** What a locked row still moves, so that it feels held and not frozen. */
        const val GIVE = 0.06f
        /** Part of the way that the finger goes back to free it. */
        const val LOCK = 0.4f
    }
}

@Stable
internal class PullState(private val curve: PullCurve) {
    private var finger by mutableFloatStateOf(0f)
    private var dragging by mutableStateOf(false)
    /** What the row still has to travel to be where the finger says: the click into place, or the way home. */
    private val lag = Animatable(0f)
    var side by mutableStateOf(KPullSide.ToEnd)
        private set
    var locked by mutableStateOf(false)
        private set
    /** Stays drawn while the row returns, even if the row already offers something else. */
    var taken by mutableStateOf<KPull?>(null)
        private set

    private val sign get() = if (side == KPullSide.ToEnd) 1 else -1
    val offset: Float get() = sign * (curve.row(abs(finger), locked) + lag.value)
    /** What the row leaves open. Nothing when its bounce takes it to the other side. */
    val gap: Float get() = (offset * sign).coerceAtLeast(0f)
    /** From 0 to 1, how much is open. */
    val opened: Float get() = (gap / curve.open).coerceIn(0f, 1f)
    /** From 0 to 1, how close it is to locking. */
    val towardsLock: Float get() = if (dragging) (abs(finger) / curve.travel).coerceIn(0f, 1f) else opened

    suspend fun grab() {
        val at = gap
        finger = sign * curve.fingerFor(at)
        locked = false
        taken = null
        dragging = true
        val rest = at - curve.row(abs(finger), false)
        lag.snapTo(rest)
        if (rest != 0f) lag.animateTo(0f, Kirigami.Motion.medium())
    }

    fun drag(delta: Float, toStart: Boolean, toEnd: Boolean, scope: CoroutineScope, haptics: KHaptics) {
        val to = (finger + delta).coerceIn(if (toStart) -Float.MAX_VALUE else 0f, if (toEnd) Float.MAX_VALUE else 0f)
        val before = curve.row(abs(finger), locked)
        val was = locked
        if (to != 0f) side = if (to > 0) KPullSide.ToEnd else KPullSide.ToStart
        finger = to
        locked = curve.locks(abs(to), was)
        if (locked == was) return
        haptics.threshold(locked)
        // The curve jumps when it locks, and the spring turns the jump into a click.
        val jump = before - curve.row(abs(to), locked)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lag.snapTo(lag.value + jump)
            lag.animateTo(0f, Kirigami.Motion.fast())
        }
    }

    suspend fun release(velocity: Float, pull: KPull?) {
        val from = gap
        val outwards = velocity * sign
        val chosen = pull?.takeIf { takes(outwards) }
        val fastest = MAX_SPEED * from.coerceAtLeast(1f)
        dragging = false
        taken = chosen
        finger = 0f
        locked = false
        lag.snapTo(from)
        chosen?.onPull?.invoke()
        lag.animateTo(0f, Kirigami.Motion.elastic(), outwards.coerceIn(-fastest, fastest))
        taken = null
    }

    /** A flick back always cancels; a flick out needs less distance. */
    private fun takes(outwards: Float): Boolean {
        val flick = curve.travel * FLICK
        return outwards >= -flick && (locked || outwards > flick && towardsLock > 0.4f)
    }

    /** Waits for the finger and for the way home, and closes what was left open. */
    suspend fun close() {
        snapshotFlow { !dragging && taken == null && !lag.isRunning }.first { it }
        if (lag.value != 0f) lag.animateTo(0f, Kirigami.Motion.medium())
    }

    /** Opens a little and lets go, as a finger would. Touching the row cancels it. */
    suspend fun peek(towards: KPullSide) {
        side = towards
        lag.animateTo(curve.open * 0.45f, Kirigami.Motion.slow())
        lag.animateTo(0f, Kirigami.Motion.elastic())
    }

    /** The whole pull without a finger. Marked as taken from the start, so a hint waits for its end. */
    suspend fun replay(towards: KPullSide, pull: KPull) {
        if (dragging) return
        side = towards
        taken = pull
        try {
            lag.animateTo(curve.open, Kirigami.Motion.medium())
            delay(READING_TIME)
            lag.animateTo(0f, Kirigami.Motion.elastic())
        } finally {
            if (taken === pull) taken = null
        }
    }

    private companion object {
        /** Travels per second from which a movement is a flick. */
        const val FLICK = 5f
        /** Openings per second. A violent flick must not throw the row across the screen. */
        const val MAX_SPEED = 12f
        /** To read one word. It is not part of the movement, so it stays when animations are removed. */
        const val READING_TIME = 450L
    }
}

/** What shows in the gap the row leaves. */
@Composable
private fun PulledOut(pull: KPull, row: PullState, modifier: Modifier) {
    val colors = Kirigami.Theme
    val whole = row.taken != null || row.locked
    // Locking gives a small push, to be seen as well as felt.
    val pop = remember { Animatable(0f, FRACTION_THRESHOLD) }
    LaunchedEffect(whole) { if (whole) pop.animateTo(0f, Kirigami.Motion.elastic(), 4f) }
    val ready by animateFloatAsState(if (whole) 1f else 0f, Kirigami.Motion.color(), label = "ready")
    Box(
        modifier.clearAndSetSemantics {}
            .padding(
                start = if (row.side == KPullSide.ToEnd) EDGE else BESIDE, end = if (row.side == KPullSide.ToEnd) BESIDE else EDGE,
                top = Kirigami.Units.smallSpacing / 2, bottom = Kirigami.Units.smallSpacing / 2,
            )
            .clip(Kirigami.Shapes.corner)
            .drawBehind { drawRect(colors.highlightColor, alpha = (0.12f + 0.28f * ready).coerceIn(0f, 1f)) }
            .border(Kirigami.Units.border, colors.highlightColor.copy(alpha = ready.coerceIn(0f, 1f)), Kirigami.Shapes.corner),
    ) {
        Column(
            // Already in its final place, by the edge of the screen: the row uncovers it, it does not follow the row.
            Modifier.layout { measurable, constraints ->
                val placeable = measurable.measure(Constraints())
                val width = maxOf(constraints.maxWidth, boxWidth().roundToPx())
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val inset = (width - placeable.width) / 2
                    placeable.placeRelative(
                        if (row.side == KPullSide.ToEnd) inset else constraints.maxWidth - inset - placeable.width,
                        (constraints.maxHeight - placeable.height) / 2,
                    )
                }
            }.graphicsLayer { scaleX = 1f + pop.value; scaleY = scaleX },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row {
                pull.preview.forEachIndexed { index, piece ->
                    // The ones by the edge of the screen are uncovered first.
                    val place = (if (row.side == KPullSide.ToEnd) index + 1f else pull.preview.length - index.toFloat()) / pull.preview.length
                    KText(
                        piece.toString(),
                        Modifier.graphicsLayer { alpha = if (whole) 1f else ((row.towardsLock - place * 0.8f) / 0.15f).coerceIn(0f, 1f) },
                        style = Kirigami.Fonts.fixedWidthFont, color = colors.textColor,
                    )
                }
            }
            // The name waits until it fits: cut in half it reads as a mistake.
            val named = Modifier.graphicsLayer { alpha = if (whole) 1f else ((row.opened - 0.8f) / 0.15f).coerceIn(0f, 1f) }
            KText(pull.label, named, style = Kirigami.Fonts.smallFont, color = colors.textColor, maxLines = 1)
        }
    }
}

/** Enough for a code and its name with air around them. It grows with the size of the letters. */
private fun Density.boxWidth() = 70.sp.toDp() + 24.dp
/** What separates the box from the edge of the screen, and from the row. */
private val EDGE = 8.dp
private val BESIDE = 4.dp
/** How much of the row is fading at the edge it leaves by. */
private val FADE = 40.dp
/** How far the finger goes until the row locks: the strength of the gesture. Google's examples use 56 dp. */
private val travel = 60.dp
