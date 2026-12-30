package org.kryptopass.design

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.sin
import kotlinx.coroutines.delay

/** What is going on, as the app knows it. How long each thing is shown is up to [KBusyLine]. */
enum class KBusyState { Idle, Working, Done, Failed, Attention }

/**
 * A header that tells what goes on behind the page: the line runs along its edge and, only when something needs the
 * person, [notice] unfolds below it. Wrap any `KTopBar` with it.
 *
 * @param text the state in words, for TalkBack.
 * @param notice what to do about it, usually a [KNoticeRow]. It is on the screen only during [KBusyState.Attention].
 * Without it the line says it alone, for pages that must not be interrupted, such as a form.
 * @param pull lets the person start the work by pulling the page down.
 */
@Composable
fun KBusyHeader(
    state: KBusyState, text: String, modifier: Modifier = Modifier,
    notice: (@Composable () -> Unit)? = null, pull: KPullDown? = null, header: @Composable () -> Unit,
) = Column(modifier) {
    Box {
        header()
        KBusyLine(state, text, Modifier.align(Alignment.BottomCenter), pull = pull)
    }
    if (notice != null) AnimatedVisibility(
        state == KBusyState.Attention,
        enter = expandVertically(Kirigami.Motion.medium()) + fadeIn(Kirigami.Motion.medium()),
        exit = shrinkVertically(Kirigami.Motion.medium()) + fadeOut(Kirigami.Motion.color()),
    ) { notice() }
    if (pull != null) PullArrows(pull)
}

/**
 * The ways in which a [KBusyLine] moves. All of them say how lit, wide and high each piece of the same line is, so
 * any of them can turn into any other.
 */
enum class KBusyFigure { Slide, Drops, Heart, Wave, Stack, Pendulum }

/**
 * Something is going on that nobody has to wait for: a thin line at the lower edge of a header. The longer it takes,
 * the more it changes, because the same loop again and again makes a wait longer. It cannot be tapped: when
 * something needs the person, [KBusyHeader] shows a row that can.
 *
 * It runs by itself. Work that ends at once is not shown, the result leaves after a moment even if [state] stays
 * in `Done` or `Failed`, and `Attention` lasts until the state changes.
 *
 * @param text the state in words, for TalkBack.
 * @param only always this figure, instead of one after another.
 */
@Composable
fun KBusyLine(state: KBusyState, text: String, modifier: Modifier = Modifier, only: KBusyFigure? = null, pull: KPullDown? = null) {
    val colors = Kirigami.Theme
    // What the line shows, which goes a little behind what happens.
    var shown by remember { mutableStateOf(if (state == KBusyState.Attention) state else KBusyState.Idle) }
    LaunchedEffect(state) {
        when (state) {
            KBusyState.Working -> {
                if (pull?.asked != true) delay(WORTH_SHOWING)
                pull?.asked = false
                shown = state
            }
            KBusyState.Done, KBusyState.Failed -> {
                if (shown == KBusyState.Working) { shown = state; delay(RESULT_TIME) }
                shown = KBusyState.Idle
            }
            else -> shown = state
        }
    }
    val working = shown == KBusyState.Working
    // On its way out it still has the colour of what it said.
    var outcome by remember { mutableStateOf(KBusyState.Done) }
    if (shown != KBusyState.Idle && shown != KBusyState.Working) outcome = shown
    val seen by animateFloatAsState(if (shown == KBusyState.Idle) 0f else 1f, Kirigami.Motion.medium(), label = "seen")
    // The result runs along the line and covers whatever it was doing.
    // A page that opens with the notice already given does not give it again.
    val told = remember { Animatable(if (shown == KBusyState.Attention) 1f else 0f, FRACTION_THRESHOLD) }
    LaunchedEffect(working) { if (working) told.snapTo(0f) else told.animateTo(1f, Kirigami.Motion.slow()) }
    var seconds by remember { mutableFloatStateOf(0f) }
    var still by remember { mutableStateOf(false) }
    LaunchedEffect(working) {
        if (!working) return@LaunchedEffect
        still = coroutineContext[MotionDurationScale]?.scaleFactor == 0f
        if (still) return@LaunchedEffect
        val start = withInfiniteAnimationFrameMillis { it }
        while (true) withInfiniteAnimationFrameMillis { seconds = (it - start) / 1000f }
    }
    val pulling by remember(pull) { derivedStateOf { (pull?.amount ?: 0f) > 0f } }
    if (shown == KBusyState.Idle && seen < 0.01f && !pulling) return
    Canvas(modifier.fillMaxWidth().height(12.dp).clearAndSetSemantics { contentDescription = text; liveRegion = LiveRegionMode.Polite }) {
        val figures = KBusyFigure.entries
        val turn = floor(seconds / FIGURE_TIME).toInt()
        val into = seconds - turn * FIGURE_TIME
        val now = only ?: figures[turn % figures.size]
        val before = if (only != null || turn == 0) now else figures[(turn - 1) % figures.size]
        val change = (into / CHANGE_TIME).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

        val thick = 3.dp.toPx()
        val step = size.width / PIECES
        val base = size.height - thick / 2
        val result = when (outcome) { KBusyState.Attention -> colors.neutralTextColor; KBusyState.Failed -> colors.negativeTextColor; else -> colors.positiveTextColor }
        val pulled = pull?.amount ?: 0f
        if (pull != null && pulled > 0f) {
            // Let go, it does not shrink back: it fades where the work begins.
            val width = size.width * if (pull.fired) 1f else pulled
            drawRect(colors.highlightColor, Offset((size.width - width) / 2, base - thick / 2), Size(width, thick), alpha = if (pull.fired) pulled else 0.4f + 0.6f * pulled)
        }
        if (seen >= 0.01f) for (index in 0 until PIECES) {
            val x = (index + 0.5f) / PIECES
            val from = before.piece(x, seconds)
            val to = now.piece(x, seconds)
            val covered = told.value > x || told.value >= 0.99f
            val light = if (covered) 1f else if (still) 0.6f else lerp(from.light, to.light, change)
            val wide = if (covered || still) 1f else lerp(from.wide, to.wide, change)
            val lift = if (covered || still) 0f else lerp(from.lift, to.lift, change)
            // Joined pieces are cut finer, because there the light would be seen going up in steps.
            if (wide > 0.99f && !covered && !still) {
                for (slice in 0 until SLICES) {
                    val at = (index + (slice + 0.5f) / SLICES) / PIECES
                    val glow = lerp(before.piece(at, seconds).light, now.piece(at, seconds).light, change)
                    // Whole pixels: a blurred edge next to another shows as a seam.
                    val left = round((index + slice / SLICES.toFloat()) * step)
                    val width = round((index + (slice + 1f) / SLICES) * step) - left
                    drawRect(
                        colors.highlightColor, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - left - width else left, base - thick / 2 - lift * 5.dp.toPx()),
                        Size(width, thick), alpha = (glow * seen).coerceIn(0f, 1f),
                    )
                }
                continue
            }
            if (light < 0.02f) continue
            val width = lerp(thick, step, wide)
            val centre = if (layoutDirection == LayoutDirection.Rtl) size.width - x * size.width else x * size.width
            drawRoundRect(
                if (covered) result else colors.highlightColor,
                Offset(centre - width / 2, base - thick / 2 - lift * 5.dp.toPx()), Size(width, thick),
                CornerRadius(thick / 2 * (1 - wide)), alpha = (light * seen).coerceIn(0f, 1f),
            )
        }
    }
}

/** @param light from 0 to 1. @param wide 0 is a dot and 1 touches its neighbours. @param lift from 0, the edge, to 1. */
private class Piece(val light: Float, val wide: Float = 1f, val lift: Float = 0f)

private fun KBusyFigure.piece(x: Float, t: Float): Piece = when (this) {
    KBusyFigure.Slide -> Piece(bump(x, loop(t / 1.4f) * 1.5f - 0.25f, 0.2f))
    // Drops that fall along the line, each with its tail.
    KBusyFigure.Drops -> Piece(0.12f + 0.88f * tail(loop(x * 3 - t * 0.9f)), wide = 0f)
    // Two beats from the middle to the edges, and a rest.
    KBusyFigure.Heart -> {
        val far = abs(x - 0.5f) * 2
        val beat = loop(t / 1.6f)
        Piece(maxOf(bump(far, beat * 1.8f - 0.15f, 0.22f), 0.6f * bump(far, beat * 1.8f - 0.5f, 0.18f)) * (1 - 0.6f * far))
    }
    KBusyFigure.Wave -> sin((x * 2.5f - t * 0.8f) * 2 * PI.toFloat()).let { Piece(0.65f + 0.35f * it, 0f, 0.5f + 0.5f * it) }
    // One piece after another crosses the line and piles up at the end, until it is full and starts again.
    KBusyFigure.Stack -> {
        val cycle = loop(t / 3.2f) * (BLOCKS + 1)
        val piled = floor(cycle)
        val edge = 1 - piled / BLOCKS
        val moving = (cycle - piled).let { it * it } * edge
        val fade = if (piled >= BLOCKS) 1 - (cycle - piled) else 1f
        Piece(if (x > edge) fade else if (x > moving - 1f / BLOCKS && x < moving) 1f else 0f, wide = 0.9f)
    }
    KBusyFigure.Pendulum -> Piece(0.1f + 0.9f * bump(x, 0.5f + 0.42f * sin(t * 2.6f), 0.13f), 0.35f)
}

private fun loop(value: Float) = value - floor(value)

/** Bright at [centre], and nothing from [reach] away. */
private fun bump(x: Float, centre: Float, reach: Float): Float = (1 - abs(x - centre) / reach).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

private fun tail(place: Float) = place * place * place

/** Milliseconds: a wait that nobody notices, and time to see how it ended. */
private const val WORTH_SHOWING = 300L
private const val RESULT_TIME = 1_600L
private const val PIECES = 48
private const val BLOCKS = 6
private const val SLICES = 6
/** Seconds of each figure, and of the change from one to the next. */
private const val FIGURE_TIME = 3.5f
private const val CHANGE_TIME = 0.7f
